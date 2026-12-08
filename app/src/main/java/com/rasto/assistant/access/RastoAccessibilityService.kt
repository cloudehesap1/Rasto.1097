package com.rasto.assistant.access

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.tools.InstalledApps
import kotlinx.coroutines.delay

/**
 * Yalnızca WhatsApp sohbet listesini okumak için erişilebilirlik servisi.
 * Sohbetlerin İÇİNE girmez (karşı tarafa "okundu" gitmez), yalnızca listedeki son mesaj önizlemesini okur.
 */
class RastoAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: RastoAccessibilityService? = null
            private set

        /** Ön plandaki son uygulama (açma işlemlerini doğrulamak için) */
        @Volatile var lastForegroundPackage: String = ""
            private set
        @Volatile var lastForegroundAt: Long = 0
            private set

        /** Kullanıcı aShell'den WRITE_SECURE_SETTINGS verdiyse kapalı servisi kendisi açar (başka servislere dokunmaz). */
        fun tryEnable(context: Context): Boolean {
            if (isEnabled(context)) return true
            if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED) return false
            return try {
                val me = ComponentName(context, RastoAccessibilityService::class.java).flattenToString()
                val cur = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                val list = cur.split(':').filter { it.isNotBlank() && !it.equals(me, true) } + me
                Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
                Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                isEnabled(context)
            } catch (_: Exception) { false }
        }

        fun canSelfEnable(context: Context) =
            context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, RastoAccessibilityService::class.java)
            return flat.split(':').any { it.equals(me.flattenToString(), true) || it.equals(me.flattenToShortString(), true) }
        }
    }

    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == "com.android.systemui") return
            lastForegroundPackage = pkg
            lastForegroundAt = System.currentTimeMillis()
        }
    }
    override fun onInterrupt() {}
}

/**
 * Kullanıcı ONAYLADIKTAN sonra, hazır mesajla açılmış WhatsApp sohbetinde gönder tuşuna basar.
 * Yalnızca whatsapp_send aracının onaylı çağrısından kullanılır.
 */
object WhatsAppSender {
    enum class Result { SENT, NO_SERVICE, LOCKED, NOT_FOUND, NOT_VERIFIED }

    private fun findSend(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        root.findAccessibilityNodeInfosByViewId("$pkg:id/send")?.firstOrNull { it.isVisibleToUser }?.let { return it }
        val byDesc = ArrayList<AccessibilityNodeInfo>()
        for (d in listOf("Gönder", "Send")) root.findAccessibilityNodeInfosByText(d)?.let { byDesc.addAll(it) }
        return byDesc.firstOrNull { it.isVisibleToUser && it.contentDescription?.toString()?.trim()?.let { c -> c.equals("Gönder", true) || c.equals("Send", true) } == true }
    }

    private fun entryText(root: AccessibilityNodeInfo, pkg: String): String? =
        root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")?.firstOrNull()?.text?.toString()

    suspend fun pressSend(context: Context, pkg: String, expected: String): Result {
        val svc = RastoAccessibilityService.instance ?: return Result.NO_SERVICE
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return Result.LOCKED
        var clicked = false
        var sawEntry = false
        for (i in 0 until 40) {
            delay(200)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != pkg) continue
            val entry = entryText(root, pkg)
            if (!entry.isNullOrBlank()) sawEntry = true
            if (!clicked) {
                // Mesaj kutusu dolana kadar bekle (sohbet ekranı yükleniyor)
                if (entry.isNullOrBlank() && i < 25) continue
                val btn = findSend(root, pkg) ?: continue
                var n: AccessibilityNodeInfo? = btn
                while (n != null && !n.isClickable) n = n.parent
                clicked = (n ?: btn).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                continue
            }
            // Doğrulama: mesaj kutusu boşaldıysa gönderildi
            if (sawEntry && (entry.isNullOrBlank() || entry.trim() != expected.trim())) {
                delay(400)
                // Sohbetten çık (açık kalırsa yeni mesajlar "okundu" görünür)
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                delay(350)
                if (svc.rootInActiveWindow?.packageName?.toString() == pkg) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return Result.SENT
            }
            if (i > 35) return Result.NOT_VERIFIED
        }
        return if (clicked) Result.NOT_VERIFIED else Result.NOT_FOUND
    }
}

/**
 * Dosya gönderimi (WhatsApp medya önizlemesi / Telegram sohbet seçici) için kontrollü dokunuşlar.
 * Yalnızca kullanıcının sesli olarak onayladığı share_file adımında kullanılır; sonucu doğrular.
 */
object MessengerSender {
    enum class Result { SENT, NO_SERVICE, LOCKED, NOT_FOUND, NOT_VERIFIED }

    private fun visibleSend(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        for (id in listOf("$pkg:id/send", "$pkg:id/send_button", "$pkg:id/send_btn")) {
            root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser }?.let { return it }
        }
        val c = ArrayList<AccessibilityNodeInfo>()
        for (d in listOf("Gönder", "Send", "GÖNDER", "SEND", "SMS gönder", "Send SMS", "Mesaj gönder", "Send message")) root.findAccessibilityNodeInfosByText(d)?.let { c.addAll(it) }
        val exact = setOf("gönder", "send", "sms gönder", "send sms", "mesaj gönder", "send message", "mesajı gönder", "gönder düğmesi")
        return c.firstOrNull { n ->
            n.isVisibleToUser && n.className?.toString()?.contains("EditText") != true &&
                ((n.contentDescription?.toString()?.trim()?.lowercase()?.let { it in exact } == true) ||
                    (n.text?.toString()?.trim()?.lowercase()?.let { it in exact } == true))
        }
    }

    /** Gönderildi işareti: Instagram/Messenger vb. paylaşım ekranında satır "Gönderildi" olur */
    private val SENT_MARKERS = listOf("Gönderildi", "Sent", "Gönderilen")
    private fun sentMarker(root: AccessibilityNodeInfo): Boolean =
        SENT_MARKERS.any { m -> root.findAccessibilityNodeInfosByText(m)?.any { n ->
            n.isVisibleToUser && (n.text ?: n.contentDescription)?.toString()?.trim()?.equals(m, true) == true } == true }

    /**
     * Açılmış bir mesaj yazma ekranında (ör. SMS uygulaması, mesaj hazır) gönder'e basar.
     * Doğrulama: yazı kutusu boşalır ve mesaj ekranda balon olarak görünür.
     */
    suspend fun pressComposerSend(context: Context, pkg: String, message: String): Result {
        val svc = RastoAccessibilityService.instance ?: return Result.NO_SERVICE
        if (locked(context)) return Result.LOCKED
        val probe = message.trim().take(30)
        var clicked = false
        for (i in 0 until 48) {
            delay(250)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != pkg) continue
            if (!clicked) {
                if (i < 3) continue
                visibleSend(root, pkg)?.let { clicked = click(it) }
                if (!clicked && i > 30) return Result.NOT_FOUND
                continue
            }
            val nodes = root.findAccessibilityNodeInfosByText(probe) ?: emptyList()
            val inBox = nodes.any { it.isVisibleToUser && it.className?.toString()?.contains("EditText") == true }
            val bubble = nodes.any { it.isVisibleToUser && it.className?.toString()?.contains("EditText") != true }
            if (!inBox && bubble) return Result.SENT
        }
        return if (clicked) Result.NOT_VERIFIED else Result.NOT_FOUND
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n
        while (x != null && !x.isClickable) x = x.parent
        return (x ?: n).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun locked(context: Context) = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** WhatsApp medya önizleme ekranında gönder'e basar; ekran kapanırsa (sohbete dönerse) gönderildi sayar. */
    suspend fun pressSendMedia(context: Context, pkg: String): Result {
        val svc = RastoAccessibilityService.instance ?: return Result.NO_SERVICE
        if (locked(context)) return Result.LOCKED
        var clicked = false
        for (i in 0 until 50) {
            delay(200)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != pkg) { if (clicked) return Result.NOT_VERIFIED else continue }
            val send = visibleSend(root, pkg)
            if (!clicked) {
                if (send != null && i >= 3) clicked = click(send)
                continue
            }
            // Gönderildikten sonra önizleme kapanır, sohbet ekranında "gönder" yerine mikrofon tuşu görünür
            if (send == null || root.findAccessibilityNodeInfosByViewId("$pkg:id/voice_note_btn")?.any { it.isVisibleToUser } == true) {
                delay(400)
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return Result.SENT
            }
        }
        return if (clicked) Result.NOT_VERIFIED else Result.NOT_FOUND
    }

    /** Telegram paylaşım ekranında kişiyi bulup seçer ve gönderir. */
    suspend fun telegramPickAndSend(context: Context, pkg: String, name: String): Result = pickAndSend(context, pkg, name, null)

    /** Ad eşleşmesi: "üçsilahşor" ↔ "Üç Silahşor", "iş" ↔ "İş Grubu" */
    private fun nameMatches(text: String, name: String): Boolean {
        if (WhatsAppScreenReader.matches(text, name)) return true
        val a = TurkishText.asciiFold(TurkishText.normalize(text)).replace(" ", "")
        val b = TurkishText.asciiFold(TurkishText.normalize(name)).replace(" ", "")
        return b.length >= 3 && (a == b || a.startsWith(b))
    }

    private fun findTarget(root: AccessibilityNodeInfo, name: String): AccessibilityNodeInfo? {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || out.isNotEmpty()) return
            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && n.isVisibleToUser && n.className?.toString()?.contains("EditText") != true && nameMatches(t, name)) { out.add(n); return }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out.firstOrNull()
    }

    /** Listede görünmüyorsa paylaşım ekranındaki arama kutusuna adı yazar. */
    private fun search(root: AccessibilityNodeInfo, pkg: String, name: String): Boolean {
        fun edit(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (n == null || depth > 40) return null
            if (n.className?.toString()?.contains("EditText") == true && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) edit(n.getChild(i), depth + 1)?.let { return it }
            return null
        }
        val field = edit(root, 0) ?: run {
            val btn = listOf("$pkg:id/menuitem_search", "$pkg:id/search", "$pkg:id/search_button")
                .firstNotNullOfOrNull { id -> root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser } }
                ?: listOf("Ara", "Search").firstNotNullOfOrNull { d -> root.findAccessibilityNodeInfosByText(d)?.firstOrNull { it.isVisibleToUser && it.contentDescription?.toString()?.equals(d, true) == true } }
            if (btn != null) click(btn)
            return btn != null
        }
        val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name) }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Paylaşım ekranında (WhatsApp / Telegram sohbet seçici) kişiyi ya da grubu bulur, seçer, gönder'e basar.
     * [message] verilirse gönderimden sonra mesajın sohbette göründüğü doğrulanır (WhatsApp gönderince sohbeti açar);
     * verilmezse paylaşım penceresinin kapanması gönderim sayılır (Telegram).
     */
    suspend fun pickAndSend(context: Context, pkg: String, name: String, message: String?, closeMeansSent: Boolean = message == null, markerOnly: Boolean = false): Result {
        val svc = RastoAccessibilityService.instance ?: return Result.NO_SERVICE
        if (locked(context)) return Result.LOCKED
        var picked = false
        var sent = false
        var searched = 0
        for (i in 0 until 80) {
            delay(250)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != pkg) { if (sent) return if (closeMeansSent) Result.SENT else Result.NOT_VERIFIED else continue }
            if (!picked) {
                val target = findTarget(root, name)
                if (target != null) { picked = click(target); continue }
                // Görünmüyorsa ara (birkaç denemede bir)
                if (i >= 8 && searched < 3 && i % 6 == 2) { search(root, pkg, name); searched++; continue }
                if (i > 40) return Result.NOT_FOUND
                continue
            }
            if (!sent) {
                visibleSend(root, pkg)?.let { sent = click(it) }
                if (!sent && i > 60) return Result.NOT_VERIFIED
                continue
            }
            if (sentMarker(root)) return Result.SENT
            if (message != null) {
                // Sohbet açıldı mı ve mesaj balonu görünüyor mu?
                val probe = message.trim().take(40)
                val bubble = root.findAccessibilityNodeInfosByText(probe)?.any { n ->
                    n.isVisibleToUser && n.className?.toString()?.contains("EditText") != true
                } == true
                val inChat = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")?.any { it.isVisibleToUser } == true
                if (bubble && inChat) return Result.SENT
            } else if (!markerOnly && visibleSend(root, pkg) == null) return Result.SENT
        }
        return if (sent || picked) Result.NOT_VERIFIED else Result.NOT_FOUND
    }
}

object WhatsAppScreenReader {
    data class Row(val name: String, val preview: String, val time: String, val unread: Int, val mine: Boolean)

    sealed class Result {
        data class Rows(val rows: List<Row>) : Result()
        data class Unavailable(val reason: String) : Result()
    }

    private fun AccessibilityNodeInfo.textOf(): String = (text ?: contentDescription)?.toString()?.trim() ?: ""

    private fun rowsOf(root: AccessibilityNodeInfo, pkg: String): List<Row> {
        val names = root.findAccessibilityNodeInfosByViewId("$pkg:id/conversations_row_contact_name") ?: return emptyList()
        val out = ArrayList<Row>()
        for (nameNode in names) {
            var row: AccessibilityNodeInfo? = nameNode.parent
            var preview = ""; var time = ""; var unread = 0; var mine = false
            var depth = 0
            while (row != null && depth < 5) {
                val msg = row.findAccessibilityNodeInfosByViewId("$pkg:id/single_msg_tv")
                if (!msg.isNullOrEmpty()) {
                    preview = msg[0].textOf()
                    time = row.findAccessibilityNodeInfosByViewId("$pkg:id/conversations_row_date")?.firstOrNull()?.textOf() ?: ""
                    unread = row.findAccessibilityNodeInfosByViewId("$pkg:id/conversations_row_message_count")?.firstOrNull()?.textOf()?.toIntOrNull() ?: 0
                    mine = !row.findAccessibilityNodeInfosByViewId("$pkg:id/status_indicator").isNullOrEmpty()
                    break
                }
                row = row.parent; depth++
            }
            val name = nameNode.textOf()
            if (name.isNotBlank()) out.add(Row(name, preview, time, unread, mine))
        }
        return out
    }

    /** WhatsApp'ı kısa süre açar, sohbet listesini okur, geri döner. */
    suspend fun read(context: Context): Result {
        val svc = RastoAccessibilityService.instance
            ?: return Result.Unavailable(if (RastoAccessibilityService.isEnabled(context)) "Erişilebilirlik servisi henüz bağlanmadı" else "Erişilebilirlik izni kapalı")
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return Result.Unavailable("Ekran kilitli olduğu için WhatsApp ekranını okuyamam")
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { InstalledApps.isInstalled(context, it) }
            ?: return Result.Unavailable("WhatsApp yüklü değil")
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return Result.Unavailable("WhatsApp açılamadı")
        val o = ActivityLauncher.launch(context, launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "WhatsApp")
        if (o != ActivityLauncher.Outcome.OPENED) return Result.Unavailable("WhatsApp arka planda açılamadı")
        var rows: List<Row> = emptyList()
        var pressedBack = false
        for (i in 0 until 30) {
            delay(200)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != pkg) continue
            rows = rowsOf(root, pkg)
            if (rows.isNotEmpty()) break
            // Bir sohbetin içinde açıldıysa listeye dön
            if (i == 12 && !pressedBack) { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); pressedBack = true }
        }
        // WhatsApp'tan çık, önceki ekrana dön
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return if (rows.isEmpty()) Result.Unavailable("WhatsApp sohbet listesi okunamadı") else Result.Rows(rows)
    }

    fun matches(name: String, query: String): Boolean {
        val n = TurkishText.asciiFold(TurkishText.normalize(name))
        return TurkishText.stemCandidates(query).map { TurkishText.asciiFold(it.replace("'", "")) }
            .any { q -> q.length >= 2 && (n == q || n.split(' ').contains(q) || n.startsWith(q)) }
    }
}

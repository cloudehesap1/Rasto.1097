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

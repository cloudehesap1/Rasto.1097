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

package com.rasto.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.rasto.assistant.RastoApp
import com.rasto.assistant.core.Notifications
import com.rasto.assistant.tools.ReminderScheduler
import com.rasto.assistant.whatsapp.WhatsAppStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Kullanıcı izin verdiğinde WhatsApp bildirimlerini okur. Diğer uygulamaların bildirimleri işlenmez. */
class RastoNotificationListener : NotificationListenerService() {
    companion object {
        @Volatile var instance: RastoNotificationListener? = null
            private set

        /** Bağlantı kopmuşsa sistemden yeniden bağlanmasını iste (güncelleme sonrası sık olur). */
        fun rebind(context: Context) {
            try {
                NotificationListenerService.requestRebind(android.content.ComponentName(context, RastoNotificationListener::class.java))
            } catch (_: Exception) { }
        }

        /** Şu an bildirim panelindeki WhatsApp bildirimlerini yeniden tara. true = bağlantı var. */
        fun rescan(): Boolean {
            val inst = instance ?: return false
            return try { inst.activeNotifications?.forEach { WhatsAppStore.handle(it) }; true } catch (_: Exception) { false }
        }
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        try { WhatsAppStore.handle(sbn) } catch (_: Exception) { }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        try { WhatsAppStore.removed(sbn) } catch (_: Exception) { }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        // Mevcut bildirimleri de oku (izin yeni verildiyse)
        try { activeNotifications?.forEach { WhatsAppStore.handle(it) } } catch (_: Exception) { }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    companion object { const val EXTRA_ID = "reminder_id" }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        val c = RastoApp.c
        c.scope.launch {
            try {
                val r = c.db.reminders().byId(id) ?: return@launch
                if (r.done) return@launch
                c.db.reminders().update(r.copy(done = true))
                Notifications.alert(context, "RASTO hatırlatıyor", r.text)
                if (c.controller.serviceRunning.value) {
                    c.controller.speak("Hatırlatma: ${r.text}")
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}

/** Telefon yeniden başlayınca hatırlatıcıları tekrar kurar. Mikrofon servisi Android kuralları gereği otomatik başlatılmaz. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != "android.intent.action.QUICKBOOT_POWERON") return
        val pending = goAsync()
        val c = RastoApp.c
        c.scope.launch {
            try {
                c.db.reminders().pending(System.currentTimeMillis()).forEach { ReminderScheduler.schedule(context, it) }
                // Android 14+ mikrofon servisini açılışta kendiliğinden başlatmaya izin vermez: tek dokunuşla başlatma bildirimi
                val s = c.settings.flow.first()
                if (s.bootPrompt) {
                    val pi = android.app.PendingIntent.getActivity(
                        context, 11, Intent(context, com.rasto.assistant.TileTrampolineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    Notifications.alert(context, "RASTO hazır", "Sürekli dinlemeyi başlatmak için dokun.", pi, Notifications.ID_RESTART)
                }
            } catch (_: Exception) {
            } finally { pending.finish() }
        }
    }
}

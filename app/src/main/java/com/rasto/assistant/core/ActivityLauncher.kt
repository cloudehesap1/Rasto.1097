package com.rasto.assistant.core

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Android 10+ arka plandan ekran açmayı kısıtlar. RASTO arka plandayken bir uygulama/ayar ekranı
 * açabilmek için "Diğer uygulamaların üzerinde göster" izni gerekir (Xiaomi'de ayrıca
 * "Arka planda açılır pencere göster"). İzin yoksa kullanıcıya dokunarak açma bildirimi gösterilir.
 */
object ActivityLauncher {

    enum class Outcome { OPENED, OPENED_LOCKED, NOTIFIED, NOT_FOUND, FAILED }

    fun canLaunchFromBackground(context: Context): Boolean =
        AppVisibility.isForeground || Settings.canDrawOverlays(context)

    fun launch(context: Context, intent: Intent, title: String = "RASTO bir ekran açmak istiyor"): Outcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null && intent.`package` == null && intent.component == null) {
            // resolveActivity paket görünürlüğü nedeniyle null dönebilir; yine de denenir
        }
        return if (canLaunchFromBackground(context)) {
            try {
                context.startActivity(intent)
                val km = context.getSystemService(KeyguardManager::class.java)
                if (km?.isKeyguardLocked == true) Outcome.OPENED_LOCKED else Outcome.OPENED
            } catch (e: ActivityNotFoundException) {
                Outcome.NOT_FOUND
            } catch (e: Exception) {
                Notifications.pendingAction(context, title, intent)
                Outcome.NOTIFIED
            }
        } else {
            Notifications.pendingAction(context, title, intent)
            Outcome.NOTIFIED
        }
    }

    /** Sonuca göre kullanıcıya söylenecek ek cümle. */
    fun suffix(o: Outcome): String = when (o) {
        Outcome.OPENED -> ""
        Outcome.OPENED_LOCKED -> " Ekran kilitli; görmek için kilidi aç."
        Outcome.NOTIFIED -> " Arka planda ekran açma izni olmadığı için bildirim gönderdim, dokunarak açabilirsin."
        Outcome.NOT_FOUND -> " Ama bunu açabilecek bir uygulama bulamadım."
        Outcome.FAILED -> " Ama açılamadı."
    }
}

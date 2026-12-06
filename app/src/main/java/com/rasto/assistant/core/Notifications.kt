package com.rasto.assistant.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.rasto.assistant.MainActivity
import com.rasto.assistant.R

object Notifications {
    const val CH_SERVICE = "rasto_service"
    const val CH_ALERTS = "rasto_alerts"
    const val CH_ACTIONS = "rasto_actions"
    const val ID_SERVICE = 1097
    const val ID_RESTART = 1098
    private var nextId = 2000

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "RASTO dinleme servisi", NotificationManager.IMPORTANCE_LOW).apply {
                description = "RASTO açıkken görünen kalıcı bildirim"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Hatırlatıcılar ve uyarılar", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Hatırlatıcılar ve servis durum uyarıları"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ACTIONS, "Bekleyen işlemler", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Arka planda açılamayan ekranlar için dokunarak aç bildirimleri"
            }
        )
    }

    fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun canPost(context: Context) = NotificationManagerCompat.from(context).areNotificationsEnabled()

    @Suppress("MissingPermission")
    fun alert(context: Context, title: String, text: String, intent: PendingIntent? = null, id: Int = nextId++) {
        if (!canPost(context)) return
        val n = NotificationCompat.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_rasto_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(intent ?: openAppIntent(context))
            .build()
        try { NotificationManagerCompat.from(context).notify(id, n) } catch (_: SecurityException) {}
    }

    /** Arka planda açılamayan bir ekran için "dokunarak aç" bildirimi. */
    @Suppress("MissingPermission")
    fun pendingAction(context: Context, title: String, intent: Intent) {
        if (!canPost(context)) return
        val pi = PendingIntent.getActivity(
            context, nextId, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, CH_ACTIONS)
            .setSmallIcon(R.drawable.ic_rasto_notification)
            .setContentTitle(title)
            .setContentText("Açmak için dokun")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { NotificationManagerCompat.from(context).notify(nextId++, n) } catch (_: SecurityException) {}
    }
}

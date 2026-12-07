package com.rasto.assistant.core

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import com.rasto.assistant.access.RastoAccessibilityService

/**
 * Android 10+ arka plandan ekran açmayı kısıtlar; Xiaomi/HyperOS ayrıca "arka planda açılır pencere"
 * izni olmadan açılışı SESSİZCE engeller. Bu yüzden RASTO arka plandayken açtığı ekranın gerçekten
 * öne gelip gelmediğini (erişilebilirlik servisi açıksa) kontrol eder; gelmediyse yalan söylemez.
 */
object ActivityLauncher {

    enum class Outcome { OPENED, OPENED_LOCKED, NOTIFIED, NOT_FOUND, FAILED, BLOCKED, UNVERIFIED }

    @Volatile var lastOutcome: Outcome = Outcome.OPENED
        private set

    fun canLaunchFromBackground(context: Context): Boolean =
        AppVisibility.isForeground || Settings.canDrawOverlays(context) || RastoAccessibilityService.instance != null

    /**
     * @param verify ekranın öne gelmesi bekleniyorsa true (alarm gibi arayüzsüz işlemler için false)
     */
    fun launch(context: Context, intent: Intent, title: String = "RASTO bir ekran açmak istiyor", verify: Boolean = true): Outcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val foreground = AppVisibility.isForeground
        if (!canLaunchFromBackground(context)) {
            Notifications.pendingAction(context, title, intent)
            return Outcome.NOTIFIED.also { lastOutcome = it }
        }
        val started = System.currentTimeMillis()
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            return Outcome.NOT_FOUND.also { lastOutcome = it }
        } catch (e: Exception) {
            Notifications.pendingAction(context, title, intent)
            return Outcome.NOTIFIED.also { lastOutcome = it }
        }
        val km = context.getSystemService(KeyguardManager::class.java)
        val pm = context.getSystemService(PowerManager::class.java)
        if (km?.isKeyguardLocked == true || pm?.isInteractive == false) return Outcome.OPENED_LOCKED.also { lastOutcome = it }
        if (foreground || !verify) return Outcome.OPENED.also { lastOutcome = it }

        // Arka plandan açıldı: gerçekten öne geldi mi?
        val canVerify = RastoAccessibilityService.instance != null && Looper.myLooper() != Looper.getMainLooper()
        if (!canVerify) {
            // Doğrulayamıyoruz: güvenlik için dokunarak açma bildirimi de bırak
            Notifications.pendingAction(context, title, intent)
            return Outcome.UNVERIFIED.also { lastOutcome = it }
        }
        val deadline = started + 2500
        while (System.currentTimeMillis() < deadline) {
            val pkg = RastoAccessibilityService.lastForegroundPackage
            if (RastoAccessibilityService.lastForegroundAt >= started && pkg.isNotBlank() && pkg != context.packageName) {
                return Outcome.OPENED.also { lastOutcome = it }
            }
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
        Notifications.pendingAction(context, title, intent)
        return Outcome.BLOCKED.also { lastOutcome = it }
    }

    /** Sonuca göre kullanıcıya söylenecek ek cümle. */
    fun suffix(o: Outcome): String = when (o) {
        Outcome.OPENED -> ""
        Outcome.OPENED_LOCKED -> " Ekran kilitli ya da kapalı; görmek için kilidi aç."
        Outcome.NOTIFIED -> " Arka planda ekran açma izni olmadığı için bildirim gönderdim, dokunarak açabilirsin."
        Outcome.NOT_FOUND -> " Ama bunu açabilecek bir uygulama bulamadım."
        Outcome.FAILED -> " Ama açılamadı."
        Outcome.BLOCKED -> " Ama telefon, arka planda ekran açmamı engelledi. Bildirime dokunarak açabilirsin. Kalıcı çözüm için Ayarlar > Tanılama ekranındaki adımı uygula."
        Outcome.UNVERIFIED -> " Ekranda açılmadıysa bildirime dokun; Xiaomi'de 'arka planda açılır pencere' izni gerekiyor (Ayarlar > Tanılama)."
    }

    /** Sonuç başarı sayılır mı (RASTO "açtım" diyebilir mi)? */
    fun ok(o: Outcome) = o == Outcome.OPENED || o == Outcome.OPENED_LOCKED
}

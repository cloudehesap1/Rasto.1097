package com.rasto.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.service.RastoVoiceService

/**
 * Görünmez kısa ömürlü ekran. Kutucuktan, bildirimden ya da asistan tuşundan gelindiğinde uygulamayı
 * bir anlığına ön plana alır; böylece Android 14+ mikrofon ön plan servisi yasal şekilde başlatılır.
 */
open class TileTrampolineActivity : ComponentActivity() {
    open val listenNow: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AudioCapture.hasPermission(this)) {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "permissions").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        try {
            if (RastoApp.c.controller.serviceRunning.value) {
                if (listenNow) RastoApp.c.controller.requestManualListen()
            } else {
                RastoVoiceService.start(this, listenNow)
            }
        } catch (e: Exception) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        // Servis ön plana geçerken ekran kısa süre "görünür" kalsın (Android 14+ while-in-use kuralı)
        android.os.Handler(mainLooper).postDelayed({
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }, 700)
    }
}

/** Varsayılan dijital asistan olarak seçildiğinde (ana ekran tuşuna uzun basma / güç tuşu) hemen dinlemeye başlar. */
class AssistActivity : TileTrampolineActivity() {
    override val listenNow: Boolean = true
}

package com.rasto.assistant.media

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.rasto.assistant.service.RastoNotificationListener

/**
 * "Rasto" denince çalan müziği TAMAMEN durdurur, konuşma bitince kaldığı yerden devam ettirir.
 * Ses odağına uymayan (sesi kısıp çalmaya devam eden) uygulamalar için medya oturumu üzerinden doğrudan "duraklat" gönderir.
 * Bildirim erişimi açık değilse yalnızca ses odağı kullanılır.
 */
object MusicPause {
    private val paused = ArrayList<MediaController>()

    @Synchronized
    fun pauseAll(context: Context) {
        val msm = context.getSystemService(MediaSessionManager::class.java) ?: return
        val sessions = try { msm.getActiveSessions(ComponentName(context, RastoNotificationListener::class.java)) } catch (_: Exception) { return }
        for (mc in sessions) {
            if (mc.playbackState?.state == PlaybackState.STATE_PLAYING) {
                try { mc.transportControls.pause(); paused.add(mc) } catch (_: Exception) { }
            }
        }
    }

    /** Konuşma bitti: yalnızca bizim durdurduklarımızı devam ettir. */
    @Synchronized
    fun resumeAll() {
        for (mc in paused) {
            try { if (mc.playbackState?.state != PlaybackState.STATE_PLAYING) mc.transportControls.play() } catch (_: Exception) { }
        }
        paused.clear()
    }

    /** Kullanıcı müziği kendisi durdurdu ya da yeni şarkı açtı: eskisini geri açma. */
    @Synchronized
    fun forget() { paused.clear() }
}

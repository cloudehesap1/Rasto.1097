package com.rasto.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rasto.assistant.R
import com.rasto.assistant.RastoApp
import com.rasto.assistant.TileTrampolineActivity
import com.rasto.assistant.audio.HeadsetMic
import com.rasto.assistant.media.MusicPause
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.audio.AudioFocus
import com.rasto.assistant.audio.SttResult
import com.rasto.assistant.audio.WakeWordEngine
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.core.Net
import com.rasto.assistant.core.Notifications
import com.rasto.assistant.data.AppSettings
import com.rasto.assistant.data.SttMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * ROZA'nın kalbi: mikrofon türünde ön plan servisi.
 * Android 14+ kuralı gereği yalnızca uygulama görünürken (ana ekran, kutucuk trampolini, bildirim) başlatılır.
 * Ekran kapalı / kilitliyken de çalışmaya devam eder; durunca bütün ses kaynaklarını ve wake lock'u bırakır.
 */
class RastoVoiceService : Service() {

    companion object {
        const val ACTION_START = "com.rasto.assistant.START"
        const val ACTION_STOP = "com.rasto.assistant.STOP"
        const val ACTION_LISTEN = "com.rasto.assistant.LISTEN"

        /** Yalnızca uygulama ön plandayken çağrılmalı. */
        fun start(context: Context, listenNow: Boolean = false) {
            val i = Intent(context, RastoVoiceService::class.java).setAction(if (listenNow) ACTION_LISTEN else ACTION_START)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RastoVoiceService::class.java))
        }
    }

    private val c get() = RastoApp.c
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try { com.rasto.assistant.access.RastoAccessibilityService.tryEnable(this) } catch (_: Exception) { }
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        if (!goForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LISTEN) c.controller.requestManualListen()
        if (loop?.isActive != true) {
            loop = scope.launch {
                try { runLoop() } finally { stopSelf() }
            }
        }
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        if (!AudioCapture.hasPermission(this)) {
            c.controller.setServiceRunning(false)
            Notifications.alert(this, "ROZA başlatılamadı", "Mikrofon izni gerekiyor. Uygulamayı açıp izin ver.")
            return false
        }
        return try {
            val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            ServiceCompat.startForeground(this, Notifications.ID_SERVICE, buildNotification(), type)
            c.controller.setServiceRunning(true)
            c.controller.onChange = { updateNotification() }
            true
        } catch (e: Exception) {
            // Android 12+/14+: arka plandan mikrofon servisi başlatılamaz (ör. sistem yeniden başlattıysa)
            c.controller.setServiceRunning(false)
            Notifications.alert(
                this, "ROZA durdu",
                "Android, ROZA'nın arka planda mikrofonu yeniden açmasına izin vermedi. Yeniden başlatmak için dokun.",
                restartIntent(), Notifications.ID_RESTART
            )
            false
        }
    }

    private fun restartIntent(): PendingIntent = PendingIntent.getActivity(
        this, 7, Intent(this, TileTrampolineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(): Notification {
        val st = c.controller.status.value
        val text = when {
            st.pausedForCall -> "Görüşme sürüyor, mikrofon serbest bırakıldı"
            st.state == AssistantState.STANDBY && st.wakeReady -> "Hazır · \"Roza\" demen yeterli"
            st.state == AssistantState.STANDBY -> "Hazır · Dinlemek için 'Dinle'ye dokun"
            st.detail.isNotBlank() -> "${st.state.label} · ${st.detail}"
            else -> st.state.label
        }
        lastNotifText = text
        val listen = PendingIntent.getService(this, 1, Intent(this, RastoVoiceService::class.java).setAction(ACTION_LISTEN), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, RastoVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, Notifications.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_rasto_notification)
            .setContentTitle("ROZA aktif")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(Notifications.openAppIntent(this))
            .addAction(0, "Dinle", listen)
            .addAction(0, "Durdur", stop)
            .setColor(0xFF2F7BFF.toInt())
            .build()
    }

    @Suppress("MissingPermission")
    private fun updateNotification() {
        val n = buildNotification()
        try { NotificationManagerCompat.from(this).notify(Notifications.ID_SERVICE, n) } catch (_: SecurityException) { }
    }

    private fun acquireWakeLock(enabled: Boolean) {
        if (!enabled) { releaseWakeLock(); return }
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rasto:wakeword").apply { setReferenceCounted(false) }
        }
        // Süreli: servis bir şekilde takılırsa telefon sonsuza kadar uyanık kalmaz; döngü her turda yeniler
        wakeLock?.acquire(30 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
    }

    /** "Roza" kelimesi kulaklık mikrofonundan mı dinlensin */
    @Volatile private var lastMusicAt = 0L
    @Volatile private var lastTurnAt = 0L

    private fun wantHeadsetWake(s: AppSettings): Boolean {
        if (!s.headsetMic || !s.headsetWake) return false
        if (AudioCapture.isCallActive(this)) return false
        if (!HeadsetMic.available(this)) return false
        val am = getSystemService(AudioManager::class.java) ?: return false
        if (s.headsetWakeMusic) return true
        val now = System.currentTimeMillis()
        if (am.isMusicActive) { lastMusicAt = now; return false }
        // Sık sık geçiş yapıp sesi bozmamak için: müzik en az 5 sn susmuş ve son komuttan 8 sn geçmiş olsun
        // (ör. "şarkı aç" dedikten sonra müzik başlayana kadar kulaklığa geçme)
        return now - lastMusicAt > 5000 && now - lastTurnAt > 8000
    }

    private fun variants(s: AppSettings) = s.wakeVariants.split(',', '\n').map { it.trim() }.filter { it.isNotBlank() }

    private suspend fun runLoop() {
        val ctl = c.controller
        ctl.setState(AssistantState.STARTING, "Ses modeli hazırlanıyor")
        c.models.ensureModel()
        val wakeReady = c.models.loadedModel() != null
        ctl.setWakeReady(wakeReady)
        c.tts.isReady()
        var errors = 0
        var pending: String? = null
        while (scope.isActive) {
            if (ctl.disableRequested) break
            val s = c.settings.state.value
            acquireWakeLock(s.keepCpuAwake)
            if (pending == null) {
                ctl.setState(AssistantState.STANDBY, if (wakeReady) "" else "Uyandırma modeli yüklü değil")
                // Sesli video kaydı sürerken mikrofon kameraya ait: uyandırma bekler
                if (com.rasto.assistant.camera.CameraBridge.isRecording) {
                    ctl.setState(AssistantState.STANDBY, "Video kaydediliyor")
                    while (com.rasto.assistant.camera.CameraBridge.isRecording && scope.isActive) delay(500)
                    continue
                }
                // Kulaklık bağlıysa "Roza"yı kulaklıktan dinle; müzik başlayınca/bitince mikrofonu otomatik değiştir
                val useHs = wantHeadsetWake(s)
                if (useHs) HeadsetMic.start(this) else HeadsetMic.stop(this)
                var reroute = false
                var lastCheck = 0L
                val ev = c.wake.awaitWake(s.sensitivity, variants(s), s.noiseSuppression, manual = {
                    if (ctl.hasInterrupt()) true
                    else {
                        val now = System.currentTimeMillis()
                        if (now - lastCheck > 1000) {
                            lastCheck = now
                            if (wantHeadsetWake(c.settings.state.value) != useHs) reroute = true
                        }
                        reroute
                    }
                })
                if (reroute && ev is WakeWordEngine.Event.Manual) continue
                when (ev) {
                    is WakeWordEngine.Event.Wake -> {
                        errors = 0
                        ctl.setState(AssistantState.WAKE_WORD_DETECTED)
                        if (ev.trailing.isNotBlank()) pending = ev.trailing
                    }
                    WakeWordEngine.Event.Manual -> {
                        val a = ctl.pollAnnouncement()
                        if (a != null && !ctl.consumeManual()) {
                            ctl.setState(AssistantState.SPEAKING, "Bildirim")
                            ctl.speak(a)
                            continue
                        }
                        ctl.consumeManual()
                    }
                    WakeWordEngine.Event.CallActive -> {
                        HeadsetMic.stop(this)
                        ctl.setPausedForCall(true)
                        ctl.setState(AssistantState.STANDBY, "Telefon görüşmesi")
                        while (AudioCapture.isCallActive(this)) delay(2000)
                        ctl.setPausedForCall(false)
                        continue
                    }
                    is WakeWordEngine.Event.Failed -> {
                        errors++
                        ctl.setState(AssistantState.ERROR, ev.reason)
                        if (errors >= 5) {
                            Notifications.alert(this, "ROZA durduruldu", "Mikrofon art arda açılamadı: ${ev.reason}")
                            break
                        }
                        delay(1500L * errors)
                        continue
                    }
                }
            }

            // Konuşma boyunca müziği tamamen durdur (yalnızca kısma değil); iş bitince devam ettir
            val convFocus = AudioFocus(this).also { it.request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) }
            val ourPlayerWasPlaying = com.rasto.assistant.media.RastoPlayer.isPlaying
            MusicPause.pauseAll(this)
            com.rasto.assistant.media.RastoPlayer.pause()
            var musicHandled = false
            val endConversation = {
                convFocus.abandon()
                if (musicHandled) MusicPause.forget() else {
                    MusicPause.resumeAll()
                    if (ourPlayerWasPlaying) com.rasto.assistant.media.RastoPlayer.resume()
                }
            }

            var command = pending
            pending = null
            if (command == null) {
                // Kulaklık mikrofonunu bip sesinden ÖNCE aç: bip duyulduğunda mikrofon hazır olsun
                if (s.headsetMic && HeadsetMic.available(this)) HeadsetMic.start(this)
                if (s.beepOnWake) c.tts.beep()
                if (s.sayListening) { ctl.setState(AssistantState.SPEAKING); ctl.speak("Dinliyorum.") }
                ctl.setState(AssistantState.LISTENING)
                command = listen(s, 7000)
                if (command == null) { endConversation(); continue }
            }

            var turns = 0
            lastTurnAt = System.currentTimeMillis()
            while (command != null && turns < 6 && scope.isActive) {
                turns++
                lastTurnAt = System.currentTimeMillis()
                ctl.setHeard(command)
                val detail = detailFor(command)
                ctl.setState(AssistantState.PROCESSING, detail)
                // Uzun sürecek işlerde JARVIS gibi kısa bir ara cevap
                if (detail == "Araştırıyor") ctl.speak(listOf("Hemen bakıyorum.", "Kontrol ediyorum.", "Bir saniye, bakıyorum.").random())
                val reply = ctl.process(command, fromVoice = true)
                // Kullanıcı müziği kendisi yönettiyse (durdur / yeni şarkı / sonraki) eski müziği geri açma
                if (reply.tools.any { it == "youtube" || it.startsWith("media") }) musicHandled = true
                command = null
                ctl.setState(AssistantState.SPEAKING)
                val interrupted = speakWithBargeIn(reply.speech, s)
                if (ctl.disableRequested) break
                if (interrupted) {
                    ctl.setState(AssistantState.LISTENING)
                    command = listen(s, 7000)
                    continue
                }
                if (reply.expectReply || c.agent.hasPending()) {
                    ctl.setState(AssistantState.WAITING_FOR_FOLLOW_UP)
                    command = if (c.agent.wantsDictation()) dictate(s, 8000) else listen(s, 6000)
                    if (command == null && c.agent.hasPending()) {
                        c.agent.cancelPending()
                        ctl.speak("Cevap gelmedi, işlemi iptal ettim.")
                    }
                } else if (s.followUp && reply.speech.trim().endsWith("?")) {
                    ctl.setState(AssistantState.WAITING_FOR_FOLLOW_UP)
                    command = listen(s, 5000)
                }
            }
            endConversation()
            lastTurnAt = System.currentTimeMillis()
        }
    }

    private fun detailFor(cmd: String): String {
        val l = cmd.lowercase()
        if (listOf("araştır", "haber", "nedir", "kimdir", "hava", "döviz", "dolar", "euro", "neresi", "hangisi", "özetle", "neler oldu").any { l.contains(it) }) return "Araştırıyor"
        val verbs = setOf("aç", "kapat", "ara", "gönder", "kur", "ekle", "yap", "çal", "başlat", "durdur", "sil", "temizle", "at", "yaz", "kıs", "artır", "azalt", "dön", "al")
        val words = l.split(' ', ',', '.').filter { it.isNotBlank() }
        return if (words.any { it in verbs }) "İşlem gerçekleştiriyor" else "Düşünüyor"
    }

    /**
     * Mesaj yazdırma (dikte): kullanıcı nefes almak için durunca kesmez. Bir parça bittikten sonra
     * kısa bir süre daha dinler; konuşmaya devam ederse ekler. Uzun süre susunca biter.
     */
    private suspend fun dictate(s: AppSettings, maxMs: Long): String? {
        val parts = ArrayList<String>()
        val first = listen(s, maxMs, silenceMs = 2500, keepHeadset = true) ?: run { HeadsetMic.stopAndSettle(this); return null }
        parts.add(first)
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 45_000) {
            c.controller.setHeard(parts.joinToString(" ") + " …")
            val more = listen(s, 2200, silenceMs = 2500, quiet = true, keepHeadset = true) ?: break
            parts.add(more)
        }
        HeadsetMic.stopAndSettle(this)
        return parts.joinToString(" ").also { c.controller.setHeard(it) }
    }

    /** Komut dinler; müzik çalıyorsa dinleme süresince duraklatılır. */
    private suspend fun listen(s: AppSettings, maxMs: Long, silenceMs: Long = 1500, quiet: Boolean = false, keepHeadset: Boolean = false): String? {
        val ctl = c.controller
        val focus = AudioFocus(this)
        focus.request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        // Bluetooth kulaklık bağlıysa komutu kulaklık mikrofonundan dinle (müzik zaten duraklatıldı)
        if (s.headsetMic && !HeadsetMic.isActive && HeadsetMic.available(this)) HeadsetMic.start(this)
        try {
            val modelReady = c.models.loadedModel() != null
            refreshBiasing()
            val onPartial: (String) -> Unit = { ctl.setHeard(it) }
            val r: SttResult = when (s.sttMode) {
                SttMode.OFFLINE -> c.offlineStt.listen(maxMs, silenceMs, onPartial)
                SttMode.ANDROID -> c.androidStt.listen(maxMs, silenceMs, onPartial)
                SttMode.GEMMA -> if (c.onDevice.canTranscribe()) c.gemmaStt.listen(maxMs, silenceMs, onPartial) else c.androidStt.listen(maxMs, silenceMs, onPartial)
                SttMode.AUTO -> {
                    val gemma = c.onDevice.canTranscribe()
                    if (!Net.isOnline(this)) {
                        // İnternet yokken: Gemma 4 (daha iyi) → Vosk
                        if (gemma) c.gemmaStt.listen(maxMs, silenceMs, onPartial)
                        else if (modelReady) c.offlineStt.listen(maxMs, silenceMs, onPartial) else c.androidStt.listen(maxMs, silenceMs, onPartial)
                    } else {
                        val a = c.androidStt.listen(maxMs, silenceMs, onPartial)
                        if (a is SttResult.Error && a.canFallback) {
                            if (gemma) c.gemmaStt.listen(maxMs, silenceMs, onPartial) else if (modelReady) c.offlineStt.listen(maxMs, silenceMs, onPartial) else a
                        } else a
                    }
                }
            }
            return when (r) {
                // Google birden çok tahmin verir: ROZA'nın anladığı komuta uyanı seç
                is SttResult.Text -> if (r.alternatives.size > 1) c.agent.pickBest(r.alternatives) else r.text
                SttResult.NoSpeech -> null
                is SttResult.Error -> {
                    if (quiet) return null
                    ctl.setState(AssistantState.ERROR, r.message)
                    focus.abandon()
                    ctl.speak("Seni anlayamadım. ${r.message}.")
                    null
                }
            }
        } finally {
            if (!keepHeadset) try { HeadsetMic.stopAndSettle(this) } catch (_: Exception) { HeadsetMic.stop(this) }
            focus.abandon()
        }
    }

    private var biasAt = 0L
    /** Google ses tanımaya rehberdeki adları ve ROZA kelimelerini ipucu olarak ver (10 dakikada bir yenilenir). */
    private fun refreshBiasing() {
        if (System.currentTimeMillis() - biasAt < 10 * 60_000 && c.androidStt.biasing.isNotEmpty()) return
        biasAt = System.currentTimeMillis()
        val words = LinkedHashSet<String>()
        words += listOf("Roza", "WhatsApp", "Telegram", "YouTube", "selfie", "fener", "alarm", "hatırlat", "mesaj", "gönder", "yaz", "ara")
        try {
            com.rasto.assistant.tools.Contacts.load(this).forEach {
                words += it.name
                // Kiril yazılmış kişiler ("Анжелика") Türkçe söylenişiyle de ("Anjelika") ipucu olsun
                val tr = com.rasto.assistant.core.text.TurkishText.transliterate(it.name)
                if (tr != it.name) words += tr
            }
        } catch (_: Exception) { }
        c.androidStt.biasing = words.toList()
    }

    /** Konuşurken kullanıcı "Roza" derse konuşmayı keser (barge-in). */
    private suspend fun speakWithBargeIn(text: String, s: AppSettings): Boolean {
        if (text.isBlank()) return false
        val ctl = c.controller
        // Cevabın içinde "Roza" geçiyorsa mikrofon hoparlörden kendi adını duyup sözünü kesmesin
        val saysOwnName = Regex("(?i)(^|[^\\p{L}])(roza|rosa)").containsMatchIn(text)
        if (!s.bargeIn || saysOwnName || c.models.loadedModel() == null) { ctl.speak(text); return false }
        return coroutineScope {
            val speakJob = async { ctl.speak(text) }
            val wakeJob = async {
                delay(500)
                c.wake.awaitWake(s.sensitivity, variants(s), true, manual = { false })
            }
            var interrupted = false
            while (speakJob.isActive) {
                if (wakeJob.isCompleted) {
                    val ev = wakeJob.await()
                    if (ev is WakeWordEngine.Event.Wake) {
                        c.tts.stop()
                        speakJob.cancel()
                        interrupted = true
                    }
                    break
                }
                delay(60)
            }
            wakeJob.cancel()
            interrupted
        }
    }

    private fun stopEverything() {
        c.controller.setState(AssistantState.STOPPING)
        loop?.cancel()
        try { c.tts.stop() } catch (_: Exception) { }
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        c.controller.setServiceRunning(false)
        stopSelf()
    }

    override fun onDestroy() {
        HeadsetMic.stop(this)
        com.rasto.assistant.media.RastoPlayer.release()
        loop?.cancel()
        scope.cancel()
        releaseWakeLock()
        try { c.tts.stop() } catch (_: Exception) { }
        c.controller.onChange = null
        c.controller.setServiceRunning(false)
        super.onDestroy()
    }
}

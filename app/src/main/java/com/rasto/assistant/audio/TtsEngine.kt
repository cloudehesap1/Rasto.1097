package com.rasto.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation

/** Android'in yerleşik TTS motoru üzerinde sesli cevap katmanı. Sağlayıcı arayüzü sayesinde değiştirilebilir. */
interface Speaker {
    suspend fun speak(text: String): Boolean
    fun stop()
    val isSpeaking: Boolean
}

class TtsEngine(private val context: Context) : Speaker {
    data class Config(val rate: Float, val pitch: Float, val voice: String, val volume: Float, val localeTag: String, val engine: String = "")

    @Volatile private var ready = CompletableDeferred<Boolean>()
    private val waiting = ConcurrentHashMap<String, CancellableContinuation<Boolean>>()
    @Volatile private var speaking = false
    var config: Config = Config(1f, 1f, "", 1f, "tr-TR")
    var lastError: String = ""
        private set

    /** Şu an kullanılan seslendirme motoru paketi ("" = telefonun varsayılanı) */
    @Volatile var currentEngine: String = ""
        private set
    private var tts: TextToSpeech = create("")

    private fun create(engine: String): TextToSpeech {
        val d = CompletableDeferred<Boolean>()
        ready = d
        val listener = TextToSpeech.OnInitListener { status ->
            d.complete(status == TextToSpeech.SUCCESS)
            if (status != TextToSpeech.SUCCESS) lastError = "Metin okuma motoru başlatılamadı"
        }
        val t = if (engine.isBlank()) TextToSpeech(context.applicationContext, listener) else TextToSpeech(context.applicationContext, listener, engine)
        currentEngine = engine
        setup(t)
        return t
    }

    /** Başka bir seslendirme motoruna geç (ör. Google, SherpaTTS/Piper, RHVoice) */
    @Synchronized
    fun useEngine(engine: String) {
        if (engine == currentEngine) return
        try { tts.stop(); tts.shutdown() } catch (_: Exception) { }
        tts = create(engine)
    }

    /** Telefonda yüklü seslendirme motorları (paket, görünen ad) */
    fun engines(): List<Pair<String, String>> = try { tts.engines.map { it.name to it.label } } catch (_: Exception) { emptyList() }

    private fun setup(tts: TextToSpeech) {
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { speaking = true }
            override fun onDone(utteranceId: String?) { finish(utteranceId, true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { finish(utteranceId, false) }
            override fun onError(utteranceId: String?, errorCode: Int) { finish(utteranceId, false) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(utteranceId, false) }
        })
    }

    private fun finish(id: String?, ok: Boolean) {
        speaking = false
        val c = id?.let { waiting.remove(it) } ?: return
        if (c.isActive) c.resume(ok)
    }

    override val isSpeaking: Boolean get() = speaking

    suspend fun isReady(): Boolean = withTimeoutOrNull(5000) { ready.await() } ?: false

    private fun apply() {
        val loc = Locale.forLanguageTag(config.localeTag)
        val r = tts.setLanguage(loc)
        lastError = if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
            "Cihazdaki seslendirme motorunda ${loc.displayLanguage} ses paketi yok" else ""
        tts.setSpeechRate(config.rate)
        tts.setPitch(config.pitch)
        if (config.voice.isNotBlank()) {
            tts.voices?.firstOrNull { it.name == config.voice }?.let { tts.voice = it }
        }
    }

    override suspend fun speak(text: String): Boolean {
        if (text.isBlank()) return true
        if (config.engine != currentEngine) useEngine(config.engine)
        if (!isReady()) {
            // Seçilen motor açılmadıysa telefonun varsayılanına dön (sessiz kalmasın)
            if (currentEngine.isNotBlank()) { useEngine(""); if (!isReady()) return false } else return false
        }
        apply()
        val focus = AudioFocus(context)
        focus.request(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        try {
            return suspendCancellableCoroutine<Boolean> { cont ->
                val id = UUID.randomUUID().toString()
                waiting[id] = cont
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, config.volume) }
                // "ROZA" büyük harfle yazılsa da harf harf değil "Roza" diye okunsun
                val spoken = text.replace(Regex("(?<![\\p{L}])ROZA(?![\\p{Lu}])"), "Roza")
                val res = tts.speak(spoken, TextToSpeech.QUEUE_FLUSH, params, id)
                if (res != TextToSpeech.SUCCESS) { waiting.remove(id); cont.resume(false) }
                cont.invokeOnCancellation { waiting.remove(id); tts.stop(); speaking = false }
            }
        } finally {
            focus.abandon()
        }
    }

    override fun stop() {
        tts.stop()
        speaking = false
        waiting.keys.toList().forEach { finish(it, false) }
    }

    fun voices(localeTag: String): List<Voice> {
        val lang = Locale.forLanguageTag(localeTag).language
        return try { tts.voices?.filter { it.locale.language == lang }?.sortedBy { it.name } ?: emptyList() } catch (_: Exception) { emptyList() }
    }

    fun engineName(): String = try { tts.defaultEngine ?: "" } catch (_: Exception) { "" }

    fun shutdown() { try { tts.stop(); tts.shutdown() } catch (_: Exception) {} }

    fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 160)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tg.release() }, 400)
        } catch (_: Exception) { }
    }
}

/** Dinlerken müziği duraklatmak, konuşurken kısmak için ses odağı. */
class AudioFocus(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var req: AudioFocusRequest? = null

    fun request(type: Int) {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val r = AudioFocusRequest.Builder(type).setAudioAttributes(attrs).setOnAudioFocusChangeListener { }.build()
        req = r
        try { am?.requestAudioFocus(r) } catch (_: Exception) {}
    }

    fun abandon() {
        req?.let { try { am?.abandonAudioFocusRequest(it) } catch (_: Exception) {} }
        req = null
    }
}

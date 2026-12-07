package com.rasto.assistant.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import kotlin.math.log10
import kotlin.math.sqrt

/** Arayüzdeki ses dalgası animasyonu için anlık mikrofon seviyesi (0..1). Ses kaydedilmez. */
object AudioLevel {
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    fun set(v: Float) { _level.value = v }
}

/**
 * 16 kHz mono PCM mikrofon okuyucu. Ses yalnızca bellekte işlenir; diske veya sunucuya yazılmaz.
 * Gürültü bastırma ve yankı engelleme cihaz destekliyorsa açılır.
 */
class AudioCapture(private val context: Context, private val useEffects: Boolean = true) : Closeable {
    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME = 1600 // 100 ms

        fun isCallActive(context: Context): Boolean {
            val am = context.getSystemService(AudioManager::class.java) ?: return false
            if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE) return true
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) return false
            // Bu modu kulaklık mikrofonu için RASTO açtıysa görüşme sayma; başka uygulamanın sesli görüşmesi varsa say
            if (!HeadsetMic.isActive) return true
            return try {
                am.activePlaybackConfigurations.any { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION }
            } catch (_: Exception) { false }
        }

        fun hasPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private var record: AudioRecord? = null
    private val effects = ArrayList<AudioEffect>()
    var lastError: String = ""
        private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!hasPermission(context)) { lastError = "Mikrofon izni verilmemiş"; return false }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { lastError = "Bu cihaz 16 kHz kaydı desteklemiyor"; return false }
        val size = maxOf(minBuf * 2, SAMPLE_RATE) // en az 0,5 sn tampon
        val r = try {
            // Kulaklık mikrofonu açıksa (komut dinlenirken) kaydı ona yönlendir
            val headset = HeadsetMic.inputDevice(context)
            val src = if (headset != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size).also { rec ->
                if (headset != null) try { rec.setPreferredDevice(headset) } catch (_: Exception) { }
            }
        } catch (e: Exception) {
            lastError = "Mikrofon açılamadı: ${e.message}"; return false
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release(); lastError = "Mikrofon başka bir uygulama tarafından kullanılıyor olabilir"; return false
        }
        // Donanım otomatik kazanç kontrolü (varsa): kısık sesi yükseltir
        try { if (android.media.audiofx.AutomaticGainControl.isAvailable()) android.media.audiofx.AutomaticGainControl.create(r.audioSessionId)?.let { it.enabled = true; effects.add(it) } } catch (_: Exception) { }
        if (useEffects) {
            try {
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.let { it.enabled = true; effects.add(it) }
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.let { it.enabled = true; effects.add(it) }
            } catch (_: Exception) { }
        }
        try {
            r.startRecording()
        } catch (e: Exception) {
            r.release(); lastError = "Kayıt başlatılamadı: ${e.message}"; return false
        }
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            r.release(); lastError = "Mikrofon şu an kullanılamıyor"; return false
        }
        record = r
        return true
    }

    /** Bloklayan okuma; okunan örnek sayısı ya da negatif hata kodu. */
    fun read(buf: ShortArray): Int = record?.read(buf, 0, buf.size) ?: -1

    override fun close() {
        effects.forEach { try { it.release() } catch (_: Exception) {} }
        effects.clear()
        record?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        record = null
        AudioLevel.set(0f)
    }
}

/** Enerji tabanlı ses aktivitesi algılama. Sessizlikte tanıyıcı çalıştırılmaz → düşük CPU/pil. */
class EnergyVad(sensitivity: Int) {
    private var noise = 120.0
    // Eşikler: sessiz/kısık konuşma da "konuşma" sayılsın diye mutlak alt sınır düşük tutulur;
    // asıl ayrımı ortam gürültüsüne göre uyarlanan eşik yapar.
    private val factor = when (sensitivity) { 0 -> 2.8; 2 -> 1.7; 3 -> 1.45; else -> 2.0 }
    private val minAbs = when (sensitivity) { 0 -> 350.0; 2 -> 80.0; 3 -> 45.0; else -> 120.0 }
    var level = 0f
        private set
    /** Son çerçevenin RMS değeri (yazılımsal kazanç için) */
    var rms = 0.0
        private set

    fun isSpeech(buf: ShortArray, n: Int = buf.size): Boolean {
        if (n <= 0) return false
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        rms = sqrt(sum / n)
        level = ((20 * log10(rms + 1.0) - 30) / 55).toFloat().coerceIn(0f, 1f)
        val speech = rms > maxOf(noise * factor, minAbs)
        if (!speech) noise = (noise * 0.95 + rms * 0.05).coerceIn(20.0, 4000.0)
        return speech
    }
}

/**
 * Yazılımsal otomatik kazanç: kısık/fısıltıya yakın konuşmayı tanıyıcı için yükseltir.
 * Kazanç yalnızca konuşma çerçevelerinde güncellenir, yumuşak değişir ve kırpılmayı önler.
 */
class SoftGain(private val maxGain: Double) {
    private var gain = 1.0
    private val target = 3500.0

    fun apply(buf: ShortArray, rms: Double, speech: Boolean): ShortArray {
        if (maxGain <= 1.0) return buf
        if (speech && rms > 1.0) {
            val want = (target / rms).coerceIn(1.0, maxGain)
            gain = if (want < gain) gain * 0.5 + want * 0.5 else gain * 0.85 + want * 0.15
        }
        if (gain <= 1.05) return buf
        val out = ShortArray(buf.size)
        for (i in buf.indices) out[i] = (buf[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
        return out
    }

    companion object {
        fun forSensitivity(s: Int) = SoftGain(when (s) { 0 -> 2.0; 2 -> 10.0; 3 -> 16.0; else -> 6.0 })
    }
}

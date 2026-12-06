package com.rasto.assistant.audio

import android.content.Context
import com.rasto.assistant.wake.WakeMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Recognizer
import kotlin.coroutines.coroutineContext

/**
 * Cihaz üzerinde "RASTO" uyandırma kelimesi algılayıcı.
 * - Ses AudioRecord ile 100 ms'lik parçalar halinde okunur.
 * - Enerji tabanlı VAD sessizlikte tanıyıcıyı hiç çalıştırmaz (pil dostu).
 * - Konuşma başlayınca Türkçe Vosk modeli yalnızca bellekte metne çevirir, metinde RASTO aranır.
 * - Hiçbir ses kaydedilmez ve hiçbir veri internete gönderilmez.
 */
class WakeWordEngine(
    private val context: Context,
    private val models: VoskModelManager,
) {
    sealed class Event {
        /** Uyandırma kelimesi algılandı; aynı cümlede söylenen komut varsa [trailing] içinde. */
        data class Wake(val trailing: String) : Event()
        data object Manual : Event()
        data object CallActive : Event()
        data class Failed(val reason: String) : Event()
    }

    /**
     * Uyandırma kelimesini bekler. Askıya alınır; iptal edilince mikrofonu bırakır.
     * @param manual elle tetikleme istendi mi (bildirimdeki "Dinle" butonu vb.)
     * @param onHeard test ekranı için tanıyıcının duyduğu metin
     */
    suspend fun awaitWake(
        sensitivity: Int,
        extraVariants: List<String>,
        useEffects: Boolean,
        manual: () -> Boolean,
        onHeard: (String) -> Unit = {},
    ): Event = withContext(Dispatchers.IO) {
        val model = models.ensureModel()
            ?: return@withContext manualOnly(manual)
        val matcher = WakeMatcher(extraVariants, sensitivity)
        val rec = try { Recognizer(model, AudioCapture.SAMPLE_RATE.toFloat()) } catch (e: Throwable) {
            return@withContext Event.Failed("Tanıyıcı başlatılamadı: ${e.message}")
        }
        val capture = AudioCapture(context, useEffects)
        try {
            if (!capture.start()) return@withContext Event.Failed(capture.lastError)
            val vad = EnergyVad(sensitivity)
            val frame = ShortArray(AudioCapture.FRAME)
            val preRoll = ArrayDeque<ShortArray>()
            var inSpeech = false
            var silence = 0
            var speechFrames = 0
            var detected = false
            var callCheck = 0
            var errors = 0
            while (true) {
                coroutineContext.ensureActive()
                if (manual()) return@withContext Event.Manual
                if (++callCheck >= 10) { // ~1 sn'de bir
                    callCheck = 0
                    if (AudioCapture.isCallActive(context)) return@withContext Event.CallActive
                }
                val n = capture.read(frame)
                if (n <= 0) {
                    if (++errors > 20) return@withContext Event.Failed("Mikrofon okunamıyor (kod $n)")
                    delay(50); continue
                }
                errors = 0
                val chunk = frame.copyOf(n)
                val speech = vad.isSpeech(chunk, n)
                AudioLevel.set(vad.level)
                if (!inSpeech) {
                    preRoll.addLast(chunk)
                    if (preRoll.size > 4) preRoll.removeFirst()
                    if (speech) {
                        inSpeech = true; silence = 0; speechFrames = 0; detected = false
                        for (p in preRoll) rec.acceptWaveForm(p, p.size)
                        preRoll.clear()
                    }
                    continue
                }
                val isFinal = rec.acceptWaveForm(chunk, chunk.size)
                speechFrames++
                silence = if (speech) 0 else silence + 1
                val text = if (isFinal) field(rec.result, "text") else field(rec.partialResult, "partial")
                if (text.isNotBlank()) onHeard(text)
                if (!detected && matcher.find(text) != null) detected = true
                val endSilence = if (detected) 6 else 8
                if (isFinal || silence >= endSilence || speechFrames > 120) {
                    val finalText = if (isFinal) text else field(rec.finalResult, "text")
                    if (finalText.isNotBlank() && !isFinal) onHeard(finalText)
                    rec.reset()
                    inSpeech = false
                    val m = matcher.find(finalText) ?: if (detected) matcher.find(text) else null
                    if (m != null) return@withContext Event.Wake(m.trailing.trim())
                    detected = false
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Event.Failed("beklenmeyen çıkış")
        } finally {
            capture.close()
            try { rec.close() } catch (_: Throwable) {}
        }
    }

    /** Model yoksa yalnızca elle tetikleme beklenir. */
    private suspend fun manualOnly(manual: () -> Boolean): Event {
        while (true) {
            coroutineContext.ensureActive()
            if (manual()) return Event.Manual
            delay(200)
        }
    }

    private fun field(json: String, key: String): String = try {
        JSONObject(json).optString(key, "")
    } catch (_: Exception) { "" }
}

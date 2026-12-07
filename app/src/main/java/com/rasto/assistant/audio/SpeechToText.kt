package com.rasto.assistant.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

sealed class SttResult {
    data class Text(val text: String, val engine: String) : SttResult()
    data object NoSpeech : SttResult()
    data class Error(val message: String, val canFallback: Boolean) : SttResult()
}

interface SpeechToText {
    /**
     * @param maxMs konuşmanın BAŞLAMASI için beklenecek süre. Konuşma başladıktan sonra cümle yarıda kesilmez;
     *              kullanıcı [silenceMs] kadar susunca (en fazla [HARD_CAP_MS]) biter.
     */
    suspend fun listen(maxMs: Long, silenceMs: Long = 1500, onPartial: (String) -> Unit = {}): SttResult

    companion object { const val HARD_CAP_MS = 30_000L }
}

/** Android'in sistem ses tanıma servisi (genellikle Google). Türkçe doğruluğu yüksektir. */
class AndroidSpeechToText(private val context: Context, private val localeTag: () -> String) : SpeechToText {

    fun available(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    override suspend fun listen(maxMs: Long, silenceMs: Long, onPartial: (String) -> Unit): SttResult = withContext(Dispatchers.Main) {
        if (!available()) return@withContext SttResult.Error("Cihazda ses tanıma servisi bulunamadı", true)
        suspendCancellableCoroutine<SttResult> { cont ->
            val done = AtomicBoolean(false)
            val began = AtomicBoolean(false)
            val handler = Handler(Looper.getMainLooper())
            val sr = try { SpeechRecognizer.createSpeechRecognizer(context) } catch (e: Exception) {
                cont.resume(SttResult.Error("Ses tanıma başlatılamadı", true)); return@suspendCancellableCoroutine
            }
            fun finish(r: SttResult) {
                if (done.compareAndSet(false, true)) {
                    handler.removeCallbacksAndMessages(null)
                    try { sr.destroy() } catch (_: Exception) {}
                    if (cont.isActive) cont.resume(r)
                }
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() { began.set(true) }
                override fun onRmsChanged(rmsdB: Float) { AudioLevel.set(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val r = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SttResult.NoSpeech
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                            SttResult.Error("İnternet olmadan Android ses tanıma çalışmadı", true)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SttResult.Error("Ses tanıma izni yok", true)
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> SttResult.Error("Ses tanıma meşgul", true)
                        SpeechRecognizer.ERROR_AUDIO -> SttResult.Error("Mikrofon hatası", true)
                        else -> SttResult.Error("Ses tanıma hatası ($error)", true)
                    }
                    finish(r)
                }
                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = list?.firstOrNull { it.isNotBlank() }
                    finish(if (best != null) SttResult.Text(best, "android") else SttResult.NoSpeech)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { began.set(true); onPartial(it) }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val tag = localeTag()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, (silenceMs - 300).coerceAtLeast(700))
            }
            // Konuşma hiç başlamadıysa bırak; başladıysa kullanıcı susana kadar dinlemeye devam et
            handler.postDelayed({
                if (!began.get()) {
                    try { sr.stopListening() } catch (_: Exception) {}
                    handler.postDelayed({ finish(SttResult.NoSpeech) }, 2500)
                }
            }, maxMs)
            handler.postDelayed({
                try { sr.stopListening() } catch (_: Exception) {}
                handler.postDelayed({ finish(SttResult.NoSpeech) }, 2500)
            }, SpeechToText.HARD_CAP_MS)
            cont.invokeOnCancellation {
                Handler(Looper.getMainLooper()).post {
                    if (done.compareAndSet(false, true)) {
                        try { sr.cancel(); sr.destroy() } catch (_: Exception) {}
                    }
                }
            }
            try { sr.startListening(intent) } catch (e: Exception) { finish(SttResult.Error("Dinleme başlatılamadı", true)) }
        }
    }
}

/** Tamamen çevrimdışı Türkçe tanıma (Vosk). İnternet yokken ya da Android tanıyıcı çalışmazken kullanılır. */
class OfflineSpeechToText(
    private val context: Context,
    private val models: VoskModelManager,
    private val useEffects: () -> Boolean,
) : SpeechToText {
    override suspend fun listen(maxMs: Long, silenceMs: Long, onPartial: (String) -> Unit): SttResult = withContext(Dispatchers.IO) {
        val model = models.ensureModel() ?: return@withContext SttResult.Error("Çevrimdışı ses modeli yüklü değil", false)
        val rec = try { Recognizer(model, AudioCapture.SAMPLE_RATE.toFloat()) } catch (e: Throwable) {
            return@withContext SttResult.Error("Çevrimdışı tanıyıcı açılamadı", false)
        }
        val cap = AudioCapture(context, useEffects())
        try {
            if (!cap.start()) return@withContext SttResult.Error(cap.lastError, false)
            val vad = EnergyVad(2)
            val gain = SoftGain(8.0)
            val frame = ShortArray(AudioCapture.FRAME)
            val start = System.currentTimeMillis()
            var started = false
            var lastSpeech = start
            val buf = StringBuilder()
            while (true) {
                coroutineContext.ensureActive()
                val n = cap.read(frame)
                if (n <= 0) { delay(30); continue }
                val speech = vad.isSpeech(frame, n)
                AudioLevel.set(vad.level)
                val boosted = gain.apply(frame.copyOf(n), vad.rms, speech)
                val elapsed = System.currentTimeMillis() - start
                if (!started) {
                    if (speech) started = true
                    else if (elapsed > maxMs) return@withContext SttResult.NoSpeech
                }
                if (rec.acceptWaveForm(boosted, n)) {
                    val t = field(rec.result, "text"); if (t.isNotBlank()) { buf.append(t).append(' '); onPartial(buf.toString()) }
                } else {
                    val p = field(rec.partialResult, "partial"); if (p.isNotBlank()) onPartial(buf.toString() + p)
                }
                if (speech) lastSpeech = System.currentTimeMillis()
                if (started && System.currentTimeMillis() - lastSpeech > silenceMs) break
                if (elapsed > SpeechToText.HARD_CAP_MS) break
            }
            buf.append(field(rec.finalResult, "text"))
            val text = buf.toString().trim()
            if (text.isBlank()) SttResult.NoSpeech else SttResult.Text(text, "çevrimdışı")
        } finally {
            cap.close()
            try { rec.close() } catch (_: Throwable) {}
        }
    }

    private fun field(json: String, key: String): String = try { JSONObject(json).optString(key, "") } catch (_: Exception) { "" }
}

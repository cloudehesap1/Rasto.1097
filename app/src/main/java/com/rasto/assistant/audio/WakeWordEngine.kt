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
        // İkinci tanıyıcı: yalnızca "rasto"ya benzeyen kelimelerle sınırlı dilbilgisi (anahtar kelime avcısı).
        // Model sözlüğünde olmayan kelimeleri Vosk sessizce yok sayar.
        val grammar = try {
            Recognizer(model, AudioCapture.SAMPLE_RATE.toFloat(), grammarJson(extraVariants)).also { it.setWords(true) }
        } catch (e: Throwable) { null }
        val minConf = when (sensitivity) { 0 -> 0.92; 2 -> 0.7; 3 -> 0.62; else -> 0.8 }
        val capture = AudioCapture(context, useEffects)
        try {
            if (!capture.start()) return@withContext Event.Failed(capture.lastError)
            val vad = EnergyVad(sensitivity)
            val gain = SoftGain.forSensitivity(sensitivity)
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
                val raw = frame.copyOf(n)
                val speech = vad.isSpeech(raw, n)
                // Kısık sesi tanıyıcı için yükselt
                val chunk = gain.apply(raw, vad.rms, speech)
                AudioLevel.set(vad.level)
                if (!inSpeech) {
                    preRoll.addLast(chunk)
                    if (preRoll.size > 8) preRoll.removeFirst() // 0,8 sn: kelimenin başı kesilmesin
                    if (speech) {
                        inSpeech = true; silence = 0; speechFrames = 0; detected = false
                        for (p in preRoll) { rec.acceptWaveForm(p, p.size); grammar?.acceptWaveForm(p, p.size) }
                        preRoll.clear()
                    }
                    continue
                }
                val isFinal = rec.acceptWaveForm(chunk, chunk.size)
                val gFinal = grammar?.acceptWaveForm(chunk, chunk.size) ?: false
                speechFrames++
                silence = if (speech) 0 else silence + 1
                val text = if (isFinal) field(rec.result, "text") else field(rec.partialResult, "partial")
                val gPartial = if (grammar != null && !gFinal) field(grammar.partialResult, "partial") else ""
                if (text.isNotBlank() || gPartial.isNotBlank()) onHeard(display(text, gPartial))
                if (!detected && matcher.find(text) != null) detected = true
                val endSilence = if (detected) 6 else 8
                if (isFinal || gFinal || silence >= endSilence || speechFrames > 120) {
                    val finalText = if (isFinal) text else field(rec.finalResult, "text")
                    val gJson = if (grammar == null) "" else if (gFinal) grammar.result else grammar.finalResult
                    val gText = field(gJson, "text")
                    onHeard(display(finalText, gText))
                    rec.reset(); grammar?.reset()
                    inSpeech = false
                    val m = matcher.find(finalText) ?: if (detected) matcher.find(text) else null
                    if (m != null) return@withContext Event.Wake(m.trailing.trim())
                    // Dilbilgisi tanıyıcısı tek başına yetmez: serbest tanıyıcı da "ra.."ya benzer bir şey duymuş olmalı
                    if (speechFrames >= 3 && grammarHit(gText, gJson, minConf, finalText) && corroborated(finalText)) {
                        // Komut aynı cümlede söylendiyse serbest tanıyıcıdan "rasto"dan sonrasını almaya çalış
                        val words = finalText.split(' ').filter { it.isNotBlank() }
                        val trailing = if (words.size >= 3) words.drop(1).joinToString(" ") else ""
                        return@withContext Event.Wake(trailing)
                    }
                    detected = false
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Event.Failed("beklenmeyen çıkış")
        } finally {
            capture.close()
            try { rec.close() } catch (_: Throwable) {}
            try { grammar?.close() } catch (_: Throwable) {}
        }
    }

    /** Serbest tanıyıcının metninde "rasto"ya yakın bir kelime (ya da bitişik iki kelime) var mı? */
    private fun corroborated(free: String): Boolean {
        val w = com.rasto.assistant.core.text.TurkishText.normalize(free).split(' ').filter { it.isNotBlank() }
            .map { com.rasto.assistant.core.text.TurkishText.asciiFold(it) }
        if (w.isEmpty() || w.size > 6) return false
        val cands = w + w.zipWithNext { a, b -> a + b }
        return cands.any { t -> t.length in 4..7 && (t.startsWith("ra") || t.startsWith("re") || t.startsWith("ro")) &&
            com.rasto.assistant.core.text.TurkishText.levenshtein(t, "rasto") <= 2 }
    }

    private fun display(free: String, gram: String): String =
        if (gram.isBlank() || gram == "[unk]") free else "$free   [anahtar: $gram]"

    private fun grammarJson(extra: List<String>): String {
        val words = linkedSetOf(
            "rasto", "rasta", "rastu", "rastı", "rasti", "rastö", "raston", "rastom", "rasdo", "rosto", "resto",
            "rast o", "ras to", "rast u", "raz to", "ras do", "rasa o"
        )
        extra.forEach { if (it.isNotBlank()) words.add(it.trim().lowercase()) }
        val arr = org.json.JSONArray()
        words.forEach { arr.put(it) }
        arr.put("[unk]")
        return arr.toString()
    }

    /**
     * Dilbilgisi tanıyıcısı "rasto" benzeri bir şey çıkardı mı? Güven puanı yeterli mi?
     * Uzun cümlelerin ortasında geçen tek "rast" kelimesi uyandırmaz.
     */
    private fun grammarHit(gText: String, gJson: String?, minConf: Double, freeText: String): Boolean {
        val t = gText.replace("[unk]", " ").trim()
        if (t.isBlank()) return false
        val joined = t.replace(" ", "")
        val strong = joined in setOf("rasto", "rasta", "rastu", "rastö", "raston", "rastom", "rasdo", "razto", "rosto", "rasao")
        val weak = joined in setOf("rastı", "rasti", "resto")
        if (!strong && !weak) return false
        if (gJson == null) return strong // kısmi sonuçta yalnızca güçlü eşleşme
        val freeCount = freeText.split(' ').count { it.isNotBlank() }
        // "rast", "ras" gibi gerçek kelimeler yalnızca tek başına söylendiyse sayılır
        if (weak && freeCount > 2) return false
        val confs = try {
            val arr = JSONObject(gJson).optJSONArray("result")
            if (arr == null) emptyList() else (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optString("word") != "[unk]" }.map { it.optDouble("conf", 0.0) }
        } catch (_: Exception) { emptyList() }
        val conf = if (confs.isEmpty()) 0.0 else confs.average()
        val freeWords = freeText.split(' ').count { it.isNotBlank() }
        val need = if (weak) minConf + 0.15 else minConf
        // Serbest metin çok uzunsa (normal konuşma) daha yüksek güven iste
        return conf >= (if (freeWords > 4) need + 0.1 else need)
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

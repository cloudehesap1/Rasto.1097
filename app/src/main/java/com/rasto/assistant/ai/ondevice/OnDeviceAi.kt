package com.rasto.assistant.ai.ondevice

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.rasto.assistant.ai.llm.LlmClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Telefonda çalışan açık kaynak yapay zekâ (Qwen 2.5 Instruct, Apache-2.0, litert-community).
 * Model bir kez indirilir; sonra internetsiz, anahtarsız, ücretsiz çalışır.
 */
class OnDeviceAi(private val context: Context, private val scope: CoroutineScope) {

    data class ModelInfo(val id: String, val title: String, val description: String, val repo: String, val file: String, val sizeMb: Int)

    sealed class State {
        data object NotDownloaded : State()
        /** note: neden ilerlemediği (Wi-Fi bekleniyor vb.); direct: RASTO'nun kendi indiricisi */
        data class Downloading(val progress: Float, val note: String = "", val direct: Boolean = false) : State()
        data object Ready : State()
        data class Error(val message: String) : State()
    }

    val models = listOf(
        ModelInfo("qwen-0.5b", "Hızlı – Qwen 2.5 (0,5B)", "Hızlı cevap verir, basit sorular için yeterli.", "litert-community/Qwen2.5-0.5B-Instruct", "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 546),
        ModelInfo("qwen-1.5b", "Akıllı – Qwen 2.5 (1,5B)", "Daha doğru ve doğal Türkçe; biraz daha yavaş.", "litert-community/Qwen2.5-1.5B-Instruct", "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 1597),
        ModelInfo("gemma4-e2b", "En akıllı – Gemma 4 (E2B)", "Google'ın açık kaynak modeli (Apache-2.0). Türkçeyi en iyi anlayan seçenek: ne demek istediğini kavrar. Büyük dosya, Wi-Fi ile indir.", "litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", 2580),
    )

    private val prefs = context.getSharedPreferences("ondevice_ai", Context.MODE_PRIVATE)
    private val dir: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "models").apply { mkdirs() }

    private val _states = MutableStateFlow(models.associate { it.id to stateOf(it) })
    val states: StateFlow<Map<String, State>> = _states

    fun fileOf(m: ModelInfo) = File(dir, m.file)

    private fun stateOf(m: ModelInfo): State {
        val f = fileOf(m)
        return if (f.exists() && f.length() >= m.sizeMb * 1_000_000L * 0.98) State.Ready else State.NotDownloaded
    }

    fun refresh() { _states.value = models.associate { m -> m.id to (if (_states.value[m.id] is State.Downloading) _states.value[m.id]!! else stateOf(m)) } }

    fun readyModels(): List<ModelInfo> = models.filter { stateOf(it) is State.Ready }

    /** Sistem indirme yöneticisi ile indirir: uygulama kapansa da devam eder, bildirimde ilerleme görünür. */
    fun download(id: String) {
        val m = models.first { it.id == id }
        val dm = context.getSystemService(DownloadManager::class.java) ?: return
        fileOf(m).delete()
        val req = DownloadManager.Request(Uri.parse("https://huggingface.co/${m.repo}/resolve/main/${m.file}?download=true"))
            .setTitle("RASTO yapay zekâ modeli")
            .setDescription(m.title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(fileOf(m)))
            .setAllowedOverMetered(true)
        val dlId = dm.enqueue(req)
        prefs.edit().putLong("dl_$id", dlId).apply()
        watch(m, dlId)
    }

    /** Uygulama açılışında yarım kalmış indirmeleri izlemeye devam et. */
    fun resumeWatching() {
        models.forEach { m -> val dl = prefs.getLong("dl_${m.id}", -1); if (dl > 0 && stateOf(m) !is State.Ready) watch(m, dl) }
        // Yarım kalan doğrudan indirmeye kaldığı yerden devam et
        models.forEach { m -> if (prefs.getBoolean("direct_${m.id}", false) && stateOf(m) !is State.Ready) downloadDirect(m.id) }
    }

    private fun watch(m: ModelInfo, dlId: Long) {
        scope.launch {
            val dm = context.getSystemService(DownloadManager::class.java) ?: return@launch
            while (true) {
                if (prefs.getLong("dl_${m.id}", -1) != dlId) break // doğrudan indirmeye geçildi ya da iptal edildi
                val c = dm.query(DownloadManager.Query().setFilterById(dlId)) ?: break
                if (!c.moveToFirst()) { c.close(); prefs.edit().remove("dl_${m.id}").apply(); set(m.id, stateOf(m)); break }
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).takeIf { it > 0 } ?: (m.sizeMb * 1_000_000L)
                val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                c.close()
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> { prefs.edit().remove("dl_${m.id}").apply(); set(m.id, stateOf(m)); break }
                    DownloadManager.STATUS_FAILED -> { prefs.edit().remove("dl_${m.id}").apply(); set(m.id, State.Error("İndirme başarısız (kod $reason). İnternet bağlantını ve boş alanı kontrol et.")); break }
                    else -> {
                        val note = when (status) {
                            DownloadManager.STATUS_PENDING -> "Sırada bekliyor"
                            DownloadManager.STATUS_PAUSED -> when (reason) {
                                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Wi-Fi bekleniyor: dosya büyük olduğu için telefon mobil veriyle indirmiyor"
                                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "İnternet bağlantısı bekleniyor"
                                DownloadManager.PAUSED_WAITING_TO_RETRY -> "Bağlantı koptu, tekrar denenecek"
                                else -> "Duraklatıldı"
                            }
                            else -> ""
                        }
                        set(m.id, State.Downloading((done.toFloat() / total).coerceIn(0f, 1f), note))
                    }
                }
                delay(1000)
            }
        }
    }

    private val directJobs = HashMap<String, kotlinx.coroutines.Job>()
    private fun partOf(m: ModelInfo) = File(dir, m.file + ".part")

    /**
     * RASTO'nun kendi indiricisi: mobil veriyle de indirir, kopan bağlantıda kaldığı yerden devam eder.
     * Sistem indirme yöneticisi "Wi-Fi bekleniyor"da takılırsa kullanılır.
     */
    fun downloadDirect(id: String) {
        val m = models.first { it.id == id }
        // Sistem indirmesini durdur
        val dl = prefs.getLong("dl_$id", -1)
        if (dl > 0) try { context.getSystemService(DownloadManager::class.java)?.remove(dl) } catch (_: Exception) { }
        prefs.edit().remove("dl_$id").putBoolean("direct_$id", true).apply()
        if (directJobs[id]?.isActive == true) return
        set(id, State.Downloading(0f, "Bağlanıyor…", true))
        directJobs[id] = scope.launch(Dispatchers.IO) {
            val part = partOf(m)
            var attempts = 0
            while (true) {
                try {
                    val have = if (part.exists()) part.length() else 0L
                    val conn = java.net.URL("https://huggingface.co/${m.repo}/resolve/main/${m.file}?download=true").openConnection() as java.net.HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 20_000; conn.readTimeout = 30_000
                    if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                    val code = conn.responseCode
                    if (code == 416) break // zaten tamam
                    if (code !in 200..299) throw java.io.IOException("Sunucu cevabı $code")
                    val append = code == 206
                    val total = (if (append) have else 0L) + conn.contentLengthLong.coerceAtLeast(0L)
                    var done = if (append) have else 0L
                    var lastUi = 0L
                    conn.inputStream.use { input ->
                        java.io.FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 700) {
                                    lastUi = now
                                    val t = if (total > 0) total else m.sizeMb * 1_000_000L
                                    set(id, State.Downloading((done.toFloat() / t).coerceIn(0f, 1f), "Mobil veri / Wi-Fi ile indiriliyor: ${done / 1_000_000} / ${t / 1_000_000} MB", true))
                                }
                            }
                        }
                    }
                    if (total > 0 && part.length() < total) throw java.io.IOException("Bağlantı yarıda kesildi")
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    attempts++
                    if (attempts > 8) {
                        set(id, State.Error("İndirme durdu: ${e.message}. \"Tekrar dene\" dersen kaldığı yerden devam eder."))
                        return@launch
                    }
                    set(id, State.Downloading(((if (part.exists()) part.length() else 0L).toFloat() / (m.sizeMb * 1_000_000L)).coerceIn(0f, 1f), "Bağlantı koptu, ${attempts}. kez yeniden deneniyor…", true))
                    delay(3000L * attempts)
                }
            }
            val f = fileOf(m); f.delete()
            if (!part.renameTo(f)) { part.copyTo(f, true); part.delete() }
            prefs.edit().remove("direct_$id").apply()
            set(id, stateOf(m))
        }
    }

    fun cancel(id: String) {
        directJobs.remove(id)?.cancel()
        prefs.edit().remove("direct_$id").apply()
        models.firstOrNull { it.id == id }?.let { partOf(it).delete() }
        val dl = prefs.getLong("dl_$id", -1)
        if (dl > 0) context.getSystemService(DownloadManager::class.java)?.remove(dl)
        prefs.edit().remove("dl_$id").apply()
        models.firstOrNull { it.id == id }?.let { fileOf(it).delete() }
        set(id, State.NotDownloaded)
    }

    fun delete(id: String) {
        unload()
        cancel(id)
    }

    private fun set(id: String, s: State) { _states.value = _states.value + (id to s) }

    // ---------------- çalıştırma ----------------
    private val mutex = Mutex()
    @Volatile private var engine: LlmInference? = null
    @Volatile private var loadedId: String? = null

    @Volatile private var lm: com.google.ai.edge.litertlm.Engine? = null

    fun unload() {
        try { engine?.close() } catch (_: Throwable) { }
        try { lm?.close() } catch (_: Throwable) { }
        engine = null; lm = null; loadedId = null
    }

    @Volatile private var lmHasAudio = false

    /** LiteRT-LM motorunu yükler: önce GPU, olmazsa CPU; ses girişi (Gemma 4 dinleme) için ses yürütücüsü de açılır. */
    private fun ensureLm(m: ModelInfo) {
        if (lm != null && loadedId == m.id) return
        unload()
        val path = fileOf(m).absolutePath
        val gpu: com.google.ai.edge.litertlm.Backend = com.google.ai.edge.litertlm.Backend.GPU()
        val cpu: com.google.ai.edge.litertlm.Backend = com.google.ai.edge.litertlm.Backend.CPU()
        val tries: List<Triple<com.google.ai.edge.litertlm.Backend, com.google.ai.edge.litertlm.Backend?, Boolean>> = listOf(
            Triple(gpu, com.google.ai.edge.litertlm.Backend.CPU(), true),
            Triple(cpu, com.google.ai.edge.litertlm.Backend.CPU(), true),
            Triple(com.google.ai.edge.litertlm.Backend.GPU(), null, false),
            Triple(com.google.ai.edge.litertlm.Backend.CPU(), null, false),
        )
        var last: Throwable? = null
        for ((b, audio, hasAudio) in tries) {
            try {
                val e = com.google.ai.edge.litertlm.Engine(com.google.ai.edge.litertlm.EngineConfig(modelPath = path, backend = b, audioBackend = audio, cacheDir = context.cacheDir.path))
                e.initialize()
                lm = e; loadedId = m.id; lmHasAudio = hasAudio
                return
            } catch (t: Throwable) { last = t }
        }
        throw IllegalStateException("Gemma yüklenemedi: ${last?.message}")
    }

    /** Gemma 4 ses dinleme hazır mı (model indirildi mi) */
    fun canTranscribe(): Boolean = readyModels().any { it.file.endsWith(".litertlm") }

    /** Gemma 4 ile konuşmayı yazıya çevirir (WAV, 16 kHz mono). Model yoksa ya da ses desteklenmiyorsa null. */
    suspend fun transcribe(wav: File, languageName: String = "Turkish"): String? = mutex.withLock {
        withContext(Dispatchers.Default) {
            val m = readyModels().firstOrNull { it.file.endsWith(".litertlm") } ?: return@withContext null
            ensureLm(m)
            if (!lmHasAudio) return@withContext null
            val conv = lm!!.createConversation(
                com.google.ai.edge.litertlm.ConversationConfig(
                    samplerConfig = com.google.ai.edge.litertlm.SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                )
            )
            try {
                val prompt = "Transcribe the following speech segment in $languageName into $languageName text.\n\n" +
                    "Follow these specific instructions for formatting the answer:\n* Only output the transcription, with no newlines."
                val msg = com.google.ai.edge.litertlm.Message.of(
                    com.google.ai.edge.litertlm.Content.AudioFile(wav.absolutePath),
                    com.google.ai.edge.litertlm.Content.Text(prompt),
                )
                conv.sendMessage(msg).toString().trim().replace("\n", " ").takeIf { it.isNotBlank() }
            } finally {
                try { conv.close() } catch (_: Throwable) { }
            }
        }
    }

    /** LiteRT-LM (.litertlm, ör. Gemma 4) ile metin üretimi */
    private fun liteRtComplete(m: ModelInfo, system: String, messages: List<Pair<String, String>>): String {
        ensureLm(m)
        val conv = lm!!.createConversation(
            com.google.ai.edge.litertlm.ConversationConfig(
                systemInstruction = com.google.ai.edge.litertlm.Contents.of(system),
                samplerConfig = com.google.ai.edge.litertlm.SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
            )
        )
        try {
            // Önceki konuşma satırlarını bağlam olarak ekle, son kullanıcı mesajını gönder
            val prior = messages.dropLast(1).takeLast(4).joinToString("\n") { (r, t) -> (if (r == "assistant") "Asistan: " else "Kullanıcı: ") + t.take(600) }
            val last = messages.lastOrNull()?.second ?: ""
            val text = if (prior.isBlank()) last else "Önceki konuşma:\n$prior\n\nŞimdi: $last"
            return conv.sendMessage(com.google.ai.edge.litertlm.Message.of(text)).toString().trim()
        } finally {
            try { conv.close() } catch (_: Throwable) { }
        }
    }

    /** Tercih edilen (ya da indirilmiş en büyük) model için istemci; model yoksa null. */
    fun client(preferredId: String): LlmClient? {
        val ready = readyModels()
        if (ready.isEmpty()) return null
        val m = ready.firstOrNull { it.id == preferredId } ?: ready.maxBy { it.sizeMb }
        return Client(m)
    }

    private inner class Client(val m: ModelInfo) : LlmClient {
        override val label = m.title
        override val onDevice = true

        override suspend fun complete(system: String, messages: List<Pair<String, String>>, json: Boolean): String = mutex.withLock {
            withContext(Dispatchers.Default) {
                if (m.file.endsWith(".litertlm")) return@withContext liteRtComplete(m, system, messages)
                if (engine == null || loadedId != m.id) {
                    unload()
                    val opts = LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(fileOf(m).absolutePath)
                        .setMaxTokens(1280)
                        .build()
                    engine = LlmInference.createFromOptions(context, opts)
                    loadedId = m.id
                }
                // Qwen sohbet şablonu; bağlam 1280 belirteçle sınırlı olduğu için kısa tutulur
                val sb = StringBuilder()
                sb.append("<|im_start|>system\n").append(system.take(1200)).append("<|im_end|>\n")
                messages.takeLast(4).forEach { (r, t) ->
                    sb.append("<|im_start|>").append(if (r == "assistant") "assistant" else "user").append("\n").append(t.take(1800)).append("<|im_end|>\n")
                }
                sb.append("<|im_start|>assistant\n")
                val out = engine!!.generateResponse(sb.toString())
                out.replace("<|im_end|>", "").replace("<|endoftext|>", "").trim()
            }
        }
    }
}

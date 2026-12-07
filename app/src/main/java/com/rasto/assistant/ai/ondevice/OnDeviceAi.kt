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
        data class Downloading(val progress: Float) : State()
        data object Ready : State()
        data class Error(val message: String) : State()
    }

    val models = listOf(
        ModelInfo("qwen-0.5b", "Hızlı – Qwen 2.5 (0,5B)", "Hızlı cevap verir, basit sorular için yeterli.", "litert-community/Qwen2.5-0.5B-Instruct", "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 546),
        ModelInfo("qwen-1.5b", "Akıllı – Qwen 2.5 (1,5B)", "Daha doğru ve doğal Türkçe; biraz daha yavaş.", "litert-community/Qwen2.5-1.5B-Instruct", "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 1597),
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
    }

    private fun watch(m: ModelInfo, dlId: Long) {
        scope.launch {
            val dm = context.getSystemService(DownloadManager::class.java) ?: return@launch
            while (true) {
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
                    else -> set(m.id, State.Downloading((done.toFloat() / total).coerceIn(0f, 1f)))
                }
                delay(1000)
            }
        }
    }

    fun cancel(id: String) {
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

    fun unload() {
        try { engine?.close() } catch (_: Throwable) { }
        engine = null; loadedId = null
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

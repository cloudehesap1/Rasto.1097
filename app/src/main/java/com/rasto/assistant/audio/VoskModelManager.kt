package com.rasto.assistant.audio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Türkçe Vosk modelini (vosk-model-small-tr-0.3, Apache-2.0) yönetir.
 * Model APK içinde gelir; yoksa uygulama içinden indirilebilir. Model tamamen cihazda çalışır.
 */
class VoskModelManager(private val context: Context) {

    sealed class Status {
        data object Missing : Status()
        data class Preparing(val message: String, val progress: Float = -1f) : Status()
        data object Ready : Status()
        data class Error(val message: String) : Status()
    }

    companion object {
        const val ASSET_DIR = "vosk-model-tr"
        const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-tr-0.3.zip"
    }

    private val dir = File(context.filesDir, ASSET_DIR)
    private val marker = File(dir, ".installed")
    private val mutex = Mutex()
    @Volatile private var model: Model? = null

    private val _status = MutableStateFlow<Status>(if (installed()) Status.Ready else Status.Missing)
    val status: StateFlow<Status> = _status

    fun installed(): Boolean = marker.exists() && (File(dir, "am/final.mdl").exists() || File(dir, "final.mdl").exists())

    fun isBundled(): Boolean = try {
        context.assets.list(ASSET_DIR)?.isNotEmpty() == true
    } catch (_: Exception) { false }

    fun loadedModel(): Model? = model

    /** Modeli hazırlar ve yükler. Model yoksa ve APK içinde de değilse null döner. */
    suspend fun ensureModel(): Model? = mutex.withLock {
        model?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            try {
                if (!installed()) {
                    if (!isBundled()) { _status.value = Status.Missing; return@withContext null }
                    _status.value = Status.Preparing("Ses modeli hazırlanıyor…")
                    dir.deleteRecursively()
                    copyAsset(ASSET_DIR, dir)
                    marker.writeText("ok")
                }
                _status.value = Status.Preparing("Ses modeli yükleniyor…")
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                val m = Model(dir.absolutePath)
                model = m
                _status.value = Status.Ready
                m
            } catch (e: Throwable) {
                _status.value = Status.Error("Ses modeli yüklenemedi: ${e.message}")
                null
            }
        }
    }

    private fun copyAsset(path: String, target: File) {
        val children = context.assets.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            context.assets.open(path).use { input -> FileOutputStream(target).use { input.copyTo(it) } }
        } else {
            target.mkdirs()
            for (c in children) copyAsset("$path/$c", File(target, c))
        }
    }

    /** İnternetten modeli indirir (≈35 MB). Yalnızca kullanıcı isterse çağrılır. */
    suspend fun download(): Boolean = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "vosk-tr.zip")
        try {
            _status.value = Status.Preparing("Model indiriliyor…", 0f)
            val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000; conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) _status.value = Status.Preparing("Model indiriliyor…", done.toFloat() / total)
                    }
                }
            }
            _status.value = Status.Preparing("Model açılıyor…")
            dir.deleteRecursively(); dir.mkdirs()
            ZipInputStream(tmp.inputStream().buffered()).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    val rel = e.name.substringAfter('/', "")
                    if (rel.isEmpty() || rel.contains("..")) continue
                    val f = File(dir, rel)
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        FileOutputStream(f).use { zis.copyTo(it) }
                    }
                }
            }
            marker.writeText("ok")
            mutex.withLock { model?.close(); model = null }
            _status.value = Status.Ready
            true
        } catch (e: Exception) {
            _status.value = Status.Error("İndirme başarısız: ${e.message}")
            false
        } finally {
            tmp.delete()
        }
    }
}

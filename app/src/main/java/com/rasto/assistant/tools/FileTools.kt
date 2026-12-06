package com.rasto.assistant.tools

import android.content.ContentUris
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.text.TurkishText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class FoundFile(val name: String, val path: String?, val uri: Uri?, val size: Long, val modified: Long, val mime: String?)

/** Dosya asistanı. "Tüm dosyalara erişim" izni varsa tüm depolamayı, yoksa yalnızca medya kütüphanesini tarar. */
private fun allFiles(): Boolean = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

class FileSearchTool : Tool() {
    override val name = "file_search"
    override val description = "Dosya bulur/açar/paylaşır/siler. type: any|pdf|image|video|audio|document|download|large. index: önceki listedeki sıra (1'den başlar)"
    override val params = listOf(
        Param("query", ParamType.STRING, "dosya adında geçen kelime"),
        Param("type", ParamType.STRING, "tür", false, listOf("any", "pdf", "image", "video", "audio", "document", "download", "large")),
        Param("action", ParamType.STRING, "işlem", false, listOf("find", "open", "share", "delete")),
        Param("index", ParamType.INT, "önceki sonuç listesindeki sıra"),
    )

    override fun needsConfirmation(args: ToolArgs) = args.str("action") == "delete"
    override fun confirmationPrompt(args: ToolArgs) = "Dosyayı kalıcı olarak sileyim mi?"

    private val docExt = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "odt", "rtf", "csv")
    private val imgExt = setOf("jpg", "jpeg", "png", "webp", "heic", "gif")
    private val vidExt = setOf("mp4", "mkv", "3gp", "webm", "mov")
    private val audExt = setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus", "amr")

    private fun ext(n: String) = n.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun typeOk(type: String, f: FoundFile, downloadsDir: String): Boolean {
        val e = ext(f.name)
        return when (type) {
            "pdf" -> e == "pdf"
            "image" -> e in imgExt
            "video" -> e in vidExt
            "audio" -> e in audExt
            "document" -> e in docExt
            "download" -> f.path?.startsWith(downloadsDir) == true || f.path?.contains("/Download/") == true
            else -> true
        }
    }

    private suspend fun scanAll(root: File, max: Int): List<FoundFile> = withContext(Dispatchers.IO) {
        val out = ArrayList<FoundFile>()
        val start = System.currentTimeMillis()
        root.walkTopDown()
            .onEnter { d -> !d.name.startsWith(".") && d.absolutePath != "${root.absolutePath}/Android" }
            .filter { it.isFile }
            .forEach { f ->
                if (out.size >= max || System.currentTimeMillis() - start > 6000) return@withContext out
                out.add(FoundFile(f.name, f.absolutePath, null, f.length(), f.lastModified(), null))
            }
        out
    }

    private suspend fun scanMediaStore(ctx: ToolContext): List<FoundFile> = withContext(Dispatchers.IO) {
        val out = ArrayList<FoundFile>()
        val uri = MediaStore.Files.getContentUri("external")
        val proj = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.RELATIVE_PATH)
        try {
            ctx.app.contentResolver.query(uri, proj, null, null, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")?.use { c ->
                while (c.moveToNext() && out.size < 5000) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: continue
                    val rel = c.getString(5) ?: ""
                    out.add(FoundFile(name, "/storage/emulated/0/$rel$name", ContentUris.withAppendedId(uri, id), c.getLong(2), c.getLong(3) * 1000, c.getString(4)))
                }
            }
        } catch (_: Exception) { }
        out
    }

    private fun fileUri(ctx: ToolContext, f: FoundFile): Uri? = f.uri ?: f.path?.let {
        try { FileProvider.getUriForFile(ctx.app, ctx.app.packageName + ".files", File(it)) } catch (_: Exception) { null }
    }

    private fun mime(f: FoundFile) = f.mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(f.name)) ?: "*/*"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val action = args.str("action") ?: "find"
        val idx = args.int("index")
        val previous = ctx.c.convo.lastFiles
        if (action != "find" && idx != null && previous.isNotEmpty()) {
            val f = previous.getOrNull(idx - 1) ?: return ToolResult.fail("Listede $idx numaralı dosya yok.")
            return act(ctx, action, f)
        }
        val fullAccess = allFiles()
        val all = if (fullAccess) scanAll(Environment.getExternalStorageDirectory(), 40000) else scanMediaStore(ctx)
        val type = args.str("type") ?: "any"
        val q = args.str("query")?.let { TurkishText.asciiFold(TurkishText.normalize(it)) }
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
        var hits = all.filter { typeOk(type, it, downloads) }
            .filter { q == null || TurkishText.asciiFold(TurkishText.lower(it.name)).contains(q) }
        hits = if (type == "large") hits.sortedByDescending { it.size } else hits.sortedByDescending { it.modified }
        val limitNote = if (!fullAccess) " Not: 'Tüm dosyalara erişim' izni olmadığı için yalnızca medya kütüphanesindeki dosyalara bakabildim." else ""
        if (hits.isEmpty()) return ToolResult.ok("Uygun dosya bulamadım.$limitNote", info = true)
        val top = hits.take(5)
        ctx.c.convo.lastFiles = top
        if (action != "find") return act(ctx, action, top.first())
        val list = top.mapIndexed { i, f -> "${i + 1}: ${f.name} (${humanSize(f.size)})" }.joinToString(". ")
        return ToolResult.ok("${hits.size} dosya buldum. $list. Açmamı istersen numarasını söyle.$limitNote", info = true)
    }

    private fun act(ctx: ToolContext, action: String, f: FoundFile): ToolResult {
        val uri = fileUri(ctx, f) ?: return ToolResult.fail("${f.name} dosyasına erişemiyorum.")
        return when (action) {
            "open" -> {
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val o = ActivityLauncher.launch(ctx.app, i, f.name)
                if (o == ActivityLauncher.Outcome.NOT_FOUND) ToolResult.fail("${f.name} dosyasını açabilecek bir uygulama yok.")
                else ToolResult.ok("${f.name} açılıyor." + ActivityLauncher.suffix(o))
            }
            "share" -> {
                val send = Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val o = ActivityLauncher.launch(ctx.app, Intent.createChooser(send, "Paylaş: ${f.name}"))
                ToolResult.ok("${f.name} için paylaşım ekranını açtım." + ActivityLauncher.suffix(o))
            }
            "delete" -> {
                val file = f.path?.let { File(it) }
                if (file != null && allFiles() && file.exists() && file.delete()) {
                    ctx.c.convo.lastFiles = ctx.c.convo.lastFiles.filter { it.path != f.path }
                    ToolResult.ok("${f.name} silindi.")
                } else ToolResult.fail("${f.name} dosyasını silemedim. Silme için 'Tüm dosyalara erişim' izni gerekiyor ya da dosyayı dosya yöneticisinden silebilirsin.")
            }
            else -> ToolResult.ok(f.name)
        }
    }

    private fun humanSize(b: Long): String = when {
        b >= 1_000_000_000 -> String.format(Locale("tr", "TR"), "%.1f GB", b / 1e9)
        b >= 1_000_000 -> String.format(Locale("tr", "TR"), "%.1f MB", b / 1e6)
        b >= 1000 -> "${b / 1000} KB"
        else -> "$b bayt"
    }
}

package com.rasto.assistant.tools

import android.Manifest
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.rasto.assistant.RastoApp
import com.rasto.assistant.access.MessengerSender
import com.rasto.assistant.access.RastoAccessibilityService
import com.rasto.assistant.camera.CameraBridge
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.text.TurkishText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

/** Galerideki/telefondaki medya: MediaStore üzerinden (hızlı, tüm dosyayı belleğe almaz). */
object MediaLibrary {
    data class Query(val kind: String, val query: String?, val source: String?, val date: String?, val count: Int)

    fun missingPermission(c: Context, kind: String): String? {
        if (Build.VERSION.SDK_INT >= 33) {
            val p = when (kind) {
                "photo", "screenshot" -> Manifest.permission.READ_MEDIA_IMAGES
                "video" -> Manifest.permission.READ_MEDIA_VIDEO
                "music", "audio" -> Manifest.permission.READ_MEDIA_AUDIO
                else -> null
            } ?: return null
            if (c.granted(p)) return null
            // Android 14: yalnızca seçili fotoğraflara izin verildiyse yine de o fotoğraflar okunabilir
            if (Build.VERSION.SDK_INT >= 34 && kind != "music" && kind != "audio" && c.granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")) return null
            return when (kind) { "music", "audio" -> "Müzik ve ses"; "video" -> "Video"; else -> "Fotoğraf" }
        }
        return if (c.granted(Manifest.permission.READ_EXTERNAL_STORAGE)) null else "Depolama"
    }

    private fun dateRange(date: String?): Pair<Long, Long>? {
        val cal = Calendar.getInstance()
        fun startOfDay(offset: Int): Long { val k = Calendar.getInstance(); k.add(Calendar.DAY_OF_YEAR, offset); k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0); return k.timeInMillis / 1000 }
        return when (date) {
            "today" -> startOfDay(0) to Long.MAX_VALUE
            "yesterday" -> startOfDay(-1) to startOfDay(0)
            "this_week" -> { val k = Calendar.getInstance(); k.set(Calendar.DAY_OF_WEEK, k.firstDayOfWeek); startOfDay(0).let { _ -> k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.timeInMillis / 1000 to Long.MAX_VALUE } }
            "last_week" -> startOfDay(-14) to startOfDay(-7).coerceAtLeast(0)
            "this_month" -> { cal.set(Calendar.DAY_OF_MONTH, 1); cal.set(Calendar.HOUR_OF_DAY, 0); cal.timeInMillis / 1000 to Long.MAX_VALUE }
            null -> null
            else -> try {
                val d = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(date)!!.time / 1000
                d to d + 86400
            } catch (_: Exception) { null }
        }
    }

    suspend fun find(c: Context, q: Query): List<FoundFile> = withContext(Dispatchers.IO) {
        val (uri, mimeFilter) = when (q.kind) {
            "photo", "screenshot" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to null
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to null
            "music", "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to null
            "pdf" -> MediaStore.Files.getContentUri("external") to "application/pdf"
            else -> MediaStore.Files.getContentUri("external") to null
        }
        val sel = ArrayList<String>(); val args = ArrayList<String>()
        if (mimeFilter != null) { sel += "${MediaStore.MediaColumns.MIME_TYPE}=?"; args += mimeFilter }
        if (q.kind == "music") sel += "${MediaStore.Audio.Media.IS_MUSIC}!=0"
        if (q.kind == "document") { sel += "(${MediaStore.MediaColumns.MIME_TYPE} LIKE 'application/%' OR ${MediaStore.MediaColumns.MIME_TYPE} LIKE 'text/%')" }
        val src = if (q.kind == "screenshot") "screenshot" else q.source
        when (src) {
            "camera" -> sel += "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'DCIM/%'"
            "screenshot" -> sel += "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%Screenshot%'"
            "whatsapp" -> sel += "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%WhatsApp%'"
            "telegram" -> sel += "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%Telegram%'"
            "download" -> sel += "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'Download%'"
        }
        dateRange(q.date)?.let { (a, b) -> sel += "${MediaStore.MediaColumns.DATE_ADDED}>=? AND ${MediaStore.MediaColumns.DATE_ADDED}<?"; args += a.toString(); args += minOf(b, 99999999999L).toString() }
        val needle = q.query?.let { TurkishText.asciiFold(TurkishText.lower(it)) }?.takeIf { it.isNotBlank() }
        val proj = buildList {
            add(MediaStore.MediaColumns._ID); add(MediaStore.MediaColumns.DISPLAY_NAME); add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_ADDED); add(MediaStore.MediaColumns.MIME_TYPE); add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (q.kind == "music" || q.kind == "audio") { add(MediaStore.Audio.Media.TITLE); add(MediaStore.Audio.Media.ARTIST); add(MediaStore.Audio.Media.ALBUM) }
        }.toTypedArray()
        val out = ArrayList<FoundFile>()
        try {
            c.contentResolver.query(uri, proj, sel.joinToString(" AND ").ifBlank { null }, args.toTypedArray().ifEmpty { null },
                "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { cur ->
                while (cur.moveToNext() && out.size < q.count.coerceIn(1, 50)) {
                    val name = cur.getString(1) ?: continue
                    if (needle != null) {
                        val hay = buildString {
                            append(name)
                            if (proj.size > 6) { append(' ').append(cur.getString(6) ?: ""); append(' ').append(cur.getString(7) ?: ""); append(' ').append(cur.getString(8) ?: "") }
                        }
                        if (!TurkishText.asciiFold(TurkishText.lower(hay)).contains(needle)) continue
                    }
                    val rel = cur.getString(5) ?: ""
                    out.add(FoundFile(name, "/storage/emulated/0/$rel$name", ContentUris.withAppendedId(uri, cur.getLong(0)), cur.getLong(2), cur.getLong(3) * 1000, cur.getString(4)))
                }
            }
        } catch (_: Exception) { }
        out
    }

    fun describe(f: FoundFile): String {
        val d = Date(f.modified)
        val today = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date()) == SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(d)
        val whenStr = if (today) "bugün " + SimpleDateFormat("HH:mm", Locale("tr")).format(d) else SimpleDateFormat("d MMMM HH:mm", Locale("tr")).format(d)
        val mb = if (f.size > 0) " (%.1f MB)".format(Locale("tr"), f.size / 1_048_576.0) else ""
        return "${f.name}, $whenStr$mb"
    }
}

class MediaFindTool : Tool() {
    override val name = "media_find"
    override val description = "Galeri/telefondaki fotoğraf, video, şarkı, ses kaydı, PDF ve belgeleri bulur; gösterir veya bilgisini verir. Sonuç sonraki adımda paylaşılabilir (share_file)."
    override val params = listOf(
        Param("kind", ParamType.STRING, "tür", true, listOf("photo", "screenshot", "video", "music", "audio", "pdf", "document", "any")),
        Param("query", ParamType.STRING, "ad, sanatçı veya albümde geçen kelime"),
        Param("source", ParamType.STRING, "nereden", false, listOf("camera", "screenshot", "whatsapp", "telegram", "download")),
        Param("date", ParamType.STRING, "today|yesterday|this_week|last_week|this_month|YYYY-MM-DD"),
        Param("count", ParamType.INT, "kaç sonuç"),
        Param("action", ParamType.STRING, "işlem", false, listOf("find", "show", "info")),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val kind = args.str("kind") ?: "photo"
        MediaLibrary.missingPermission(ctx.app, kind)?.let {
            return ToolResult.fail("Telefonundaki dosyalara bakabilmem için \"$it\" erişim izni gerekiyor. RASTO → Ayarlar → İzin yönetimi'nden verebilirsin.")
        }
        val q = MediaLibrary.Query(kind, args.str("query"), args.str("source"), args.str("date"), args.int("count") ?: 1)
        var list = MediaLibrary.find(ctx.app, q)
        // PDF/belgeler başka uygulamalara aitse medya kütüphanesinde görünmeyebilir: tüm dosyalar taramasına düş
        if (list.isEmpty() && kind in setOf("pdf", "document", "any")) {
            val r = FileSearchTool().run(ctx, ToolArgs(mapOf("type" to if (kind == "any") "any" else kind, "query" to args.str("query"), "action" to "find")))
            list = ctx.c.convo.lastFiles
            if (list.isEmpty()) return r
        }
        val label = when (kind) { "photo" -> "fotoğraf"; "screenshot" -> "ekran görüntüsü"; "video" -> "video"; "music" -> "şarkı"; "audio" -> "ses dosyası"; "pdf" -> "PDF"; else -> "dosya" }
        if (list.isEmpty()) return ToolResult.fail("Uygun bir $label bulamadım.")
        ctx.c.convo.lastFiles = list
        val first = list.first()
        when (args.str("action")) {
            "show" -> {
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(first.uri, first.mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val o = ActivityLauncher.launch(ctx.app, i, "RASTO: $label")
                return launchedResult(o, if (list.size > 1) "${list.size} $label buldum, en yenisini açıyorum: ${MediaLibrary.describe(first)}." else "Açıyorum: ${MediaLibrary.describe(first)}.")
            }
        }
        val speech = if (list.size == 1) "Buldum: ${MediaLibrary.describe(first)}."
        else "${list.size} $label buldum. İlk üçü: " + list.take(3).joinToString("; ") { it.name } + "."
        return ToolResult.ok(speech, data = list.joinToString("\n") { MediaLibrary.describe(it) }, info = true)
    }
}

/** Dosyayı WhatsApp/Telegram'a (ya da paylaşım ekranına) gönderir; gönderimi mümkün olduğunca doğrular. */
class ShareFileTool : Tool() {
    override val name = "share_file"
    override val description = "Son bulunan/çekilen dosyayı (media_find veya camera sonrası) WhatsApp, Telegram ya da başka uygulamayla bir kişiye gönderir"
    override val params = listOf(
        Param("app", ParamType.STRING, "uygulama", false, listOf("whatsapp", "telegram", "any")),
        Param("contact", ParamType.STRING, "kime"),
        Param("index", ParamType.INT, "son listede kaçıncı dosya (1'den başlar)"),
        Param("caption", ParamType.STRING, "dosyayla birlikte gidecek yazı"),
    )

    private fun file(args: ToolArgs): FoundFile? {
        val list = RastoApp.c.convo.lastFiles
        return list.getOrNull(((args.int("index") ?: 1) - 1).coerceAtLeast(0)) ?: list.firstOrNull()
    }

    override fun needsConfirmation(args: ToolArgs) = args.str("contact") != null && file(args) != null
    override fun confirmationPrompt(args: ToolArgs): String {
        val f = file(args)
        val app = when (args.str("app")) { "telegram" -> "Telegram'dan"; "whatsapp" -> "WhatsApp'tan"; else -> "" }
        return "\"${f?.name ?: "dosya"}\" dosyasını ${args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } } ?: ""} kişisine $app göndereyim mi?".replace("  ", " ")
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val f = file(args) ?: return ToolResult.fail("Hangi dosyayı göndereceğimi bilmiyorum. Önce \"son fotoğrafı bul\" ya da \"son çektiğim videoyu bul\" gibi söyle.")
        val uri = f.uri ?: return ToolResult.fail("Bu dosyayı güvenli şekilde paylaşamıyorum (dosya kütüphanede kayıtlı değil).")
        val mime = f.mime ?: ctx.app.contentResolver.getType(uri) ?: "*/*"
        val app = args.str("app") ?: "any"
        val contact = args.str("contact")
        val base = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(f.name, uri) }
        args.str("caption")?.let { base.putExtra(Intent.EXTRA_TEXT, it) }
        val a11y = RastoAccessibilityService.instance != null

        when (app) {
            "whatsapp" -> {
                val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { InstalledApps.isInstalled(ctx.app, it) }
                    ?: return ToolResult.fail("WhatsApp yüklü görünmüyor.")
                base.setPackage(pkg)
                var who = ""
                if (contact != null) {
                    val (c, err) = resolveContact(ctx, contact, "contact")
                    if (err != null) return err
                    who = c!!.name
                    // WhatsApp'ın desteklediği "jid" ile doğrudan o kişinin gönderim ekranı açılır
                    base.putExtra("jid", Contacts.waNumber(c.number) + "@s.whatsapp.net")
                    ctx.c.convo.lastContact = c.name
                }
                val o = ActivityLauncher.launch(ctx.app, base, "WhatsApp: ${f.name}")
                if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("WhatsApp paylaşım ekranı açılamadı.")
                if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "WhatsApp gönderim ekranını açtım.")
                if (contact == null) return ToolResult.ok("WhatsApp'ta kime göndereceğini seç; dosya hazır.")
                if (!a11y) return ToolResult.ok("$who için WhatsApp gönderim ekranını açtım ama erişilebilirlik izni kapalı olduğu için gönder tuşuna basamadım; gönder tuşuna sen dokun. Gönderim doğrulanmadı.")
                return when (MessengerSender.pressSendMedia(ctx.app, pkg)) {
                    MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim: ${f.name} WhatsApp'tan $who kişisine gitti.")
                    MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli olduğu için gönder tuşuna basamadım. Kilidi açıp gönder tuşuna dokunursan gider. Gönderim doğrulanmadı.")
                    MessengerSender.Result.NOT_VERIFIED -> ToolResult.ok("Gönder tuşuna bastım ama gönderimi doğrulayamadım; WhatsApp'a bir bakar mısın?")
                    else -> ToolResult.ok("WhatsApp gönderim ekranı açıldı ama gönder tuşunu bulamadım; gönder tuşuna sen dokun. Gönderim doğrulanmadı.")
                }
            }
            "telegram" -> {
                val pkg = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus")
                    .firstOrNull { InstalledApps.isInstalled(ctx.app, it) } ?: return ToolResult.fail("Telegram yüklü görünmüyor.")
                base.setPackage(pkg)
                val o = ActivityLauncher.launch(ctx.app, base, "Telegram: ${f.name}")
                if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("Telegram paylaşım ekranı açılamadı.")
                if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "Telegram paylaşım ekranını açtım.")
                if (contact == null) return ToolResult.ok("Telegram'da kime göndereceğini seç; dosya hazır.")
                if (!a11y) return ToolResult.ok("Telegram'da sohbet seçme ekranını açtım ama erişilebilirlik izni kapalı; ${contact.replaceFirstChar { it.uppercase() }} sohbetini sen seç. Gönderim doğrulanmadı.")
                val name = TurkishText.stripName(contact)
                return when (MessengerSender.telegramPickAndSend(ctx.app, pkg, name)) {
                    MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim: ${f.name} Telegram'dan ${name.replaceFirstChar { it.uppercase() }} sohbetine gitti.")
                    MessengerSender.Result.NOT_FOUND -> ToolResult.ok("Telegram'ın sohbet listesinde \"${name.replaceFirstChar { it.uppercase() }}\" adını göremedim; listeden sen seç. Gönderim doğrulanmadı.")
                    MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli; kilidi açıp sohbeti seçersen gider. Gönderim doğrulanmadı.")
                    else -> ToolResult.ok("Sohbeti seçip gönder tuşuna bastım ama gönderimi doğrulayamadım; Telegram'a bir bakar mısın?")
                }
            }
            else -> {
                val chooser = Intent.createChooser(base, "Paylaş: ${f.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val o = ActivityLauncher.launch(ctx.app, chooser, "Paylaş: ${f.name}")
                return launchedResult(o, "Paylaşım ekranını açtım; hangi uygulamayla göndereceğini seç.")
            }
        }
    }
}

/** Kamera: sistem kamerasını açar ya da RASTO'nun kendi kamerasıyla geri sayımlı fotoğraf/video çeker. */
class CameraTool : Tool() {
    override val name = "camera"
    override val description = "Kamerayı açar; geri sayımlı fotoğraf/selfie çeker, video kaydı başlatır/durdurur. Çekilen dosya sonraki adımda paylaşılabilir."
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("open", "photo", "video_start", "video_stop")),
        Param("facing", ParamType.STRING, "kamera", false, listOf("front", "back")),
        Param("delay", ParamType.INT, "kaç saniye sonra"),
        Param("duration", ParamType.INT, "video süresi (saniye)"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val action = args.str("action") ?: "photo"
        val front = args.str("facing") == "front"
        if (action == "video_stop") {
            return if (CameraBridge.stopRecording()) ToolResult.ok("Video kaydını durdurdum, kaydediliyor.")
            else ToolResult.fail("Şu an süren bir video kaydı yok.")
        }
        if (action == "open") {
            val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                if (front) { putExtra("android.intent.extras.CAMERA_FACING", 1); putExtra("android.intent.extras.LENS_FACING_FRONT", 1); putExtra("android.intent.extra.USE_FRONT_CAMERA", true) }
            }
            return launchedResult(ActivityLauncher.launch(ctx.app, i, "Kamera"), if (front) "Ön kamerayı açtım." else "Kamerayı açtım.")
        }
        if (!ctx.app.granted(Manifest.permission.CAMERA)) {
            return ToolResult.fail("Fotoğraf çekebilmem için Kamera izni gerekiyor. RASTO → Ayarlar → İzin yönetimi'nden ver.")
        }
        val delay = (args.int("delay") ?: 0).coerceIn(0, 120)
        val video = action == "video_start"
        val r = CameraBridge.capture(ctx.app, front, delay, video, args.int("duration"))
        return when (r) {
            is CameraBridge.Result.Saved -> {
                ctx.c.convo.lastFiles = listOf(FoundFile(r.name, null, r.uri, 0, System.currentTimeMillis(), r.mime))
                ToolResult.ok(if (video) "Video kaydı başladı." + (args.int("duration")?.let { " $it saniye sonra kendiliğinden duracak." } ?: " Durdurmak için ekrandaki düğmeye bas ya da \"video kaydını durdur\" de.")
                else "Fotoğrafı çektim ve galeriye kaydettim.")
            }
            is CameraBridge.Result.Failed -> ToolResult.fail(if (video) "Video kaydı başlatılamadı: ${r.reason}." else "Fotoğraf çekilemedi: ${r.reason}.")
        }
    }
}

package com.rasto.assistant.tools

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.Net
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.data.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Yüklü uygulamalar (başlatıcıda görünenler). */
object InstalledApps {
    data class App(val label: String, val pkg: String)
    @Volatile private var cache: List<App> = emptyList()
    @Volatile private var cacheTime = 0L

    private val aliases = mapOf(
        "youtube" to "com.google.android.youtube", "yutup" to "com.google.android.youtube",
        "whatsapp" to "com.whatsapp", "vatsap" to "com.whatsapp", "instagram" to "com.instagram.android",
        "telegram" to "org.telegram.messenger", "chrome" to "com.android.chrome", "tarayıcı" to "com.android.chrome",
        "haritalar" to "com.google.android.apps.maps", "harita" to "com.google.android.apps.maps", "google maps" to "com.google.android.apps.maps",
        "spotify" to "com.spotify.music", "gmail" to "com.google.android.gm", "tiktok" to "com.zhiliaoapp.musically",
        "facebook" to "com.facebook.katana", "twitter" to "com.twitter.android", "x" to "com.twitter.android",
        "netflix" to "com.netflix.mediaclient", "play store" to "com.android.vending", "google play" to "com.android.vending",
        "yandex" to "ru.yandex.searchplugin", "vk" to "com.vkontakte.android", "trendyol" to "trendyol.com",
    )

    fun list(context: Context): List<App> {
        val now = System.currentTimeMillis()
        if (cache.isNotEmpty() && now - cacheTime < 120_000) return cache
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            pm.queryIntentActivities(intent, 0).map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }.distinctBy { it.pkg }
        } catch (_: Exception) { emptyList() }
        cache = apps; cacheTime = now
        return apps
    }

    fun find(context: Context, name: String): App? {
        val q = TurkishText.asciiFold(TurkishText.normalize(name)).replace("'", "")
        if (q.isBlank()) return null
        val apps = list(context)
        aliases[TurkishText.normalize(name)]?.let { pkg -> apps.firstOrNull { it.pkg == pkg }?.let { return it } }
        val norm = apps.map { it to TurkishText.asciiFold(TurkishText.normalize(it.label)) }
        norm.firstOrNull { it.second == q }?.let { return it.first }
        norm.firstOrNull { it.second.startsWith(q) && q.length >= 3 }?.let { return it.first }
        norm.firstOrNull { q.length >= 4 && it.second.contains(q) }?.let { return it.first }
        norm.firstOrNull { q.length >= 4 && TurkishText.similarity(it.second, q) >= 0.8 }?.let { return it.first }
        return null
    }

    /**
     * YouTube linklerini açabilen uygulamalar (resmî YouTube, ReVanced, NewPipe, LibreTube…).
     * Tarayıcılar listeden çıkarılır.
     */
    fun youtubeHandlers(context: Context): List<App> {
        val pm = context.packageManager
        fun handlers(url: String) = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(url)), PackageManager.MATCH_ALL)
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
        } catch (_: Exception) { emptyList() }
        val browsers = handlers("https://example.com/sayfa").map { it.pkg }.toSet()
        val yt = (handlers("https://www.youtube.com/watch?v=dQw4w9WgXcQ") + handlers("https://youtu.be/dQw4w9WgXcQ"))
            .filter { it.pkg !in browsers && it.pkg != context.packageName }
            .distinctBy { it.pkg }
        val known = listOf(
            "com.google.android.youtube", "app.revanced.android.youtube", "app.rvx.android.youtube", "com.vanced.android.youtube",
            "org.schabi.newpipe", "com.github.libretube", "free.rm.skytube.oss", "com.kapp.youtube.final", "com.google.android.apps.youtube.music",
        )
        val extra = known.filter { k -> yt.none { it.pkg == k } && isInstalled(context, k) }.map { k ->
            App(try { pm.getApplicationLabel(pm.getApplicationInfo(k, 0)).toString() } catch (_: Exception) { k }, k)
        }
        return (yt + extra).sortedBy { if (it.pkg == "com.google.android.youtube") 1 else 0 }
    }

    fun isInstalled(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }
}

class AppLauncherTool : Tool() {
    override val name = "open_app"
    override val description = "Telefondaki bir uygulamayı adıyla açar"
    override val params = listOf(Param("name", ParamType.STRING, "uygulama adı", true))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val name = args.str("name") ?: return ToolResult.ask("Hangi uygulamayı açayım?", "name", emptyList())
        val candidates = listOf(name) + TurkishText.stemCandidates(name)
        val app = candidates.firstNotNullOfOrNull { InstalledApps.find(ctx.app, it) }
            ?: return ToolResult.fail("\"$name\" adında yüklü bir uygulama bulamadım.")
        val intent = ctx.app.packageManager.getLaunchIntentForPackage(app.pkg)
            ?: return ToolResult.fail("${app.label} başlatılamıyor.")
        val o = ActivityLauncher.launch(ctx.app, intent, "${app.label} açılsın mı?")
        return launchedResult(o, "${app.label} açılıyor.")
    }
}

class YouTubeTool : Tool() {
    override val name = "youtube"
    override val description = "YouTube'da arama yapar veya şarkı/video açar. query boşsa kullanıcının sevdiği müzik türü kullanılır"
    override val params = listOf(
        Param("query", ParamType.STRING, "aranacak şarkı/sanatçı/video"),
        Param("mode", ParamType.STRING, "play=ilk sonucu oynat, search=sonuçları göster", false, listOf("play", "search")),
        Param("random", ParamType.BOOL, "rastgele/herhangi bir şarkı istendiyse true"),
    )

    private val yt = "com.google.android.youtube"

    /** Video bulur: varsa kullanıcının API anahtarı, yoksa anahtarsız YouTube araması. random=true ise ilk 5 sonuçtan rastgele. */
    private suspend fun findVideo(ctx: ToolContext, query: String, random: Boolean): Pair<String, String>? {
        ctx.c.secure.get(SecureStore.YOUTUBE_KEY)?.let { key ->
            try {
                val json = Net.get("https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=5&regionCode=TR&q=${Net.enc(query)}&key=${Net.enc(key)}")
                val items = JSONObject(json).getJSONArray("items")
                if (items.length() > 0) {
                    val item = items.getJSONObject(if (random) (0 until items.length()).random() else 0)
                    val id = item.getJSONObject("id").optString("videoId")
                    if (id.isNotBlank()) return id to android.text.Html.fromHtml(item.getJSONObject("snippet").optString("title", query), 0).toString()
                }
            } catch (_: Exception) { }
        }
        if (!Net.isOnline(ctx.app)) return null
        val list = withContext(Dispatchers.IO) { YouTubeSearch.search(query, 5) }
        if (list.isEmpty()) return null
        val v = if (random) list.random() else list.first()
        return v.id to v.title.ifBlank { query }
    }


    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        var query = args.str("query") ?: ""
        val media = ctx.app.getSharedPreferences("rasto_media", android.content.Context.MODE_PRIVATE)
        if (query == "__last_song__") {
            query = media.getString("last_query", null) ?: return ToolResult.fail("Henüz benimle bir şarkı açmadın, o yüzden son dinlediğin şarkıyı bilmiyorum.")
        }
        query = query.replace(Regex("(?<![\\p{L}])(herhangi|rastgele|rasgele|karışık|güzel|bir)(?![\\p{L}])"), " ").replace(Regex("\\s+"), " ").trim()
        if (query.isBlank() || query in setOf("müzik", "şarkı", "bir şarkı", "music", "şarkısı", "şarkıları")) {
            val pref = ctx.c.db.memory().allOnce().firstOrNull { f ->
                val t = TurkishText.lower(f.text); t.contains("müzik") || t.contains("şarkı") || t.contains("sevdiğim")
            }
            query = pref?.text?.let { TurkishText.lower(it).replace(Regex("(benim|sevdiğim|en çok|müzik türü|türü|dinlediğim|seviyorum|şarkılar|müzik)"), " ").replace(Regex("\\s+"), " ").trim() }
                ?.takeIf { it.isNotBlank() }?.let { "$it müzik" } ?: "popüler türkçe şarkılar"
        }
        ctx.c.convo.lastQuery = query
        val mode = args.str("mode") ?: "play"
        // Kullanıcının seçtiği YouTube uygulaması; yoksa resmî YouTube; o da yoksa bulunan ilk YouTube istemcisi
        val chosen = ctx.c.settings.state.value.youtubePackage.takeIf { it.isNotBlank() && InstalledApps.isInstalled(ctx.app, it) }
        val target: String? = chosen
            ?: yt.takeIf { InstalledApps.isInstalled(ctx.app, it) }
            ?: InstalledApps.youtubeHandlers(ctx.app).firstOrNull()?.pkg
        val installed = target != null
        val appLabel = target?.let { p -> try { ctx.app.packageManager.getApplicationLabel(ctx.app.packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { "YouTube" } } ?: "YouTube"
        if (mode == "play") {
            val found = findVideo(ctx, query, args.bool("random"))
            if (found != null) {
                val (id, title) = found
                media.edit().putString("last_query", query).putString("last_title", title).apply()
                val intent = when {
                    target == yt -> Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")).setPackage(yt)
                    target != null -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")).setPackage(target)
                    else -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))
                }
                // Ekran kapalı/kilitliyse ya da kullanıcı öyle seçtiyse: ROZA'nın kendi çalarında arka planda çal
                val pm = ctx.app.getSystemService(android.os.PowerManager::class.java)
                val km = ctx.app.getSystemService(android.app.KeyguardManager::class.java)
                val screenOff = pm?.isInteractive == false || km?.isKeyguardLocked == true
                val playerMode = ctx.c.settings.state.value.musicPlayer
                if (playerMode == 1 || (playerMode == 0 && screenOff)) {
                    val err = com.rasto.assistant.media.RastoPlayer.play(ctx.app, id, title)
                    if (err == null) return ToolResult.ok("\"${com.rasto.assistant.media.RastoPlayer.nowPlaying}\" arka planda çalıyor.")
                    if (playerMode == 1) return ToolResult.fail("Şarkıyı arka planda çalamadım: $err.")
                }
                var o = ActivityLauncher.launch(ctx.app, intent, "$appLabel: $title")
                if (o == ActivityLauncher.Outcome.NOT_FOUND) {
                    o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")), "YouTube: $title")
                }
                // Uygulama açılamadıysa (arka plan engeli, kilit ekranı) kendi çalarımızla dene
                if (playerMode == 0 && o in setOf(ActivityLauncher.Outcome.BLOCKED, ActivityLauncher.Outcome.NOTIFIED, ActivityLauncher.Outcome.FAILED, ActivityLauncher.Outcome.OPENED_LOCKED)) {
                    val err = com.rasto.assistant.media.RastoPlayer.play(ctx.app, id, title)
                    if (err == null) return ToolResult.ok("$appLabel ekrana gelemedi; \"${com.rasto.assistant.media.RastoPlayer.nowPlaying}\" şarkısını arka planda kendim çalıyorum.")
                }
                if (o == ActivityLauncher.Outcome.OPENED) com.rasto.assistant.media.RastoPlayer.pause()
                return launchedResult(o, "$appLabel ile \"$title\" açılıyor.")
            }
        }
        val resultsUrl = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        val intent = when {
            target == yt -> Intent(Intent.ACTION_SEARCH).setPackage(yt).putExtra(SearchManager.QUERY, query)
            target != null -> Intent(Intent.ACTION_VIEW, resultsUrl).setPackage(target)
            else -> Intent(Intent.ACTION_VIEW, resultsUrl)
        }
        var o = ActivityLauncher.launch(ctx.app, intent, "YouTube: $query")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_VIEW, resultsUrl), "YouTube: $query")
        val note = if (mode == "play") " Videoyu doğrudan bulamadım (${YouTubeSearch.lastError.take(60)}), arama sonuçlarını gösteriyorum." else ""
        val where = if (installed) "$appLabel içinde" else "YouTube uygulaması bulunamadığı için tarayıcıda"
        return launchedResult(o, "$where \"$query\" için sonuçları açtım.$note")
    }
}

class NavigationTool : Tool() {
    override val name = "navigation"
    override val description = "Haritada yer gösterir, yol tarifi başlatır veya yakındaki yerleri arar"
    override val params = listOf(
        Param("destination", ParamType.STRING, "adres/yer", true),
        Param("mode", ParamType.STRING, "navigate|show|nearby", false, listOf("navigate", "show", "nearby")),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val dest = args.str("destination") ?: return ToolResult.ask("Nereye gitmek istiyorsun?", "destination", emptyList())
        val maps = "com.google.android.apps.maps"
        val hasMaps = InstalledApps.isInstalled(ctx.app, maps)
        // "Uygulamalarım"da Google Haritalar dışında bir harita seçildiyse (Yandex, Waze…) adres o uygulamada açılır
        com.rasto.assistant.control.MyApps.get(ctx.c.settings.state.value.defaultApps, com.rasto.assistant.control.MyApps.Category.MAPS)
            ?.takeIf { it != maps && InstalledApps.isInstalled(ctx.app, it) }?.let { p ->
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")).setPackage(p)
                val o = ActivityLauncher.launch(ctx.app, i, "Harita: $dest")
                if (o != ActivityLauncher.Outcome.NOT_FOUND) return launchedResult(o, "$dest seçtiğin harita uygulamasında açıldı.")
            }
        val (intent, text) = when (args.str("mode") ?: "navigate") {
            "nearby" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")) to "Yakındaki $dest yerlerini haritada açtım."
            "show" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")) to "$dest haritada gösteriliyor."
            else -> if (hasMaps) Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(dest)}")).setPackage(maps) to "$dest için yol tarifini başlattım."
            else Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(dest)}")) to "$dest için yol tarifini açtım."
        }
        var o = ActivityLauncher.launch(ctx.app, intent, "Harita: $dest")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) {
            o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(dest)}")))
        }
        return launchedResult(o, text)
    }
}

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
        return ToolResult.ok("${app.label} açılıyor." + ActivityLauncher.suffix(o))
    }
}

class YouTubeTool : Tool() {
    override val name = "youtube"
    override val description = "YouTube'da arama yapar veya şarkı/video açar. query boşsa kullanıcının sevdiği müzik türü kullanılır"
    override val params = listOf(
        Param("query", ParamType.STRING, "aranacak şarkı/sanatçı/video"),
        Param("mode", ParamType.STRING, "play=ilk sonucu oynat, search=sonuçları göster", false, listOf("play", "search")),
    )

    private val yt = "com.google.android.youtube"

    /**
     * İlk uygun videoyu bulur. Anahtar gerekmez: YouTube'un herkese açık arama sayfasından ilk video okunur.
     * Kullanıcı kendi YouTube Data API anahtarını eklediyse önce o kullanılır.
     */
    private suspend fun findFirstVideo(ctx: ToolContext, query: String): Pair<String, String>? {
        ctx.c.secure.get(SecureStore.YOUTUBE_KEY)?.let { key ->
            try {
                val json = Net.get("https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=1&regionCode=TR&q=${Net.enc(query)}&key=${Net.enc(key)}")
                val item = JSONObject(json).getJSONArray("items").optJSONObject(0)
                val id = item?.getJSONObject("id")?.optString("videoId")
                if (!id.isNullOrBlank()) return id to android.text.Html.fromHtml(item.getJSONObject("snippet").optString("title", query), 0).toString()
            } catch (_: Exception) { }
        }
        if (!Net.isOnline(ctx.app)) return null
        return try {
            val html = Net.get(
                "https://www.youtube.com/results?search_query=${Net.enc(query)}&hl=tr&gl=TR",
                mapOf(
                    "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36",
                    "Accept-Language" to "tr-TR,tr;q=0.9",
                    "Cookie" to "CONSENT=YES+1; SOCS=CAI",
                ),
                timeoutMs = 10000,
            )
            parseFirstVideo(html, query)
        } catch (_: Exception) { null }
    }

    private fun parseFirstVideo(html: String, fallbackTitle: String): Pair<String, String>? {
        // Reklamlar "videoRenderer" değil farklı bir yapı kullanır; ilk gerçek videoyu al
        val m = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)
            ?: Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)
            ?: Regex("/watch\\?v=([A-Za-z0-9_-]{11})").find(html)
            ?: return null
        val id = m.groupValues[1]
        val after = html.substring(m.range.last, minOf(html.length, m.range.last + 4000))
        val title = Regex("\"title\":\\{\"runs\":\\[\\{\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(after)?.groupValues?.get(1)
            ?.let { unescape(it) } ?: fallbackTitle
        return id to title
    }

    private fun unescape(s: String): String = try { org.json.JSONObject("{\"t\":\"$s\"}").getString("t") } catch (_: Exception) { s }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        var query = args.str("query") ?: ""
        if (query.isBlank() || query in setOf("müzik", "şarkı", "bir şarkı", "music")) {
            val pref = ctx.c.db.memory().allOnce().firstOrNull { f ->
                val t = TurkishText.lower(f.text); t.contains("müzik") || t.contains("şarkı") || t.contains("sevdiğim")
            }
            query = pref?.text?.let { TurkishText.lower(it).replace(Regex("(benim|sevdiğim|en çok|müzik türü|türü|dinlediğim|seviyorum|şarkılar|müzik)"), " ").replace(Regex("\\s+"), " ").trim() }
                ?.takeIf { it.isNotBlank() }?.let { "$it müzik" } ?: "popüler türkçe şarkılar"
        }
        ctx.c.convo.lastQuery = query
        val mode = args.str("mode") ?: "play"
        val installed = InstalledApps.isInstalled(ctx.app, yt)
        if (mode == "play") {
            val found = findFirstVideo(ctx, query)
            if (found != null) {
                val (id, title) = found
                val intent = if (installed) Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")).setPackage(yt)
                else Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))
                val o = ActivityLauncher.launch(ctx.app, intent, "YouTube: $title")
                return ToolResult.ok("YouTube'da \"$title\" açılıyor." + ActivityLauncher.suffix(o))
            }
        }
        val intent = if (installed) Intent(Intent.ACTION_SEARCH).setPackage(yt).putExtra(SearchManager.QUERY, query)
        else Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}"))
        val o = ActivityLauncher.launch(ctx.app, intent, "YouTube: $query")
        val note = if (mode == "play") " İlk videoyu bulamadığım için arama sonuçlarını gösteriyorum." else ""
        val where = if (installed) "YouTube'da" else "YouTube yüklü olmadığı için tarayıcıda"
        return ToolResult.ok("$where \"$query\" için sonuçları açtım.$note" + ActivityLauncher.suffix(o))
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
        return ToolResult.ok(text + ActivityLauncher.suffix(o))
    }
}

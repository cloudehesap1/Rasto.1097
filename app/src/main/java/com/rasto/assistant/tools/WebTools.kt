package com.rasto.assistant.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.LocationManager
import android.util.Xml
import androidx.core.content.ContextCompat
import com.rasto.assistant.core.Net
import com.rasto.assistant.data.SecureStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SearchHit(val title: String, val snippet: String, val url: String, val source: String, val date: String? = null)

/** Arama sağlayıcısı arayüzü: yenisi eklemek için bu arayüzü uygulamak yeterli. */
interface SearchProvider {
    val id: String
    fun available(ctx: ToolContext): Boolean
    suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit>
}

private fun stripHtml(s: String) = android.text.Html.fromHtml(s, 0).toString().replace(Regex("\\s+"), " ").trim()

class WikipediaProvider : SearchProvider {
    override val id = "Vikipedi"
    override fun available(ctx: ToolContext) = true
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> {
        val lang = ctx.c.settings.state.value.language
        val host = "https://$lang.wikipedia.org"
        val stop = setOf("ne", "nedir", "neler", "kim", "kimdir", "hangi", "hangisi", "hangisidir", "nasıl", "neden", "nerede", "neresi", "neresidir", "kaç", "mi", "mı", "mu", "mü", "bir", "acaba", "bana", "söyle", "anlat", "araştır", "midir", "mıdır")
        val cleaned = com.rasto.assistant.core.text.TurkishText.normalize(query).split(' ').filter { it.isNotBlank() && it !in stop }.joinToString(" ").ifBlank { query }
        val s = JSONObject(Net.get("$host/w/api.php?action=query&list=search&format=json&srlimit=$limit&srsearch=${Net.enc(cleaned)}"))
        val arr = s.getJSONObject("query").getJSONArray("search")
        val out = ArrayList<SearchHit>()
        for (i in 0 until minOf(arr.length(), limit)) {
            val title = arr.getJSONObject(i).getString("title")
            val summary = try {
                JSONObject(Net.get("$host/api/rest_v1/page/summary/${Net.enc(title.replace(' ', '_'))}")).optString("extract")
            } catch (_: Exception) { stripHtml(arr.getJSONObject(i).optString("snippet")) }
            out.add(SearchHit(title, summary, "$host/wiki/${Net.enc(title.replace(' ', '_'))}", id))
        }
        return out
    }
}

class DuckDuckGoProvider : SearchProvider {
    override val id = "DuckDuckGo"
    override fun available(ctx: ToolContext) = true
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> {
        val j = JSONObject(Net.get("https://api.duckduckgo.com/?q=${Net.enc(query)}&format=json&no_html=1&skip_disambig=1&kl=tr-tr"))
        val out = ArrayList<SearchHit>()
        val abs = j.optString("AbstractText")
        if (abs.isNotBlank()) out.add(SearchHit(j.optString("Heading", query), abs, j.optString("AbstractURL"), j.optString("AbstractSource", id)))
        val ans = j.optString("Answer")
        if (ans.isNotBlank()) out.add(SearchHit("Cevap", ans, "https://duckduckgo.com/?q=${Net.enc(query)}", id))
        val rel = j.optJSONArray("RelatedTopics")
        if (rel != null) for (i in 0 until rel.length()) {
            if (out.size >= limit) break
            val o = rel.optJSONObject(i) ?: continue
            val t = o.optString("Text"); val u = o.optString("FirstURL")
            if (t.isNotBlank() && u.isNotBlank()) out.add(SearchHit(t.take(80), t, u, id))
        }
        return out
    }
}

class GoogleNewsProvider : SearchProvider {
    override val id = "Google Haberler"
    override fun available(ctx: ToolContext) = true
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> {
        val url = if (query.isBlank()) "https://news.google.com/rss?hl=tr&gl=TR&ceid=TR:tr"
        else "https://news.google.com/rss/search?q=${Net.enc(query)}&hl=tr&gl=TR&ceid=TR:tr"
        return parseRss(Net.get(url), limit, id)
    }
}

fun parseRss(xml: String, limit: Int, sourceId: String): List<SearchHit> {
    val p = Xml.newPullParser()
    p.setInput(xml.reader())
    val out = ArrayList<SearchHit>()
    var inItem = false
    var title = ""; var link = ""; var date = ""; var src = ""; var tag = ""
    while (p.eventType != XmlPullParser.END_DOCUMENT && out.size < limit) {
        when (p.eventType) {
            XmlPullParser.START_TAG -> { tag = p.name; if (tag == "item") { inItem = true; title = ""; link = ""; date = ""; src = "" } }
            XmlPullParser.TEXT -> if (inItem) when (tag) {
                "title" -> title += p.text; "link" -> link += p.text; "pubDate" -> date += p.text; "source" -> src += p.text
            }
            XmlPullParser.END_TAG -> {
                if (p.name == "item") {
                    inItem = false
                    val clean = title.substringBeforeLast(" - ").trim()
                    out.add(SearchHit(clean, clean, link.trim(), src.ifBlank { title.substringAfterLast(" - ", sourceId) }.trim(), date.trim()))
                }
                tag = ""
            }
        }
        p.next()
    }
    return out
}

class BraveProvider : SearchProvider {
    override val id = "Brave Search"
    override fun available(ctx: ToolContext) = ctx.c.secure.has(SecureStore.BRAVE_KEY)
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> {
        val key = ctx.c.secure.get(SecureStore.BRAVE_KEY) ?: return emptyList()
        val j = JSONObject(Net.get("https://api.search.brave.com/res/v1/web/search?q=${Net.enc(query)}&count=$limit&search_lang=tr", mapOf("X-Subscription-Token" to key, "Accept" to "application/json")))
        val arr = j.optJSONObject("web")?.optJSONArray("results") ?: return emptyList()
        return (0 until minOf(arr.length(), limit)).map { i ->
            val o = arr.getJSONObject(i)
            SearchHit(stripHtml(o.optString("title")), stripHtml(o.optString("description")), o.optString("url"), id, o.optString("age").ifBlank { null })
        }
    }
}

class TavilyProvider : SearchProvider {
    override val id = "Tavily"
    override fun available(ctx: ToolContext) = ctx.c.secure.has(SecureStore.TAVILY_KEY)
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> {
        val key = ctx.c.secure.get(SecureStore.TAVILY_KEY) ?: return emptyList()
        val body = JSONObject().put("api_key", key).put("query", query).put("max_results", limit).put("search_depth", "basic").toString()
        val arr = JSONObject(Net.postJson("https://api.tavily.com/search", body)).optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SearchHit(o.optString("title"), o.optString("content"), o.optString("url"), id, o.optString("published_date").ifBlank { null })
        }
    }
}

class FreeWebProvider : SearchProvider {
    override val id = "Web"
    override fun available(ctx: ToolContext) = true
    override suspend fun search(ctx: ToolContext, query: String, limit: Int): List<SearchHit> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            WebSnippets.search(query, limit + 2).map { SearchHit(it.title, it.snippet, it.url, it.source) }
        }
}

class WebSearchTool : Tool() {
    override val name = "web_search"
    override val description = "İnternette güncel arama/araştırma yapar; birden fazla kaynaktan bilgi toplar ve kaynakları döner"
    override val params = listOf(
        Param("query", ParamType.STRING, "arama sorgusu", true),
        Param("deep", ParamType.BOOL, "detaylı araştırma (daha fazla kaynak)"),
    )

    private val providers = listOf(BraveProvider(), TavilyProvider(), FreeWebProvider(), GoogleNewsProvider(), WikipediaProvider(), DuckDuckGoProvider())

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val q = args.str("query") ?: return ToolResult.ask("Neyi araştırayım?", "query", emptyList())
        if (!Net.isOnline(ctx.app)) {
            return directAnswer(ctx, q, "İnternet yok; kendi bilgime göre: ")
                ?: ToolResult.fail("İnternet bağlantısı yok, şu an araştırma yapamıyorum. İnternetsiz cevap için Ayarlar > Telefondaki yapay zekâ'dan ücretsiz modeli indirebilirsin.")
        }
        val deep = args.bool("deep")
        val limit = if (deep) 5 else 3
        val active = providers.filter { it.available(ctx) }
        val failed = ArrayList<String>()
        val results = coroutineScope {
            active.map { p ->
                async {
                    try { p.search(ctx, q, limit) } catch (e: Exception) { synchronized(failed) { failed.add(p.id) }; emptyList() }
                }
            }.awaitAll()
        }.flatten().filter { it.snippet.isNotBlank() }
        if (results.isEmpty()) {
            directAnswer(ctx, q, "")?.let { return it }
            return ToolResult.fail("\"$q\" için internette sonuç bulamadım" + if (failed.isNotEmpty()) " (${failed.joinToString()} yanıt vermedi)." else ".")
        }
        // Soruyla en çok örtüşen sonuçlar öne
        val ranked = WebSnippets.rank(q, results.distinctBy { it.url }.map { WebSnippets.Hit(it.title, it.snippet, it.url, it.source) })
        val byUrl = results.associateBy { it.url }
        val top = ranked.mapNotNull { byUrl[it.url] }.take(if (deep) 12 else 6).ifEmpty { results.take(6) }
        val data = buildString {
            append("Arama: $q\nTarih: ${SimpleDateFormat("d MMMM yyyy", Locale("tr", "TR")).format(Date())}\n")
            top.forEachIndexed { i, h -> append("[${i + 1}] (${h.source}${h.date?.let { ", $it" } ?: ""}) ${h.title}: ${h.snippet.take(600)}\n") }
        }
        // Yapay zekâ yoksa: soruyla en iyi örtüşen özeti oku
        val best = WebSnippets.answer(q, ranked)
        val src = WebSnippets.answerSource(q, ranked)
        val speech = if (best != null) "$best Kaynak: ${hostOf(src?.url ?: "").removePrefix(", ").ifBlank { src?.source ?: "web" }}."
        else if (isNewsLike(q)) "Bulduğum başlıklar: " + top.take(3).joinToString(". ") { it.title } + "."
        else "Bu soruya güvenilir bir cevap bulamadım. Sohbet ekranındaki kaynaklara bakabilirsin. Daha iyi cevaplar için Ayarlar > Telefondaki yapay zekâ bölümünden ücretsiz modeli indirebilirsin."
        return ToolResult(true, speech, data, top.map { Source(it.title.take(90), it.url) }, informational = true)
    }
}

private fun isNewsLike(q: String) = Regex("(haber|gündem|son dakika|gelişme|bugün|dün|güncel|son durum)").containsMatchIn(q.lowercase())

private fun hostOf(url: String): String = try {
    val h = java.net.URI(url).host?.removePrefix("www.") ?: ""
    if (h.isBlank()) "" else ", $h"
} catch (_: Exception) { "" }

/** Yapay zekâ (bulut ya da telefondaki model) ile doğrudan kısa cevap. */
suspend fun directAnswer(ctx: ToolContext, q: String, prefix: String): ToolResult? {
    val llm = ctx.c.answerLlm() ?: return null
    return try {
        val out = llm.complete(
            "Sen RASTO'sun, Türkçe konuşan yardımcı bir asistansın. Soruya en fazla 3 cümleyle, sade ve doğru cevap ver. Emin değilsen bilmediğini söyle. Markdown kullanma.",
            listOf("user" to q)
        ).trim()
        if (out.isBlank() || (llm.onDevice && !WebSnippets.relevant(q, out))) null else ToolResult(true, prefix + out, out, informational = false)
    } catch (e: Exception) { null }
}

class NewsTool : Tool() {
    override val name = "news"
    override val description = "Güncel haber başlıklarını getirir (Google Haberler RSS), isteğe bağlı konu"
    override val params = listOf(Param("topic", ParamType.STRING, "konu: teknoloji, spor, ekonomi, dünya, bilim…"))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        if (!Net.isOnline(ctx.app)) return ToolResult.fail("İnternet bağlantısı yok, haberleri getiremiyorum.")
        val topic = args.str("topic") ?: ""
        val hits = try { GoogleNewsProvider().search(ctx, if (topic.isBlank()) "" else "$topic haberleri", 6) } catch (e: Exception) {
            return ToolResult.fail("Haber kaynağına ulaşılamadı.")
        }
        if (hits.isEmpty()) return ToolResult.fail("Şu an haber bulunamadı.")
        val speech = (if (topic.isBlank()) "Günün öne çıkan haberleri: " else "$topic haberleri: ") +
            hits.take(5).joinToString(". ") { it.title } + "."
        val data = hits.joinToString("\n") { "- (${it.source}, ${it.date}) ${it.title}" }
        return ToolResult(true, speech, data, hits.map { Source(it.title.take(90), it.url) }, informational = true)
    }
}

class WeatherTool : Tool() {
    override val name = "weather"
    override val description = "Hava durumu (Open-Meteo). city verilmezse konum ya da varsayılan şehir"
    override val params = listOf(
        Param("city", ParamType.STRING, "şehir/ilçe"),
        Param("day", ParamType.STRING, "today|tomorrow|week", false, listOf("today", "tomorrow", "week")),
    )

    private fun code(c: Int) = when (c) {
        0 -> "açık"; 1 -> "çoğunlukla açık"; 2 -> "parçalı bulutlu"; 3 -> "kapalı"
        45, 48 -> "sisli"; 51, 53, 55 -> "çiseleyen yağmurlu"; 56, 57 -> "dondurucu çiseli"
        61 -> "hafif yağmurlu"; 63 -> "yağmurlu"; 65 -> "şiddetli yağmurlu"; 66, 67 -> "dondurucu yağmurlu"
        71 -> "hafif karlı"; 73 -> "karlı"; 75 -> "yoğun karlı"; 77 -> "kar taneli"
        80, 81, 82 -> "sağanak yağışlı"; 85, 86 -> "kar sağanaklı"; 95 -> "gök gürültülü fırtınalı"; 96, 99 -> "dolulu fırtınalı"
        else -> "değişken"
    }

    @SuppressLint("MissingPermission")
    private fun lastLocation(ctx: ToolContext): Pair<Double, Double>? {
        val ok = ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!ok) return null
        val lm = ctx.app.getSystemService(LocationManager::class.java) ?: return null
        val loc = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
            .mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } }
            .maxByOrNull { it.time } ?: return null
        if (System.currentTimeMillis() - loc.time > 6 * 3600_000L) return null
        return loc.latitude to loc.longitude
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        if (!Net.isOnline(ctx.app)) return ToolResult.fail("İnternet olmadığı için hava durumunu alamıyorum.")
        val city = args.str("city")
        val (lat, lon, place) = try {
            val loc = if (city == null) lastLocation(ctx) else null
            if (loc != null) Triple(loc.first, loc.second, "bulunduğun yerde")
            else {
                val name = city ?: ctx.c.settings.state.value.defaultCity
                val g = JSONObject(Net.get("https://geocoding-api.open-meteo.com/v1/search?name=${Net.enc(name)}&count=1&language=tr&format=json"))
                val r = g.optJSONArray("results")?.optJSONObject(0) ?: return ToolResult.fail("\"$name\" konumunu bulamadım.")
                Triple(r.getDouble("latitude"), r.getDouble("longitude"), "${r.optString("name", name)}'da")
            }
        } catch (e: Exception) { return ToolResult.fail("Konum bilgisi alınamadı.") }
        return try {
            val j = JSONObject(Net.get(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=7"
            ))
            val d = j.getJSONObject("daily")
            fun dayText(i: Int, label: String) = "$label ${code(d.getJSONArray("weather_code").getInt(i))}, en yüksek ${Math.round(d.getJSONArray("temperature_2m_max").getDouble(i))}, en düşük ${Math.round(d.getJSONArray("temperature_2m_min").getDouble(i))} derece, yağış ihtimali yüzde ${d.getJSONArray("precipitation_probability_max").optInt(i, 0)}"
            val text = when (args.str("day") ?: "today") {
                "tomorrow" -> "$place yarın ${dayText(1, "hava")}."
                "week" -> "$place önümüzdeki günler: " + (1..4).joinToString("; ") { i -> dayText(i, d.getJSONArray("time").getString(i).substring(5)) } + "."
                else -> {
                    val c = j.getJSONObject("current")
                    "$place şu an hava ${code(c.getInt("weather_code"))}, ${Math.round(c.getDouble("temperature_2m"))} derece, hissedilen ${Math.round(c.getDouble("apparent_temperature"))}. Bugün ${dayText(0, "").trim()}."
                }
            }
            ToolResult(true, text.replace("  ", " "), text, listOf(Source("Open-Meteo", "https://open-meteo.com")), informational = true)
        } catch (e: Exception) {
            ToolResult.fail("Hava durumu servisine ulaşılamadı.")
        }
    }
}

class CurrencyTool : Tool() {
    override val name = "currency"
    override val description = "Güncel döviz kuru çevirisi (ECB/Frankfurter, yedek: open.er-api). from birden çok kod virgülle olabilir"
    override val params = listOf(
        Param("amount", ParamType.NUMBER, "miktar"),
        Param("from", ParamType.STRING, "ISO kod, ör. USD veya USD,EUR", true),
        Param("to", ParamType.STRING, "ISO kod, ör. TRY", true),
    )

    private suspend fun rate(from: String, to: String): Pair<Double, String> {
        return try {
            val j = JSONObject(Net.get("https://api.frankfurter.app/latest?from=$from&to=$to"))
            j.getJSONObject("rates").getDouble(to) to "Avrupa Merkez Bankası (${j.optString("date")})"
        } catch (e: Exception) {
            val j = JSONObject(Net.get("https://open.er-api.com/v6/latest/$from"))
            j.getJSONObject("rates").getDouble(to) to "open.er-api.com"
        }
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        if (!Net.isOnline(ctx.app)) return ToolResult.fail("İnternet olmadığı için güncel kuru alamıyorum.")
        val amount = args.num("amount") ?: 1.0
        val to = (args.str("to") ?: "TRY").uppercase()
        val froms = (args.str("from") ?: "USD").uppercase().split(',').map { it.trim() }.filter { it.length == 3 }
        val tr = Locale("tr", "TR")
        val parts = ArrayList<String>()
        var src = ""
        for (f in froms) {
            try {
                val (r, s) = rate(f, to); src = s
                parts.add(String.format(tr, "%s %s = %,.2f %s", fmtAmt(amount), f, amount * r, to))
            } catch (e: Exception) { parts.add("$f kuru alınamadı") }
        }
        if (parts.all { it.endsWith("alınamadı") }) return ToolResult.fail("Döviz servisine ulaşılamadı.")
        val text = parts.joinToString("; ") + ". Kaynak: $src."
        return ToolResult(true, text.replace("TRY", "lira").replace("USD", "dolar").replace("EUR", "euro").replace("GBP", "sterlin"), text, informational = true)
    }

    private fun fmtAmt(a: Double) = if (a == Math.floor(a)) a.toLong().toString() else a.toString()
}

object Translator {
    /** Metnin yazı sisteminden kaynak dili tahmin eder. */
    fun detect(text: String): String = when {
        text.any { it in '\u0400'..'\u04FF' } -> "ru"
        text.any { it in '\u0600'..'\u06FF' } -> "ar"
        text.any { it in '\u0370'..'\u03FF' } -> "el"
        text.any { it in "çğıöşüÇĞİÖŞÜ" } -> "tr"
        else -> "en"
    }

    fun isForeign(text: String): Boolean = detect(text) != "tr" && text.any { it.isLetter() } &&
        (detect(text) != "en" || Regex("(?i)\\b(the|and|you|are|is|what|how|hello|thanks|please|love|good|morning)\\b").containsMatchIn(text))

    fun langName(code: String) = when (code) {
        "ru" -> "Rusça"; "en" -> "İngilizce"; "ar" -> "Arapça"; "el" -> "Yunanca"; "de" -> "Almanca"; "fr" -> "Fransızca"; "tr" -> "Türkçe"; else -> code
    }

    suspend fun translate(ctx: ToolContext, text: String, target: String, sourceIn: String? = null): String? {
        val source = sourceIn ?: detect(text).let { if (it == target) (if (target == "tr") "en" else "tr") else it }
        ctx.c.answerLlm()?.let { llm ->
            try {
                val out = llm.complete("Sen bir çevirmensin. Yalnızca çeviriyi yaz, açıklama ekleme.", listOf("user" to "Şu metni '$target' diline çevir: $text")).trim().trim('"')
                if (out.isNotBlank()) return out
            } catch (_: Exception) { }
        }
        if (!Net.isOnline(ctx.app)) return null
        return try {
            val j = JSONObject(Net.get("https://api.mymemory.translated.net/get?q=${Net.enc(text.take(480))}&langpair=$source|$target"))
            j.getJSONObject("responseData").optString("translatedText").takeIf { it.isNotBlank() && !it.startsWith("MYMEMORY WARNING") && !it.startsWith("PLEASE SELECT") }
        } catch (_: Exception) { null }
    }
}

class TranslateTool : Tool() {
    override val name = "translate"
    override val description = "Metni hedef dile çevirir (target: en, ru, tr, de…). text='__previous_result__' önceki adımın sonucunu, '__last_data__' son okunan/bulunan bilgiyi çevirir"
    override val params = listOf(
        Param("text", ParamType.STRING, "çevrilecek metin", true),
        Param("target", ParamType.STRING, "hedef dil kodu", true),
        Param("source", ParamType.STRING, "kaynak dil kodu"),
    )
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val text = args.str("text") ?: return ToolResult.ask("Neyi çevireyim?", "text", emptyList())
        val target = args.str("target") ?: "tr"
        val out = Translator.translate(ctx, text, target, args.str("source"))
            ?: return ToolResult.fail(if (!Net.isOnline(ctx.app)) "Çeviri için internet bağlantısı gerekiyor." else "Çeviri servisine ulaşılamadı.")
        val ln = Translator.langName(target)
        val suffix = if (ln.lastOrNull { it in "aeıioöuü" } in listOf('a', 'ı', 'o', 'u')) "sı" else "si"
        return ToolResult.ok("$ln$suffix: $out", data = out, info = true)
    }
}

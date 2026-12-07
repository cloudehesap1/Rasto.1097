package com.rasto.assistant.tools

import com.rasto.assistant.core.text.TurkishText
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Anahtarsız web araması: DuckDuckGo Lite + Bing sonuç sayfalarından başlık/özet çıkarır,
 * soruyla en çok örtüşen özeti cevap olarak seçer. Saf Kotlin (CI'da gerçek ağla test edilir).
 */
object WebSnippets {
    data class Hit(val title: String, val snippet: String, val url: String, val source: String)

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.5")
            val code = c.responseCode
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { c.disconnect() }
    }

    fun clean(html: String): String {
        var t = html.replace(Regex("<[^>]+>"), " ")
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&ensp;", " ").replace("&#183;", "·")
        t = Regex("&#(\\d+);").replace(t) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        t = Regex("&#x([0-9a-fA-F]+);").replace(t) { m -> m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: "" }
        return t.replace(Regex("\\s+"), " ").trim()
    }

    fun duckduckgo(query: String, limit: Int = 6): List<Hit> {
        val url = "https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(query, "UTF-8")}&kl=tr-tr"
        val first = try { parseDdgLite(get(url), limit) } catch (e: Exception) { emptyList() }
        if (first.isNotEmpty()) return first
        Thread.sleep(1200) // DuckDuckGo bazen ilk isteğe 202 döner
        return parseDdgLite(get(url), limit)
    }

    fun parseDdgLite(html: String, limit: Int = 6): List<Hit> {
        val links = Regex("<a[^>]*href=[\"']([^\"']+)[\"'][^>]*class=[\"']result-link[\"'][^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
            .ifEmpty { Regex("<a[^>]*class=[\"']result-link[\"'][^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(html).toList() }
        val snippets = Regex("<td[^>]*class=[\"']result-snippet[\"'][^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL).findAll(html).map { clean(it.groupValues[1]) }.toList()
        val out = ArrayList<Hit>()
        for ((i, m) in links.withIndex()) {
            var url = m.groupValues[1].replace("&amp;", "&")
            Regex("uddg=([^&]+)").find(url)?.let { url = URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (url.startsWith("//")) url = "https:$url"
            if (url.contains("duckduckgo.com/y.js") || url.contains("ad_provider")) continue // reklam
            val sn = snippets.getOrNull(i) ?: ""
            out.add(Hit(clean(m.groupValues[2]), sn, url, "DuckDuckGo"))
            if (out.size >= limit) break
        }
        return out
    }

    fun bing(query: String, limit: Int = 6): List<Hit> = parseBing(get("https://www.bing.com/search?q=${URLEncoder.encode(query, "UTF-8")}&setlang=tr&cc=TR"), limit)

    fun parseBing(html: String, limit: Int = 6): List<Hit> {
        val out = ArrayList<Hit>()
        val blocks = html.split("<li class=\"b_algo\"").drop(1)
        for (b in blocks) {
            val a = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(b) ?: continue
            val p = Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)
                ?: Regex("<div class=\"b_caption\"[^>]*>(.*?)</div>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1) ?: ""
            var link = a.groupValues[1].replace("&amp;", "&")
            Regex("[?&]u=a1([^&]+)").find(link)?.let { m ->
                try {
                    var b64 = m.groupValues[1]
                    while (b64.length % 4 != 0) b64 += "="
                    link = String(java.util.Base64.getUrlDecoder().decode(b64), Charsets.UTF_8)
                } catch (_: Exception) { }
            }
            out.add(Hit(clean(a.groupValues[2]), clean(p).replace(Regex("^\\S+ \\d{1,2} \\S+ \\d{4} · "), "").replace(Regex("^(Web|Ağ)\\s+"), ""), link, "Bing"))
            if (out.size >= limit) break
        }
        return out
    }

    private val stop = setOf(
        "ne", "nedir", "neler", "kim", "kimdir", "hangi", "hangisi", "hangisidir", "nasıl", "neden", "niçin", "nerede", "ne", "zaman",
        "kaç", "mi", "mı", "mu", "mü", "bir", "ve", "ile", "için", "bu", "şu", "o", "de", "da", "en", "dir", "dır", "midir", "mıdır",
        "bana", "söyle", "anlat", "araştır", "acaba", "lütfen"
    )

    fun keywords(q: String): List<String> = TurkishText.normalize(q).split(' ')
        .filter { it.length >= 3 && it !in stop }
        .map { TurkishText.asciiFold(it).take(5) }

    /** Soruyla en çok örtüşen özetleri öne alır. */
    fun rank(query: String, hits: List<Hit>): List<Hit> {
        val kw = keywords(query)
        if (kw.isEmpty()) return hits
        return hits.filter { it.snippet.length >= 25 }.sortedByDescending { h ->
            val t = TurkishText.asciiFold(TurkishText.lower(h.title + " " + h.snippet))
            kw.count { t.contains(it) } * 10 + (if (h.snippet.length in 60..400) 2 else 0)
        }
    }

    /** Bütün anahtarsız kaynaklar; hata verenler atlanır. */
    fun search(query: String, limit: Int = 6): List<Hit> {
        val all = ArrayList<Hit>()
        try { all.addAll(duckduckgo(query, limit)) } catch (_: Exception) { }
        if (all.count { it.snippet.isNotBlank() } < 3) try { all.addAll(bing(query, limit)) } catch (_: Exception) { }
        return all.distinctBy { it.url }
    }

    private val copula = Regex("(dır|dir|dur|dür|tır|tir|tur|tür|dırlar|dirler|dı|di|du|dü|tı|ti|olan|olarak|eder|yapar|bulunur)$")
    private val vague = listOf("liste", "farklı", "pek çok", "özellikle", "merak", "hakkında", "tıklayın", "detaylar", "haberimizde", "yazımızda", "öğrenmek için")

    /** Sesli okumaya uygun kısa cevap: soruyla en çok örtüşen, bilgi içeren cümle. */
    fun answer(query: String, ranked: List<Hit>): String? {
        val kw = keywords(query)
        data class Sent(val text: String, val score: Int, val hit: Int, val idx: Int, val matches: Int)
        // Alakasız sonucu okumamak için: cümle sorunun anahtar kelimelerinin çoğunu içermeli
        val needed = if (kw.size <= 2) kw.size else minOf(4, Math.ceil(kw.size * 0.5).toInt())
        val all = ArrayList<Sent>()
        ranked.take(6).forEachIndexed { hi, h ->
            val parts = h.snippet.replace("…", ".").replace("...", ".").split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.length > 15 }
            parts.forEachIndexed { si, sent ->
                val low = TurkishText.lower(sent)
                val folded = TurkishText.asciiFold(low)
                val m = kw.count { folded.contains(it) }
                var sc = m * 10
                if (low.split(Regex("[^\\p{L}]+")).any { it.length > 3 && copula.containsMatchIn(it) }) sc += 6
                if (Regex("\\d").containsMatchIn(sent)) sc += 2
                if (sent.trimEnd().endsWith("?")) sc -= 25
                sc -= vague.count { low.contains(it) } * 4
                sc -= hi // üst sıradaki kaynağa hafif öncelik
                all.add(Sent(sent, sc, hi, si, m))
            }
        }
        val best = all.filter { it.matches >= needed }.maxByOrNull { it.score } ?: return null
        val next = all.firstOrNull { it.hit == best.hit && it.idx == best.idx + 1 && !it.text.endsWith("?") }
        val text = (best.text + if (next != null && best.text.length < 140) " " + next.text else "").take(320)
        return text.ifBlank { null }
    }

    /** Yapay zekânın cevabı soruyla gerçekten ilgili mi? (küçük modelin saçmalamasını eler) */
    fun relevant(question: String, answer: String): Boolean {
        val a = TurkishText.asciiFold(TurkishText.lower(answer))
        if (a.length < 8) return false
        if (listOf("nasil yardimci", "yardimci olabilirim", "size nasil", "ben bir yapay", "uzgunum", "anlamadim").any { a.contains(it) }) return false
        val kw = keywords(question)
        if (kw.isEmpty()) return true
        return kw.count { a.contains(it.take(4)) } >= 1
    }

    /** answer() cümlesinin geldiği kaynak. */
    fun answerSource(query: String, ranked: List<Hit>): Hit? {
        val a = answer(query, ranked) ?: return null
        return ranked.firstOrNull { h -> h.snippet.contains(a.take(40).trim()) } ?: ranked.firstOrNull()
    }
}

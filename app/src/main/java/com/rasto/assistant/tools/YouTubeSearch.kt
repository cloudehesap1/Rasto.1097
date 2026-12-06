package com.rasto.assistant.tools

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Anahtarsız YouTube arama. Önce YouTube'un web arama servisi (InnerTube), olmazsa masaüstü arama sayfası.
 * Saf Kotlin/Java: Android'e bağımlı değil, birim testinde gerçek ağla denenebilir.
 */
object YouTubeSearch {
    data class Video(val id: String, val title: String)

    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Bloklayan çağrı: IO iş parçacığında çalıştırılmalı. */
    fun search(query: String, limit: Int = 5): List<Video> {
        val errors = ArrayList<String>()
        try {
            val r = parse(innerTube(query), limit)
            if (r.isNotEmpty()) return r
            errors.add("innertube: boş")
        } catch (e: Exception) { errors.add("innertube: ${e.message}") }
        try {
            val r = parse(page(query), limit)
            if (r.isNotEmpty()) return r
            errors.add("sayfa: boş")
        } catch (e: Exception) { errors.add("sayfa: ${e.message}") }
        lastError = errors.joinToString("; ")
        return emptyList()
    }

    @Volatile var lastError: String = ""
        private set

    private fun jsonEscape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")

    private fun innerTube(query: String): String {
        val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20241126.01.00","hl":"tr","gl":"TR"}},"query":"${jsonEscape(query)}","params":"EgIQAQ=="}"""
        return http(
            "https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body,
            mapOf("Content-Type" to "application/json", "X-YouTube-Client-Name" to "1", "X-YouTube-Client-Version" to "2.20241126.01.00", "Origin" to "https://www.youtube.com")
        )
    }

    private fun page(query: String): String =
        http("https://www.youtube.com/results?search_query=${URLEncoder.encode(query, "UTF-8")}&hl=tr&gl=TR&sp=EgIQAQ%253D%253D", null, emptyMap())

    private fun http(url: String, body: String?, headers: Map<String, String>): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", DESKTOP_UA)
            c.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.5")
            c.setRequestProperty("Cookie", "CONSENT=YES+cb; SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return text
        } finally { c.disconnect() }
    }

    /** "videoRenderer" bloklarından video kimliği ve başlığı çıkarır (reklam blokları atlanır). */
    fun parse(raw: String, limit: Int = 5): List<Video> {
        val text = raw.replace("\\x22", "\"").replace("\\x7b", "{").replace("\\x7d", "}")
            .replace("\\x5b", "[").replace("\\x5d", "]").replace("\\x3a", ":").replace("\\x2c", ",")
        val out = ArrayList<Video>()
        val re = Regex("\"videoRenderer\"\\s*:\\s*\\{\\s*\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
        for (m in re.findAll(text)) {
            val id = m.groupValues[1]
            if (out.any { it.id == id }) continue
            val window = text.substring(m.range.last, minOf(text.length, m.range.last + 5000))
            val title = Regex("\"title\"\\s*:\\s*\\{\\s*\"runs\"\\s*:\\s*\\[\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(window)?.groupValues?.get(1)
                ?: Regex("\"title\"\\s*:\\s*\\{[^}]*?\"simpleText\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(window)?.groupValues?.get(1)
                ?: ""
            out.add(Video(id, unescape(title)))
            if (out.size >= limit) break
        }
        return out
    }

    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'u' -> if (i + 5 < s.length) {
                        s.substring(i + 2, i + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        i += 6; continue
                    }
                    'n' -> { sb.append(' '); i += 2; continue }
                    else -> { sb.append(n); i += 2; continue }
                }
            }
            sb.append(ch); i++
        }
        return sb.toString()
    }
}

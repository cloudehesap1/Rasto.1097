package com.rasto.assistant

import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ProbeTest {
    private fun call(url: String, body: String? = null, ct: String = "application/json", ua: String = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36"): String = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 40000
        c.setRequestProperty("User-Agent", ua)
        c.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9")
        if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", ct); c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val t = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        "HTTP $code len=${t.length} :: " + t.take(700).replace("\n", " ")
    } catch (e: Exception) { "EXC ${e.javaClass.simpleName}: ${e.message}" }

    @Test fun probe() {
        val q = "dünyadaki en büyük hayvan hangisidir"
        val enc = URLEncoder.encode(q, "UTF-8")
        println("P1 pollinations openai: " + call("https://text.pollinations.ai/openai", """{"model":"openai","messages":[{"role":"system","content":"Kısa Türkçe cevap ver."},{"role":"user","content":"$q"}]}"""))
        println("P2 pollinations get: " + call("https://text.pollinations.ai/" + URLEncoder.encode("Kısa Türkçe cevap ver: $q", "UTF-8").replace("+", "%20")))
        println("P3 ddg html: " + call("https://html.duckduckgo.com/html/", "q=$enc&kl=tr-tr", "application/x-www-form-urlencoded"))
        println("P4 ddg lite: " + call("https://lite.duckduckgo.com/lite/?q=$enc&kl=tr-tr"))
        println("P5 wiki tr search: " + call("https://tr.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch=" + URLEncoder.encode("en büyük hayvan", "UTF-8")))
        println("P6 bing: " + call("https://www.bing.com/search?q=$enc&setlang=tr", ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36"))
        println("P7 google: " + call("https://www.google.com/search?q=$enc&hl=tr", ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36"))
        println("P8 ddg duckchat status: " + call("https://duckduckgo.com/duckchat/v1/status"))
    }
}

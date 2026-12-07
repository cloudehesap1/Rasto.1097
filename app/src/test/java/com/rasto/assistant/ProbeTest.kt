package com.rasto.assistant

import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ProbeTest {
    @Test fun dump() {
        val q = URLEncoder.encode("dünyadaki en büyük hayvan hangisidir", "UTF-8")
        for ((name, url) in listOf("LITE" to "https://lite.duckduckgo.com/lite/?q=$q&kl=tr-tr", "WIKI" to "https://tr.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch=" + URLEncoder.encode("en büyük hayvan", "UTF-8"))) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", if (name == "WIKI") "RASTO-Android-Assistant/1.0 (https://github.com/cloudehesap1/Rasto.1097)" else "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131 Safari/537.36")
            val code = c.responseCode
            val t = (if (code in 200..299) c.inputStream else c.errorStream).bufferedReader().readText()
            val i = maxOf(0, t.indexOf("result"))
            println("$name HTTP $code :: " + t.substring(i, minOf(t.length, i + 3500)).replace("\n", "⏎"))
        }
    }
}

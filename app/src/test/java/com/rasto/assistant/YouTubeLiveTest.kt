package com.rasto.assistant

import com.rasto.assistant.tools.YouTubeSearch
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gerçek ağ ile YouTube araması (CI sunucusunda çalışır). */
class YouTubeLiveTest {
    @Test fun liveSearch() {
        for (q in listOf("tarkan şımarık", "kallavi", "tarkan")) {
            val r = YouTubeSearch.search(q, 5)
            println("SORGU '$q' -> ${r.size} sonuç: ${r.joinToString { it.id + " | " + it.title }} HATA=${YouTubeSearch.lastError}")
            assertTrue("'$q' için sonuç yok: ${YouTubeSearch.lastError}", r.isNotEmpty())
        }
    }

    /** Arka plan çalar: ses akışı çözülüyor ve indirilebiliyor mu? (CI IP'si engellenebilir: sonucu yazdırır, derlemeyi durdurmaz) */
    @Test fun liveAudioStream() {
        val id = YouTubeSearch.search("tarkan şımarık", 3).firstOrNull()?.id ?: run { println("AUDIO: arama sonucu yok"); return }
        try {
            val t = com.rasto.assistant.media.YouTubeAudio.resolve(id)
            val c = java.net.URL(t.url).openConnection() as java.net.HttpURLConnection
            c.setRequestProperty("User-Agent", t.userAgent)
            c.setRequestProperty("Range", "bytes=0-65535")
            val code = c.responseCode
            val n = try { c.inputStream.use { it.readBytes().size } } catch (e: Exception) { -1 }
            println("AUDIO OK: '${t.title}' ua=${t.userAgent.take(40)} http=$code bytes=$n url=${t.url.take(80)}")
        } catch (e: Throwable) {
            println("AUDIO HATA: ${e.javaClass.name}: ${e.message?.take(300)}")
        }
    }

    /** Gemma 4 modeli girişsiz indirilebiliyor mu? (yalnızca bilgi amaçlı yazdırır) */
    @Test fun gemmaDownloadable() {
        try {
            val c = java.net.URL("https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm?download=true").openConnection() as java.net.HttpURLConnection
            c.requestMethod = "HEAD"; c.instanceFollowRedirects = false
            println("GEMMA HEAD http=${c.responseCode} len=${c.getHeaderField("x-linked-size") ?: c.contentLengthLong} loc=${c.getHeaderField("Location")?.take(60)}")
        } catch (e: Throwable) { println("GEMMA HATA: ${e.message}") }
    }

    @Test fun parseEscaped() {
        val html = """x = '{\x22videoRenderer\x22:{\x22videoId\x22:\x22AbC_12-xyZ9\x22,\x22title\x22:{\x22runs\x22:[{\x22text\x22:\x22Tarkan - Şımarık\x22}]}}}'"""
        val r = YouTubeSearch.parse(html)
        assertTrue(r.isNotEmpty() && r[0].id == "AbC_12-xyZ9")
        println("PARSE -> ${r[0].title}")
    }
}

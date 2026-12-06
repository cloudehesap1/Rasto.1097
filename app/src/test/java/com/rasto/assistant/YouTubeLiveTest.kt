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

    @Test fun parseEscaped() {
        val html = """x = '{\x22videoRenderer\x22:{\x22videoId\x22:\x22AbC_12-xyZ9\x22,\x22title\x22:{\x22runs\x22:[{\x22text\x22:\x22Tarkan - Şımarık\x22}]}}}'"""
        val r = YouTubeSearch.parse(html)
        assertTrue(r.isNotEmpty() && r[0].id == "AbC_12-xyZ9")
        println("PARSE -> ${r[0].title}")
    }
}

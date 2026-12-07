package com.rasto.assistant

import com.rasto.assistant.tools.WebSnippets
import org.junit.Test

/** Gerçek ağ ile anahtarsız arama (CI sunucusunda). */
class WebLiveTest {
    @Test fun liveAnswers() {
        for (q in listOf("dünyadaki en büyük hayvan hangisidir", "Türkiye'nin başkenti neresidir", "Einstein kimdir", "suyun kaynama noktası kaç derece")) {
            val hits = WebSnippets.search(q)
            val ranked = WebSnippets.rank(q, hits)
            Thread.sleep(1500)
            println("SORU '$q' -> ${hits.size} sonuç (${hits.groupBy { it.source }.mapValues { it.value.size }}) CEVAP: ${WebSnippets.answer(q, ranked)} | KAYNAK: ${WebSnippets.answerSource(q, ranked)?.url}")
        }
    }
}

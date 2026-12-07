package com.rasto.assistant

import com.rasto.assistant.wake.WakeMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "ROZA" uyandırma kararının ölçülmüş verilerle testi.
 * Veri: tools/wake-eval — telefondaki Vosk Türkçe modeli (vosk-model-small-tr-0.3), Microsoft neural Türkçe sesler
 * (Emel, Ahmet; normal / hızlı / yavaş, kısık ve gürültülü), pozitif "Roza …" komutları ve negatif gündelik cümleler.
 * Her satır: kimlik, serbest tanıyıcının metni, anahtar kelime tanıyıcısının metni, güven puanları.
 * Karar uygulamadakiyle aynı kod: WakeMatcher.find + WakeMatcher.grammarWake.
 */
class WakeEvalTest {
    private data class Row(val id: String, val free: String, val gram: String, val confs: List<Double>)

    private fun rows(): List<Row> {
        val text = javaClass.classLoader!!.getResource("wake_eval_vosk.tsv")!!.readText()
        return text.lines().filter { it.isNotBlank() }.map { l ->
            val p = l.split('\t')
            Row(p[0], p.getOrElse(1) { "" }, p.getOrElse(2) { "" },
                p.getOrElse(3) { "" }.split(',').mapNotNull { it.trim().toDoubleOrNull() })
        }
    }

    private fun wakes(r: Row, sensitivity: Int): Boolean {
        val minConf = when (sensitivity) { 0 -> 0.92; 2 -> 0.7; 3 -> 0.62; else -> 0.8 }
        return WakeMatcher(sensitivity = sensitivity).find(r.free) != null ||
            WakeMatcher.grammarWake(r.gram, r.confs, minConf, r.free)
    }

    /** "Roza"ya ses olarak çok yakın zor negatifler (Rosa Parks, Rosa'yı aradım, Rozalin geldi mi, roze şarap) */
    private val nameLike = setOf("neg_19_", "neg_40_", "neg_45_", "neg_28_")

    @Test fun olculenBasari() {
        val all = rows()
        assertTrue("ölçüm verisi eksik", all.size > 300)
        for (sens in listOf(1, 2)) {
            val pos = all.filter { it.id.startsWith("pos") }
            val neg = all.filter { it.id.startsWith("neg") }
            val hit = pos.count { wakes(it, sens) }
            val everyday = neg.filter { n -> nameLike.none { n.id.startsWith(it) } }
            val falseEveryday = everyday.filter { wakes(it, sens) }
            val falseAll = neg.count { wakes(it, sens) }
            println("ROZA hassasiyet $sens: algılama $hit/${pos.size}, gündelik cümlede yanlış tetikleme ${falseEveryday.size}/${everyday.size}, ses benzeri dahil $falseAll/${neg.size}")
            assertTrue("algılama oranı düştü: $hit/${pos.size}", hit >= pos.size * 0.9)
            assertEquals("gündelik cümleler uyandırmamalı: ${falseEveryday.map { it.free }}", 0, falseEveryday.size)
            assertTrue("yanlış tetikleme arttı: $falseAll", falseAll <= neg.size * 0.07)
        }
    }
}

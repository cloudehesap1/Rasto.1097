package com.rasto.assistant

import com.rasto.assistant.wake.WakeEnroll
import com.rasto.assistant.wake.WakeEnroll.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeEnrollTest {
    @Test
    fun rozaBenzerleriKabul() {
        for (t in listOf("roza", "Rosa", "rozet", "koza", "poza", "hosa", "rıza", "ro za"))
            assertTrue(t, WakeEnroll.classify(t) is Verdict.Ok)
    }

    @Test
    fun baskaSozlerReddedilir() {
        for (t in listOf("merhaba", "roza feneri aç", "hava nasıl", "bugün", "ne"))
            assertTrue(t, WakeEnroll.classify(t) is Verdict.Other)
        assertEquals(Verdict.Empty, WakeEnroll.classify("  "))
    }

    @Test
    fun ogrenilecekBicimler() {
        // bilinen (rosa, rozet), zayıf (rıza) ve gerçek kelime olduğu için yasaklı (koza, poza) biçimler eklenmez
        assertEquals(emptyList<String>(), WakeEnroll.learnable(listOf("rosa", "rozet", "rıza", "koza", "koza", "poza")))
        // r/l/h ile başlayan yeni biçim tek seferde, diğerleri en az 2 kez duyulursa
        assertEquals(listOf("hoza"), WakeEnroll.learnable(listOf("hoza", "rosa", "oza")))
        assertEquals(listOf("oza"), WakeEnroll.learnable(listOf("oza", "oza", "rosa")))
        assertEquals(emptyList<String>(), WakeEnroll.learnable(listOf("ro za"))) // "ro"+"za" zaten birleştirilip tanınır
    }
}

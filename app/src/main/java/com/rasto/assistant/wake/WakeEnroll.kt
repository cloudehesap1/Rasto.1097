package com.rasto.assistant.wake

import com.rasto.assistant.core.text.TurkishText

/**
 * İlk açılıştaki ses tanıtma adımı: kullanıcı 5 kez "Roza" der.
 *
 * Telefondaki çevrimdışı tanıyıcının sözlüğünde "roza" yoktur; söyleyişe göre "rosa", "rozet", "koza", "poza",
 * "hosa" gibi duyar. Bunlar kabul edilir. Başka bir şey söylendiyse ("merhaba", "roza feneri aç") deneme sayılmaz,
 * kullanıcıdan yalnızca "Roza" demesi istenir.
 *
 * Not: Bu bir ses imzası (kişiyi sesinden tanıma) değildir. Kullanıcının söyleyişinde kelimenin nasıl duyulduğu
 * öğrenilir ve uyandırma kelimesinin biçimlerine eklenir.
 */
object WakeEnroll {
    sealed class Verdict {
        /** form: tanıyıcının duyduğu biçim (ör. "rosa", "ro za") */
        data class Ok(val form: String) : Verdict()
        data object Empty : Verdict()
        data class Other(val heard: String) : Verdict()
    }

    private const val TARGET = "roza"

    fun classify(text: String): Verdict {
        val words = TurkishText.normalize(text).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return Verdict.Empty
        val form = when {
            words.size == 1 -> words[0]
            // "ro za" gibi hecelere bölünmüş duyuş
            words.size == 2 && words.all { it.length <= 3 } -> words.joinToString(" ")
            else -> return Verdict.Other(text.trim())
        }
        val j = TurkishText.asciiFold(form.replace(" ", "").replace("'", ""))
        val ok = j in WakeMatcher.STRONG.map { TurkishText.asciiFold(it) } ||
            j in WakeMatcher.WEAK.map { TurkishText.asciiFold(it) } ||
            (j.length in 3..6 && TurkishText.levenshtein(j, TARGET) <= 2)
        return if (ok) Verdict.Ok(form) else Verdict.Other(text.trim())
    }

    /**
     * Kabul edilen duyuşlardan uyandırma kelimesine eklenecek biçimler.
     * Yanlış tetiklemeyi azaltmak için: "r/l/h" ile başlayan biçimler tek seferde, diğerleri ("koza", "poza")
     * en az 2 kez duyulduysa öğrenilir. Zaten tanınan, yasaklı ve zayıf ("rıza", "razı") kelimeler eklenmez.
     */
    fun learnable(accepted: List<String>): List<String> {
        val strong = WakeMatcher.STRONG.map { TurkishText.asciiFold(it) }.toSet()
        val weak = WakeMatcher.WEAK.map { TurkishText.asciiFold(it) }.toSet()
        val block = WakeMatcher.BLOCKLIST.map { TurkishText.asciiFold(it) }.toSet()
        val counts = accepted.groupingBy { it }.eachCount()
        return counts.entries.sortedByDescending { it.value }.filter { (f, n) ->
            val j = TurkishText.asciiFold(f.replace(" ", ""))
            j !in strong && j !in weak && j !in block && (j.first() in "rlh" || n >= 2)
        }.map { it.key }.take(4)
    }
}

package com.rasto.assistant.wake

import com.rasto.assistant.core.text.TurkishText

/**
 * Cihaz üzerindeki tanıyıcının çıkardığı metinde "RASTO" uyandırma kelimesini arar.
 * Türkçe model "rasto" kelimesini bazen "rasta", "ras to", "rast o" gibi yazar; bu sınıf
 * bu varyasyonları tolere eder ama "rastladım" gibi gerçek kelimeleri uyandırma saymaz.
 *
 * sensitivity: 0 = sıkı (yalnızca liste), 1 = normal, 2 = hassas
 */
class WakeMatcher(
    extraVariants: Collection<String> = emptyList(),
    private val sensitivity: Int = 1,
) {
    data class Match(val wordIndex: Int, val wordsUsed: Int, val trailing: String)

    private val target = "rasto"
    private val variants: Set<String> = (DEFAULT_VARIANTS + extraVariants.map { norm(it) })
        .filter { it.isNotBlank() }.toSet()

    private fun norm(s: String) = TurkishText.normalize(s).replace(" ", "")

    private fun tokenMatches(token: String): Boolean {
        if (token.isEmpty()) return false
        if (token in variants) return true
        if (token in BLOCKLIST) return false
        val folded = TurkishText.asciiFold(token)
        if (folded in variants) return true
        return when (sensitivity) {
            0 -> false
            1 -> folded.length in 4..6 && folded.startsWith("ra") && TurkishText.levenshtein(folded, target) <= 1
            else -> folded.length in 4..6 && folded.startsWith("ra") &&
                TurkishText.levenshtein(folded, target) <= if (folded.length == 5) 2 else 1
        }
    }

    /** Metinde uyandırma kelimesi varsa konumunu ve ardından gelen komut metnini döner. */
    fun find(text: String): Match? {
        val words = TurkishText.normalize(text).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        for (i in words.indices) {
            // iki kelimelik birleşim: "ras to" -> "rasto"
            if (i + 1 < words.size) {
                val joined = words[i] + words[i + 1]
                if (joined.length <= 7 && tokenMatches(joined) && !tokenMatches(words[i])) {
                    return Match(i, 2, words.drop(i + 2).joinToString(" "))
                }
            }
            if (tokenMatches(TurkishText.stripApostrophe(words[i]))) {
                return Match(i, 1, words.drop(i + 1).joinToString(" "))
            }
        }
        return null
    }

    companion object {
        val DEFAULT_VARIANTS = setOf(
            "rasto", "rastoo", "rastu", "rastö", "rasta", "raston", "rastom", "rasdo", "rastoya", "rastoyu"
        )
        /** Gerçek Türkçe kelimeler: bunlar asla uyandırmaz. */
        @JvmField val BLOCKLIST = setOf(
            "rast", "rastı", "rasti", "rastla", "rasat", "basta", "pasta", "resto", "rota", "rasim", "rasa", "raks", "rahat",
            "radyo", "rakı", "raki", "razı", "razi", "rapor", "resmi", "rosa", "rakam", "ranza", "rampa", "rasyo", "rastgele", "rasgele",
        )
    }
}

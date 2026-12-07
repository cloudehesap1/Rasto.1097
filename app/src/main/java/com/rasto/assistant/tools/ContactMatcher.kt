package com.rasto.assistant.tools

import com.rasto.assistant.core.text.TurkishText

/** Rehber eşleştirme (saf Kotlin, test edilebilir). "annemi", "Ahmet'in", "ayşeyi" gibi ekli isimleri çözer. */
object ContactMatcher {
    data class Candidate(val id: String, val name: String, val number: String, val starred: Boolean = false, val timesContacted: Int = 0)
    data class Scored(val c: Candidate, val score: Int)

    private val relations = mapOf(
        "anne" to listOf("anne", "annem", "anneciğim", "annecim", "mom", "mama", "ana", "anam", "mother", "мама"),
        "baba" to listOf("baba", "babam", "babacığım", "dad", "papa", "father", "папа"),
        "kardeş" to listOf("kardeş", "kardeşim", "abi", "abim", "abla", "ablam"),
        "eş" to listOf("eşim", "karım", "kocam", "hayatım", "aşkım", "sevgilim"),
        "dede" to listOf("dede", "dedem"), "nine" to listOf("nine", "ninem", "babaanne", "anneanne", "babaannem", "anneannem"),
        "teyze" to listOf("teyze", "teyzem"), "hala" to listOf("hala", "halam"), "dayı" to listOf("dayı", "dayım"), "amca" to listOf("amca", "amcam"),
    )

    private fun norm(s: String) = TurkishText.asciiFold(TurkishText.normalize(TurkishText.transliterate(s)))

    /** Kaba ses benzerliği anahtarı: c/k/q, g/j, w/v, ph/f, th/t, çift harfler, y/i */
    private fun phon(s: String): String = s.replace("ph", "f").replace("th", "t").replace("sh", "s").replace("ch", "c")
        .replace('q', 'k').replace('w', 'v').replace('x', 'k').replace('c', 'k').replace('g', 'j').replace('y', 'i')
        .replace(Regex("(.)\\1"), "$1")

    fun queryForms(query: String): List<String> {
        val q = TurkishText.normalize(query).trim()
        val words = q.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val lastForms = TurkishText.stemCandidates(words.last())
        val head = words.dropLast(1).joinToString(" ")
        return lastForms.map { (if (head.isEmpty()) it else "$head $it").replace("'", "").trim() }.distinct()
    }

    fun score(query: String, list: List<Candidate>, aliases: Map<String, String> = emptyMap()): List<Scored> {
        val forms = queryForms(query)
        if (forms.isEmpty()) return emptyList()
        // Kullanıcının hafızaya kaydettiği takma adlar: "annem" -> "Fatma Yılmaz"
        val aliasTarget = forms.firstNotNullOfOrNull { f -> aliases[norm(f)] }?.let { norm(it) }
        val relationWords = forms.flatMap { f -> relations.values.firstOrNull { norm(f) in it.map(::norm) } ?: emptyList() }.map(::norm)
        val out = ArrayList<Scored>()
        for (c in list) {
            val n = norm(c.name)
            val tokens = n.split(' ')
            var best = 0
            if (aliasTarget != null && n == aliasTarget) best = 120
            for (f in forms.map(::norm)) {
                val s = when {
                    n == f -> 100
                    tokens.firstOrNull() == f -> 85
                    tokens.contains(f) -> 80
                    f.length >= 3 && n.startsWith(f) -> 70
                    f.length >= 4 && n.contains(f) -> 60
                    f.length >= 4 && tokens.any { TurkishText.levenshtein(it, f) <= 1 } -> 55
                    // Farklı alfabe/yazım: "Anjelika" ↔ "Анжелика"/"Angelica", "Dimitri" ↔ "Дмитрий"
                    f.length >= 5 && tokens.any { phon(it) == phon(f) || (f.length >= 6 && TurkishText.levenshtein(phon(it), phon(f)) <= 1) } -> 52
                    else -> 0
                }
                if (s > best) best = s
            }
            if (best < 85 && relationWords.isNotEmpty() && tokens.any { it in relationWords }) best = maxOf(best, 85)
            if (best > 0) out.add(Scored(c, best + (if (c.starred) 3 else 0) + minOf(c.timesContacted, 5)))
        }
        return out.sortedByDescending { it.score }
    }

    /** Tek net eşleşme varsa onu, birden fazla eşit güçte farklı kişi varsa liste döner. */
    fun resolve(query: String, list: List<Candidate>, aliases: Map<String, String> = emptyMap()): Pair<Candidate?, List<Candidate>> {
        val scored = score(query, list, aliases)
        if (scored.isEmpty()) return null to emptyList()
        val top = scored.first().score
        val near = scored.filter { it.score >= top - 6 }.map { it.c }.distinctBy { norm(it.name) }
        return if (near.size == 1) near.first() to near else null to near.take(4)
    }
}

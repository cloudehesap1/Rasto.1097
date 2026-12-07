package com.rasto.assistant.core.text

import java.util.Locale

/** Türkçe metin yardımcıları. Android bağımlılığı yoktur, birim testlerinde doğrudan çalışır. */
object TurkishText {
    val TR: Locale = Locale("tr", "TR")

    fun lower(s: String): String = s.lowercase(TR)

    /** Küçük harfe çevirir, tırnakları birleştirir, noktalama işaretlerini atar. */
    fun normalize(s: String): String {
        val l = lower(s)
            .replace('’', '\'').replace('‘', '\'').replace('`', '\'').replace('´', '\'')
        val sb = StringBuilder(l.length)
        for (c in l) {
            when {
                c.isLetterOrDigit() -> sb.append(c)
                c == '\'' || c == '%' || c == ':' || c == '.' || c == ',' || c == '+' || c == '-' || c == '*' || c == '/' -> sb.append(c)
                else -> sb.append(' ')
            }
        }
        // Cümle sonu noktalarını ve virgülleri temizle (sayı içindeki 3,5 / 08.30 korunur)
        val out = sb.toString()
            .replace(Regex("(?<!\\d)[.,](?!\\d)"), " ")
            .replace(Regex("(?<=\\d)[.,](?!\\d)"), " ")
        return out.replace(Regex("\\s+"), " ").trim()
    }

    /** Kiril harflerini Türkçe okunuşa çevirir: "Анжелика" → "anjelika", "Дмитрий" → "dmitriy" */
    private val CYR = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "j", 'з' to "z", 'и' to "i",
        'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
        'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ç", 'ш' to "ş", 'щ' to "şç", 'ъ' to "", 'ы' to "ı", 'ь' to "",
        'э' to "e", 'ю' to "yu", 'я' to "ya", 'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g",
    )

    fun transliterate(s: String): String {
        if (s.none { it in '\u0400'..'\u04FF' }) return s
        val sb = StringBuilder(s.length + 4)
        for (ch in s) {
            val low = ch.lowercaseChar()
            val t = CYR[low]
            if (t == null) sb.append(ch) else sb.append(if (ch.isUpperCase() && t.isNotEmpty()) t.replaceFirstChar { it.uppercase(TR) } else t)
        }
        return sb.toString()
    }

    fun asciiFold(input: String): String {
        val s = transliterate(input)
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when (c) {
                    'ç' -> 'c'; 'ğ' -> 'g'; 'ı' -> 'i'; 'ö' -> 'o'; 'ş' -> 's'; 'ü' -> 'u'
                    'â' -> 'a'; 'î' -> 'i'; 'û' -> 'u'
                    'Ç' -> 'C'; 'Ğ' -> 'G'; 'İ' -> 'I'; 'Ö' -> 'O'; 'Ş' -> 'S'; 'Ü' -> 'U'
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    fun similarity(a: String, b: String): Double {
        val m = maxOf(a.length, b.length)
        if (m == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / m
    }

    /** "ahmet'in" -> "ahmet" */
    fun stripApostrophe(word: String): String {
        val i = word.indexOf('\'')
        return if (i > 0) word.substring(0, i) else word
    }

    private val caseSuffixes = listOf(
        "ların", "lerin", "ları", "leri", "lara", "lere", "lardan", "lerden",
        "nın", "nin", "nun", "nün", "dan", "den", "tan", "ten", "yla", "yle",
        "yı", "yi", "yu", "yü", "ya", "ye", "ın", "in", "un", "ün", "da", "de", "ta", "te",
        "la", "le", "ı", "i", "u", "ü", "a", "e"
    )

    /**
     * Ek almış bir isim için olası kökler: "annemi" -> [annemi, annem, anne], "ayşe'yi" -> [ayşe].
     * Sıra: en spesifikten en genele.
     */
    fun stemCandidates(word: String): List<String> {
        val w = lower(word).trim()
        if (w.contains('\'')) return listOf(stripApostrophe(w))
        val out = LinkedHashSet<String>()
        out.add(w)
        for (s in caseSuffixes) {
            if (w.length - s.length >= 3 && w.endsWith(s)) {
                val stem = w.dropLast(s.length)
                out.add(stem)
                // iyelik: annem -> anne, babam -> baba, kardeşim -> kardeş
                if (stem.endsWith("m") && stem.length >= 4) out.add(stem.dropLast(1))
                if (stem.endsWith("im") || stem.endsWith("ım") || stem.endsWith("um") || stem.endsWith("üm")) {
                    if (stem.length >= 5) out.add(stem.dropLast(2))
                }
            }
        }
        if (w.endsWith("m") && w.length >= 4) out.add(w.dropLast(1))
        return out.toList()
    }

    /** Bir ismin sonundaki hal eklerini (yönelme, belirtme vb.) atar; kesme işareti varsa ondan keser. */
    fun stripName(phrase: String): String {
        val words = phrase.trim().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return phrase.trim()
        val last = words.last()
        val fixed = if (last.contains('\'')) stripApostrophe(last) else last
        return (words.dropLast(1) + fixed).joinToString(" ")
    }

    private val yes = listOf(
        "evet", "evt", "tamam", "olur", "gönder", "onayla", "onaylıyorum", "aynen", "doğru", "yap",
        "kesinlikle", "hıhı", "he", "tabii", "tabi", "elbette", "ara", "sil", "devam", "sıradaki", "sonraki", "devam et", "ok", "okey", "yes", "да"
    )
    private val no = listOf(
        "hayır", "hayir", "iptal", "vazgeç", "vazgec", "gönderme", "yapma", "istemiyorum", "dur", "boşver",
        "bosver", "yok", "olmaz", "arama", "silme", "no", "нет"
    )

    /** true = evet, false = hayır, null = belirsiz */
    fun yesNo(text: String): Boolean? {
        val t = normalize(text)
        val words = t.split(' ')
        val hasNo = words.any { it in no } || t.contains("vazgeç") || t.contains("iptal")
        val hasYes = words.any { it in yes }
        return when {
            hasNo -> false
            hasYes -> true
            else -> null
        }
    }
}

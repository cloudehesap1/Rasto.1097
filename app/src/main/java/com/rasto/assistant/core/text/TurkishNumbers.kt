package com.rasto.assistant.core.text

/** Türkçe sayı kelimelerini sayıya çevirir: "yirmi beş" -> 25, "sekize" -> 8, "yarım" -> 0.5 */
object TurkishNumbers {
    private val units = linkedMapOf(
        "sıfır" to 0, "bir" to 1, "iki" to 2, "üç" to 3, "dört" to 4, "dörd" to 4, "beş" to 5,
        "altı" to 6, "yedi" to 7, "sekiz" to 8, "dokuz" to 9
    )
    private val tens = linkedMapOf(
        "on" to 10, "yirmi" to 20, "otuz" to 30, "kırk" to 40, "elli" to 50,
        "altmış" to 60, "yetmiş" to 70, "seksen" to 80, "doksan" to 90
    )
    private val suffixes = setOf(
        "", "e", "a", "ye", "ya", "de", "da", "te", "ta", "i", "ı", "u", "ü", "yi", "yı", "yu", "yü",
        "'e", "'a", "'ye", "'ya", "'de", "'da", "'te", "'ta", "'i", "'ı", "'u", "'ü", "'yi", "'yı", "'yu", "'yü",
        "da", "de", "ında", "inde", "unda", "ünde", "nda", "nde", "lık", "lik", "luk", "lük", "dan", "den", "tan", "ten",
        "'dan", "'den", "'tan", "'ten", "'nda", "'nde",
        "ın", "in", "un", "ün", "nın", "nin", "nun", "nün", "'ın", "'in", "'un", "'ün", "'nın", "'nin", "'nun", "'nün",
        "sı", "si", "su", "sü", "'sı", "'si", "'su", "'sü", "ar", "er", "şar", "şer"
    )

    /** Tek kelimenin sayısal değeri (ekleriyle birlikte). Sayı değilse null. */
    fun wordValue(token: String): Int? {
        val t = TurkishText.lower(token)
        if (t.startsWith("yüzde") || t == "onay" || t == "ona" && false) return null
        // rakam + ek: "8'e", "30'da", "15te"
        val m = Regex("^(\\d+)(.*)$").find(t)
        if (m != null) {
            val rest = m.groupValues[2]
            if (rest.isEmpty() || rest.startsWith("'") || rest.length <= 4) return m.groupValues[1].toIntOrNull()
        }
        val all = (units.entries + tens.entries + listOf(
            java.util.AbstractMap.SimpleEntry("yüz", 100),
            java.util.AbstractMap.SimpleEntry("bin", 1000)
        )).sortedByDescending { it.key.length }
        for ((w, v) in all) {
            if (t == w) return v
            if (t.startsWith(w) && t.removePrefix(w) in suffixes) return v
        }
        return null
    }

    /**
     * Ardışık kelimelerden sayı okur. Döner: (değer, kullanılan kelime sayısı) ya da null.
     * "on iki" -> 12, "yüz elli" -> 150, "iki bin" -> 2000, "3,5" -> 3.5
     */
    fun parseAt(tokens: List<String>, start: Int): Pair<Double, Int>? {
        if (start >= tokens.size) return null
        val first = TurkishText.lower(tokens[start])
        // ondalıklı rakam
        Regex("^(\\d+)[.,](\\d+)").find(first)?.let {
            val v = (it.groupValues[1] + "." + it.groupValues[2]).toDoubleOrNull()
            if (v != null) return v to 1
        }
        if (first == "yarım") return 0.5 to 1
        if (first == "çeyrek") return 0.25 to 1
        var total = 0
        var current = 0
        var used = 0
        var i = start
        while (i < tokens.size) {
            val v = wordValue(tokens[i]) ?: break
            val isDigit = tokens[i].firstOrNull()?.isDigit() == true
            if (isDigit && used > 0) break
            when {
                v == 1000 -> { total += (if (current == 0) 1 else current) * 1000; current = 0 }
                v == 100 -> { current = (if (current == 0) 1 else current) * 100 }
                else -> current += v
            }
            used++
            i++
            if (isDigit) break
            // ekli kelime sayının sonudur ("sekize")
            val low = TurkishText.lower(tokens[i - 1])
            if (units.keys.none { it == low } && tens.keys.none { it == low } && low != "yüz" && low != "bin") break
        }
        if (used == 0) return null
        var value = (total + current).toDouble()
        if (i < tokens.size && TurkishText.lower(tokens[i]).startsWith("buçuk")) { value += 0.5; used++ }
        return value to used
    }

    /** Metindeki tüm sayı kelimelerini rakama çevirir: "on iki artı üç" -> "12 artı 3" */
    fun digitize(text: String): String {
        val tokens = text.split(' ').filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var i = 0
        while (i < tokens.size) {
            val p = parseAt(tokens, i)
            val loneBir = p != null && p.second == 1 && TurkishText.lower(tokens[i]) == "bir" && !isNumericContext(tokens, i)
            if (p != null && !loneBir) {
                val (v, used) = p
                val last = tokens[i + used - 1]
                val suffix = Regex("^(?:\\d+|[a-zçğıöşü]+?)('[a-zçğıöşü]+)$").find(last)?.groupValues?.get(1) ?: ""
                out.add(fmt(v) + suffix)
                i += used
            } else {
                out.add(tokens[i]); i++
            }
        }
        return out.joinToString(" ")
    }

    private fun isNumericContext(tokens: List<String>, i: Int): Boolean {
        val next = tokens.getOrNull(i + 1) ?: return false
        return next in setOf("artı", "eksi", "çarpı", "bölü", "kere", "dakika", "saat", "saniye", "gün", "hafta")
    }

    fun fmt(v: Double): String = if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
}

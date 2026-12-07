package com.rasto.assistant.wake

import com.rasto.assistant.core.text.TurkishText

/**
 * Cihaz üzerindeki tanıyıcının (Vosk, vosk-model-small-tr-0.3) çıkardığı metinde "ROZA" uyandırma kelimesini arar.
 *
 * Ölçüm (tools/wake-eval, gerçek Vosk modeli + Microsoft neural Türkçe sesler): "roza" model sözlüğünde YOK.
 * Model "Roza"yı çoğunlukla "rosa" ya da "rozet", bazen "rıza" / "razı" diye yazar. Bunlar gerçek kelimeler
 * olduğu için yanlış tetiklenmeyi azaltmak üzere:
 *  1) Uyandırma kelimesi cümlenin BAŞINDA olmalı (önünde en fazla "hey", "tamam" gibi bir seslenme kelimesi).
 *     "bu rozeti al", "okulda rozet dağıttılar" gibi cümle ortası geçişler uyandırmaz.
 *  2) Belirsiz gerçek kelimeler ("rıza", "razı") yalnızca TEK BAŞINA söylenince uyandırır ("Rıza abi geldi" uyandırmaz).
 *  3) "rozet" ardından takmak/almak gibi bir fiil geliyorsa ("rozet taktım") uyandırmaz.
 *  4) Çekimli biçimler ("rozeti", "rosayı") uyandırmaz.
 *
 * sensitivity: 0 = sıkı (yalnızca liste), 1 = normal, 2 = hassas, 3 = çok hassas
 */
class WakeMatcher(
    extraVariants: Collection<String> = emptyList(),
    private val sensitivity: Int = 1,
) {
    data class Match(val wordIndex: Int, val wordsUsed: Int, val trailing: String)

    private val target = "roza"
    private val learned: Set<String> = extraVariants.map { norm(it) }.filter { it.isNotBlank() }.toSet()

    private fun norm(s: String) = TurkishText.normalize(s).replace(" ", "")

    private enum class Kind { STRONG, WEAK, NONE }

    private fun kind(token: String): Kind {
        if (token.isEmpty()) return Kind.NONE
        val folded = TurkishText.asciiFold(token)
        if (token in STRONG || folded in STRONG_FOLDED || token in learned || folded in learned) return Kind.STRONG
        if (token in BLOCKLIST || folded in BLOCKLIST_FOLDED) return Kind.NONE
        if (token in WEAK || folded in WEAK_FOLDED) return Kind.WEAK
        // Benzer yazımlar: "rozaa", "roja", "rossa" — hassas modlarda zayıf eşleşme sayılır
        if (sensitivity >= 2 && folded.length in 4..5 && folded.startsWith("ro") &&
            TurkishText.levenshtein(folded, target) <= 1) return Kind.WEAK
        return Kind.NONE
    }

    /** Metinde uyandırma kelimesi varsa konumunu ve ardından gelen komut metnini döner. */
    fun find(text: String): Match? {
        val words = TurkishText.normalize(text).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        // Uyandırma kelimesi yalnızca cümle başında aranır (0. kelime ya da seslenme kelimesinden sonra 1. kelime)
        val starts = if (words[0] in LEAD_IN && words.size > 1) listOf(0, 1) else listOf(0)
        for (i in starts) {
            if (i == 0 && words[0] in LEAD_IN && words.size > 1 && kind(words[0]) == Kind.NONE) continue
            // İki kelimelik birleşim: "ro za" -> "roza", "ro sa" -> "rosa"
            if (i + 1 < words.size) {
                val joined = words[i] + words[i + 1]
                if (joined.length <= 6 && kind(words[i]) == Kind.NONE && kind(joined) == Kind.STRONG) {
                    return accept(words, i, 2, Kind.STRONG)
                }
            }
            // Ekli biçim ("rosa'yı", "rıza'ya") bir kişiden söz ediyordur → uyandırmaz
            if (words[i].contains('\'') || words[i].contains('’')) continue
            val k = kind(words[i])
            if (k != Kind.NONE) return accept(words, i, 1, k)
        }
        return null
    }

    private fun accept(words: List<String>, i: Int, used: Int, k: Kind): Match? {
        val rest = words.drop(i + used)
        val head = TurkishText.asciiFold(words[i])
        // "rosa yı aradım" (= Rosa'yı aradım): tanıyıcı eki ayrı kelime yazmış
        if (rest.firstOrNull() in SUFFIX_FRAGMENTS) return null
        if (head.startsWith("rozet") && rest.firstOrNull()?.let { r -> NOT_A_COMMAND.any { r.startsWith(it) } } == true) return null
        if (k == Kind.WEAK && rest.isNotEmpty()) {
            // Belirsiz kelime ("rıza", "lozan", "rol") + devamı: yalnızca devamı açıkça bir komutsa ("rıza hava nasıl")
            if (sensitivity == 0 || rest.size > 6 || !hasCommandHint(rest)) return null
        }
        return Match(i, used, rest.joinToString(" "))
    }

    companion object {
        /** Model "Roza"yı bu biçimlerde yazıyor (ölçüldü) ya da yazabilir. */
        val STRONG = setOf("roza", "rozaa", "rosa", "rosaa", "rozet", "roze", "rose", "rozza", "rouza", "rosza")
        /** Gerçek kelimeler; yalnızca tek başına söylenince uyandırır. */
        val WEAK = setOf("rıza", "razı", "lozan", "roz", "ruza", "raza", "rol")
        /** Uyandırma kelimesinden önce söylenebilen seslenme kelimeleri. */
        val LEAD_IN = setOf("hey", "ey", "ya", "hadi", "tamam", "alo", "bak", "şey", "e", "ee", "evet", "hayır", "hı")
        /** "rozet taktım", "rozet aldım" … gibi gündelik cümleler. */
        val NOT_A_COMMAND = listOf("tak", "al", "ver", "dağıt", "mi", "mı", "sara", "serap", "şarap", "kazan", "topla", "koleksiyon")
        /** Ayrı yazılmış ekler: "rosa yı", "rıza ya", "rozet in" */
        val SUFFIX_FRAGMENTS = setOf("yı", "yi", "yu", "ya", "ye", "nın", "nin", "nun", "ın", "in", "a", "e", "ı", "i", "dan", "den", "la", "le", "yla", "yle", "cığım")
        /** Komut olduğunu gösteren kelimeler (belirsiz uyandırma kelimesinden sonra gelirse kabul edilir). */
        val COMMAND_HINTS = setOf(
            "aç", "kapat", "ara", "arasana", "kıs", "yükselt", "artır", "azalt", "yaz", "gönder", "yolla", "çal", "oynat", "söyle",
            "nasıl", "kaç", "oku", "kur", "hatırlat", "başlat", "durdur", "dur", "sus", "bul", "göster", "çek", "dinliyor", "dinle",
            "musun", "misin", "mısın", "geç", "sor", "anlat", "hesapla", "çevir", "ağaç", "aç.", "yap", "ayarla", "kaydet", "sil", "not",
        )
        fun hasCommandHint(rest: List<String>) = rest.any { it in COMMAND_HINTS || it.endsWith("sana") || it.endsWith("sene") }

        /**
         * Dilbilgisi (anahtar kelime) tanıyıcısının sonucu uyandırma sayılır mı?
         * Dilbilgisi tanıyıcısı her sesi listedeki bir kelimeye zorlar; bu yüzden güven puanı yeterli olmalı VE
         * serbest tanıyıcı da cümle başında "roza"ya benzer bir şey duymuş olmalı.
         * @param confs dilbilgisi sonucundaki (unk dışı) kelimelerin güven puanları; null = kısmi sonuç
         */
        fun grammarWake(gText: String, confs: List<Double>?, minConf: Double, freeText: String): Boolean {
            val t = gText.replace("[unk]", " ").trim()
            if (t.isBlank()) return false
            // Model "Roza"yı çoğu zaman iki parça yazar: "ro za" (ardından gelen "sa"/"za" yankı/devam parçasıdır)
            val g = t.split(' ').filter { it.isNotBlank() }
            val joined = if (g.size >= 2 && g[0] == "ro") g[0] + g[1] else g[0]
            val strong = joined in setOf("roza", "rosa", "roze", "rose")
            val weak = joined == "rozet"
            if (!strong && !weak) return false
            val free = TurkishText.normalize(freeText).split(' ').filter { it.isNotBlank() }
            if (confs == null) return false // yalnızca kesin sonuçta karar ver
            if (weak && free.size > 2) return false
            val conf = if (confs.isEmpty()) 0.0 else confs.average()
            val need = (if (weak) minConf + 0.15 else minConf) + if (free.size > 3) 0.1 else 0.0
            if (conf < need) return false
            // Not: "rol zor" gibi kısa söyleyişlerde devam şartını gevşetmek ölçümde 2-3 algılama kazandırıp
            // 4-15 yanlış tetikleme ("razı oldum", "rıza gösterdi", "rozet taktım") ekledi; bu yüzden gevşetilmedi.
            return corroborated(free)
        }

        /** Serbest tanıyıcı cümle başında "roza"ya benzer bir kelime duymuş mu; devamı (varsa) bir komut mu? */
        fun corroborated(free: List<String>): Boolean {
            if (free.isEmpty() || free.size > 5) return false
            val w = if (free[0] in LEAD_IN && free.size > 1) free.drop(1) else free
            val first = w[0]
            if (first.contains('\'')) return false
            val f = TurkishText.asciiFold(first)
            val close = f.length in 3..6 && (f[0] == 'r' || f[0] == 'l') && first !in BLOCKLIST &&
                TurkishText.levenshtein(f, "roza") <= 2
            if (!close) return false
            val rest = w.drop(1)
            if (rest.firstOrNull() in SUFFIX_FRAGMENTS) return false
            return rest.isEmpty() || hasCommandHint(rest)
        }

        /** Gerçek Türkçe kelimeler: bunlar asla uyandırmaz. */
        @JvmField val BLOCKLIST = setOf(
            "roma", "rota", "rock", "roket", "rozeti", "rozetini", "rozetler", "rosayı", "rosaya",
            "koza", "boza", "poza", "toz", "razıyım", "rızam", "rıza'ya", "radyo", "rahat", "rasat", "rakı", "rapor",
            "rast", "rasto", "rasta", "rastı", "rastla", "resmi", "rakam", "ranza", "rampa", "rasgele", "rastgele", "roman", "romanya",
        )
        private val STRONG_FOLDED = STRONG.map { TurkishText.asciiFold(it) }.toSet()
        private val WEAK_FOLDED = WEAK.map { TurkishText.asciiFold(it) }.toSet()
        private val BLOCKLIST_FOLDED = BLOCKLIST.map { TurkishText.asciiFold(it) }.toSet()
    }
}

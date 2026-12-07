package com.rasto.assistant.ai

import com.rasto.assistant.AppContainer
import com.rasto.assistant.core.text.TurkishText
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Halini hatırını soran güzel bir mesaj yaz", "doğum günü mesajı yaz" gibi isteklerde
 * mesajı kelimesi kelimesine göndermek yerine RASTO mesajı kendisi yazar.
 * Önce yapay zekâ (telefondaki Gemma/Qwen ya da varsa bulut), yoksa hazır kalıplar.
 * Her durumda gönderimden önce kullanıcıya okunur ve onay istenir.
 */
object MessageComposer {
    private val QUAL = "(güzel|kısa|uzun|tatlı|romantik|komik|resmi|samimi|hoş|anlamlı|duygusal|nazik|kibar|esprili|sevimli|içten)"
    private val VERBS = "(soran|soracak|sorsun|diyen|diyecek|isteyen|kutlayan|anlatan|söyleyen|içeren|dileyen|özleyen|soruşturan)"

    /** Metin, mesajın kendisi değil de "nasıl bir mesaj yazılacağı" talimatı mı? */
    fun isComposeRequest(text: String): Boolean {
        val t = TurkishText.lower(text).trim().trimEnd('.', '!')
        if (t.isBlank()) return false
        return Regex("$QUAL\\s+(bir\\s+)?(mesaj|şey|şeyler|söz|cümle)").containsMatchIn(t) ||
            Regex("$VERBS\\s+($QUAL\\s+)?(bir\\s+)?(mesaj|şey|şeyler|söz|cümle)").containsMatchIn(t) ||
            Regex("(bir\\s+)?mesaj(ı)?\\s+(sen\\s+)?(yaz|hazırla|oluştur|düşün|uydur)$").containsMatchIn(t) ||
            Regex("(doğum günü|bayram|yılbaşı|özür|teşekkür|tebrik|kutlama|günaydın|iyi geceler|geçmiş olsun|başsağlığı|sevgililer günü|anneler günü|babalar günü)\\s+mesajı").containsMatchIn(t) ||
            Regex("^(sen\\s+)?(bir şeyler|güzel bir şey|aklına gelen|ne istersen)\\s+(yaz|yolla|gönder)").containsMatchIn(t) ||
            Regex("^sen (yaz|bul|düşün)").containsMatchIn(t)
    }

    /** Kişiye hitap: "annem" → "Anneciğim", "hakan" → "Hakan" */
    fun addressOf(contact: String): String {
        val n = TurkishText.lower(TurkishText.stripName(contact)).trim()
        return when (n) {
            "annem", "anne" -> "Anneciğim"
            "babam", "baba" -> "Babacığım"
            "kardeşim" -> "Kardeşim"
            "ablam" -> "Ablacığım"
            "abim", "ağabeyim" -> "Abi"
            "eşim", "karım", "kocam", "sevgilim" -> "Canım"
            else -> n.split(' ').firstOrNull()?.replaceFirstChar { it.uppercase(java.util.Locale("tr")) } ?: ""
        }
    }

    /** Mesajı serbestçe yazabilecek bir yapay zekâ (bulut ya da Gemma 4) var mı? */
    fun hasWriter(c: AppContainer): Boolean {
        val llm = c.answerLlm() ?: return false
        return !llm.onDevice || c.onDevice.readyModels().any { it.id == "gemma4-e2b" }
    }

    /** Mesajı yazar; yazamazsa null. previous: önceki taslak (ör. "daha kısa yaz" düzeltmesi için) */
    suspend fun compose(c: AppContainer, contact: String, instruction: String, previous: String? = null): String? {
        val who = addressOf(contact)
        // Küçük Qwen modelleri mesaj yazmada kötü; yalnızca bulut ya da Gemma 4 varsa yapay zekâya yazdır
        val gemma = c.onDevice.readyModels().any { it.id == "gemma4-e2b" }
        val llm = c.answerLlm()?.takeIf { !it.onDevice || gemma }
        if (llm != null) {
            val sys = "Kullanıcının ağzından, ona yakın biri olan $who kişisine gönderilecek kısa bir WhatsApp mesajı yaz. " +
                "Doğal, samimi, günlük bir dil kullan; en fazla 2-3 cümle; en fazla 1 emoji. Yalnızca mesaj metnini yaz: tırnak, açıklama, başlık, çeviri yazma. " +
                "İstekte bir dil belirtilmişse (Rusça, İngilizce, Almanca vb.) mesajı TAMAMEN o dilde ve o dilin alfabesiyle yaz; belirtilmemişse Türkçe yaz. " +
                "Mesaja \"$who\" diye hitap ederek başlayabilirsin."
            val ask = buildString {
                append("İstek: ").append(instruction)
                if (!previous.isNullOrBlank()) append("\nÖnceki taslak: ").append(previous).append("\nBu isteğe göre FARKLI şekilde yeniden yaz.")
            }
            val out = try { withTimeoutOrNull(30_000) { llm.complete(sys, listOf("user" to ask)) } } catch (_: Exception) { null }
            clean(out)?.takeIf { it != previous }?.let { return it }
        }
        // Başka dilde istendiyse Türkçe hazır kalıp uygun değil
        if (Regex("(rusça|ingilizce|almanca|fransızca|arapça|ispanyolca|italyanca|ukraynaca|azerice|kürtçe)").containsMatchIn(TurkishText.lower(instruction))) return null
        return template(who, instruction, previous)
    }

    private fun clean(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var t = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        t = t.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("İşte") && !it.endsWith(":") }.joinToString(" ")
        t = t.trim().trim('"', '“', '”', '\'', '*').trim()
        if (t.length < 3 || t.length > 400) return null
        if (isComposeRequest(t)) return null // model isteği tekrarladıysa
        return t
    }

    private val TEMPLATES: List<Pair<Regex, List<String>>> = listOf(
        Regex("doğum gün|iyi ki doğ") to listOf(
            "İyi ki doğdun {Ad}! 🎉",
            "Doğum günün kutlu olsun {Ad}! Nice sağlıklı, mutlu yıllara 🎉",
            "İyi ki doğdun {Ad}! Yeni yaşın sana sağlık, huzur ve bol mutluluk getirsin. Nice güzel yıllara 🎂",
        ),
        Regex("günaydın") to listOf(
            "Günaydın {Ad} ☀️",
            "Günaydın {Ad}! Güzel bir gün geçirmeni dilerim ☀️",
            "Günaydın {Ad}! Umarım güne güzel başlamışsındır, bugün her şey gönlünce olsun ☀️",
        ),
        Regex("iyi gece") to listOf(
            "İyi geceler {Ad} 🌙",
            "İyi geceler {Ad}, tatlı rüyalar 🌙",
            "İyi geceler {Ad}, günün yorgunluğunu at, güzel bir uyku çek. Yarın görüşürüz 🌙",
        ),
        Regex("teşekkür|sağ ol") to listOf(
            "Çok teşekkürler {Ad} 🙏",
            "{Ad}, çok teşekkür ederim, eline sağlık.",
            "{Ad}, gerçekten çok teşekkür ederim. Yaptığın şey benim için çok değerliydi, iyi ki varsın.",
        ),
        Regex("özür|affet") to listOf(
            "Kusura bakma {Ad}, özür dilerim.",
            "{Ad}, kusura bakma, gerçekten özür dilerim. Seni kırmak istemezdim.",
            "{Ad}, olanlar için gerçekten çok üzgünüm, özür dilerim. Seni kırmak hiç istemezdim; konuşabilirsek çok sevinirim.",
        ),
        Regex("geç kal|gecik") to listOf(
            "{Ad}, biraz gecikeceğim.",
            "{Ad}, biraz gecikeceğim, kusura bakma. Geldiğimde haber veririm.",
        ),
        Regex("bayram") to listOf(
            "Bayramın kutlu olsun {Ad}!",
            "Bayramın kutlu olsun {Ad}! Sevdiklerinle birlikte güzel bir bayram geçirmeni dilerim.",
        ),
        Regex("yılbaşı|yeni yıl") to listOf(
            "Mutlu yıllar {Ad}! 🎆",
            "Mutlu yıllar {Ad}! Yeni yılın sağlık, mutluluk ve huzur getirmesini dilerim 🎆",
        ),
        Regex("geçmiş olsun|hasta|iyileş") to listOf(
            "Geçmiş olsun {Ad}, çabuk iyileş.",
            "Geçmiş olsun {Ad}, çok üzüldüm. En kısa zamanda iyileşmeni dilerim; bir ihtiyacın olursa söyle.",
        ),
        Regex("tebrik|kutla") to listOf(
            "Tebrikler {Ad}! 👏",
            "{Ad}, tebrik ederim, çok sevindim! Başarılarının devamını dilerim.",
        ),
        Regex("seviyorum|romantik|sevgi|aşk") to listOf(
            "Seni seviyorum {Ad} ❤️",
            "{Ad}, seni çok seviyorum, iyi ki varsın ❤️",
            "{Ad}, aklım hep sende. Seni çok seviyorum, iyi ki hayatımdasın ❤️",
        ),
        Regex("hal|hatır|nasıl|özle|merak") to listOf(
            "Selam {Ad}, nasılsın? 😊",
            "{Ad}, nasılsın? İyisindir umarım.",
            "Merhaba {Ad}, nasılsın? Uzun zamandır konuşamadık, iyisindir umarım.",
            "Merhaba {Ad}, nasılsın? Uzun zamandır konuşamadık, iyisindir umarım. Neler yapıyorsun, işler nasıl gidiyor?",
            "{Ad}, aklıma geldin, nasılsın? Ailen, işlerin nasıl gidiyor? Bir ara görüşelim, özledim seni.",
        ),
    )

    /** Yapay zekâ yoksa: hazır mesajlar; "kısa/uzun" isteğine uyar, öncekinden farklısını seçer */
    private fun template(who: String, instruction: String, previous: String?): String? {
        val i = TurkishText.lower(instruction)
        val list = TEMPLATES.firstOrNull { it.first.containsMatchIn(i.substringBefore("şu mesajı yeniden yaz")) }?.second ?: return null
        val filled = list.map { fill(it, who) }.sortedBy { it.length }
        val short = Regex("kısa|az|tek cümle|basit").containsMatchIn(i)
        val long = Regex("uzun|detaylı|ayrıntılı|daha çok").containsMatchIn(i)
        val prevLen = previous?.length ?: Int.MAX_VALUE
        val pool = when {
            short && previous != null -> filled.filter { it.length < prevLen }.ifEmpty { listOf(filled.first()) }
            short -> filled.take((filled.size + 1) / 2)
            long && previous != null -> filled.filter { it.length > prevLen }.ifEmpty { listOf(filled.last()) }
            long -> filled.drop(filled.size / 2)
            else -> filled
        }
        val fresh = pool.filter { it != previous }.ifEmpty { filled.filter { it != previous } }.ifEmpty { filled }
        return when {
            short && previous != null -> fresh.last()   // bir öncekinden biraz kısa
            long && previous != null -> fresh.first()   // bir öncekinden biraz uzun
            else -> fresh.random()
        }
    }

    private fun fill(t: String, who: String): String =
        if (who.isBlank()) t.replace(" {Ad}", "").replace("{Ad}, ", "").replace("{Ad}", "").replaceFirstChar { it.uppercase() }
        else t.replace("{Ad}", who)
}

/**
 * Herhangi bir mesajı, kime giderse gitsin, kullanıcının sözlü düzeltmesine göre değiştirir.
 * Yapay zekâ olmadan da çalışan kesin işlemler: değiştir, sil, ekle, emoji, kısalt, uzat, samimi/resmi yap.
 */
object MessageEditor {
    private val EMOJI = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]")
    private const val SUF = "('?(y)?[ıiuü]|'?(n)?[ıiuü]n)?"

    /** Kesin (yapısal) bir düzenleme isteği mi? */
    fun isStructural(instr: String): Boolean {
        val i = TurkishText.lower(instr).trim().trimEnd('.', '!')
        return Regex(" yerine .+").containsMatchIn(i) ||
            Regex("^(.*[, ])?(sonuna|en sona|sona|başına|en başa|başa) .+ ekle$").containsMatchIn(i) ||
            Regex("(kısmını|kelimesini|cümlesini|lafını)? ?(çıkar|sil|kaldır|yazma|olmasın)$").containsMatchIn(i) ||
            Regex("(emoji|kalp|gülen yüz|surat) (ekle|koy|olsun)").containsMatchIn(i) ||
            Regex("(ismini|adını|ismiyle|adıyla|hitap)").containsMatchIn(i) ||
            Regex(" (diye|de|da) ekle$").containsMatchIn(i)
    }

    /** Stil isteği: kısa, uzun, samimi, resmi */
    fun isStyle(instr: String): Boolean =
        Regex("(kısa|kısalt|uzun|uzat|samimi|resmi|ciddi|kibar|sıcak|soğuk|soru|emoji)").containsMatchIn(TurkishText.lower(instr))

    /** Düzenlenmiş mesajı döner; istek anlaşılmazsa null. */
    fun edit(message: String, instruction: String, who: String, structuralOnly: Boolean = false): String? {
        val i = TurkishText.lower(instruction).trim().trimEnd('.', '!')
            .replace(Regex("^(hayır|yok|olmadı|beğenmedim|şöyle|şunu)[, ]+"), "").trim()
        var m = message.trim()
        // "X yerine Y yaz/de/koy"
        Regex("(.+?)$SUF yerine (.+?)( (yaz|de|koy|olsun|kullan))?$").find(i)?.let { r ->
            val from = r.groupValues[1].trim(); val to = r.groupValues[5].trim()
            val idx = TurkishText.lower(m).indexOf(from)
            if (idx >= 0 && to.isNotBlank()) return tidy(m.substring(0, idx) + to + m.substring(idx + from.length))
        }
        // "sonuna X ekle" / "başına X ekle"
        Regex("^(sonuna|en sona|sona) (.+?) ekle$").find(i)?.let { return joinEnd(m, it.groupValues[2]) }
        Regex("^(başına|en başa|başa) (.+?) ekle$").find(i)?.let { return it.groupValues[2].trim().replaceFirstChar { c -> c.uppercase() } + " " + m.replaceFirstChar { c -> c.lowercase() } }
        // "X kısmını / kelimesini çıkar|sil|kaldır"
        Regex("^(.+?)( (kısmını|kelimesini|cümlesini|lafını))? (çıkar|sil|kaldır|yazma|olmasın)$").find(i)?.let { r ->
            val phrase = r.groupValues[1].trim()
            if (phrase.startsWith("emoji")) return m.replace(EMOJI, "").replace(Regex("\\s+"), " ").trim()
            // Ekli hâlinden kökü bul: "yarın"ı kısmını → yarın, "selamı" → selam
            val cands = linkedSetOf(phrase, phrase.replace("'", ""))
            for (sfx in listOf("'yı", "'yi", "'yu", "'yü", "'ı", "'i", "'u", "'ü", "yı", "yi", "yu", "yü", "ı", "i", "u", "ü")) if (phrase.endsWith(sfx)) cands.add(phrase.dropLast(sfx.length))
            val lower = TurkishText.lower(m)
            val what = cands.filter { it.length >= 2 }.sortedByDescending { it.length }.firstOrNull { lower.contains(it) }
            if (what != null) {
                val idx = lower.indexOf(what)
                return tidy(m.substring(0, idx) + m.substring(idx + what.length))
            }
        }
        // "emoji ekle", "kalp koy"
        if (Regex("(emoji|kalp|gülen yüz|surat) (ekle|koy|olsun)").containsMatchIn(i)) {
            val e = when { i.contains("kalp") -> "❤️"; Regex("sev|aşk|canım").containsMatchIn(TurkishText.lower(m)) -> "❤️"; else -> "😊" }
            return if (m.contains(e)) m else "$m $e"
        }
        // "ismini/adını ekle", "hitap et"
        if (Regex("(ismini|adını|ismiyle|adıyla|hitap)").containsMatchIn(i) && who.isNotBlank() && !m.startsWith(who)) return "$who, " + m.replaceFirstChar { it.lowercase() }
        // "X diye ekle" / "X de ekle"
        Regex("^(.+?) (diye|de|da) ekle$").find(i)?.let { return joinEnd(m, it.groupValues[1]) }
        if (structuralOnly) return null
        // Stil
        when {
            Regex("kısa|kısalt|özetle|tek cümle").containsMatchIn(i) -> {
                val sentences = m.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
                val shortened = if (sentences.size > 1) sentences.dropLast(1).joinToString(" ")
                else m.split(',').first().trim().let { if (it.length < m.length) it.trimEnd() + if (m.trim().endsWith("?")) "?" else "." else m }
                val cut = shortened.replace(Regex("(?<![\\p{L}])(gerçekten|cidden|aslında|çok çok|biraz) "), "")
                return cut.takeIf { it.isNotBlank() && it != m }
            }
            Regex("uzun|uzat|detay|ayrıntı").containsMatchIn(i) -> {
                val add = listOf("Kendine iyi bak.", "Görüşmek üzere!", "Haberleşelim.").firstOrNull { !m.contains(it) } ?: return null
                return joinEnd(m, add)
            }
            Regex("samimi|sıcak|içten|tatlı").containsMatchIn(i) -> {
                var r = m.replace(Regex("^Merhaba"), "Selam").replace(" Saygılarımla.", "")
                if (!r.contains(EMOJI)) r = "$r 😊"
                return r.takeIf { it != m }
            }
            Regex("resmi|ciddi|kibar").containsMatchIn(i) -> {
                var r = m.replace(EMOJI, "").replace(Regex("^Selam"), "Merhaba").replace(Regex("\\s+"), " ").trim()
                if (!r.endsWith("Saygılarımla.")) r = joinEnd(r, "Saygılarımla.")
                return r.takeIf { it != m }
            }
            Regex("soru (yap|olsun|şeklinde)").containsMatchIn(i) ->
                return m.trimEnd('.', '!').let { if (it.endsWith("?")) it else "$it?" }
        }
        return null
    }

    private fun joinEnd(m: String, add: String): String {
        val a = add.trim().replaceFirstChar { it.uppercase() }
        val base = m.trimEnd()
        return if (base.endsWith(".") || base.endsWith("!") || base.endsWith("?") || EMOJI.containsMatchIn(base.takeLast(2))) "$base $a" else "$base. $a"
    }

    private fun tidy(s: String) = s.replace(Regex("\\s+([,.!?])"), "$1").replace(Regex("\\s+"), " ").replace(Regex("^[,. ]+"), "").trim()
        .replaceFirstChar { it.uppercase() }
}

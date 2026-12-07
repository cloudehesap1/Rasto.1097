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
            else -> n.split(' ').firstOrNull()?.replaceFirstChar { it.uppercase() } ?: ""
        }
    }

    /** Mesajı yazar; yazamazsa null. previous: önceki taslak (ör. "daha kısa yaz" düzeltmesi için) */
    suspend fun compose(c: AppContainer, contact: String, instruction: String, previous: String? = null): String? {
        val who = addressOf(contact)
        c.answerLlm()?.let { llm ->
            val sys = "Kullanıcının ağzından, ona yakın biri olan $who kişisine gönderilecek kısa bir WhatsApp mesajı yaz. " +
                "Doğal, samimi, günlük Türkçe kullan; en fazla 2-3 cümle; en fazla 1 emoji. Yalnızca mesaj metnini yaz: tırnak, açıklama, başlık yazma. " +
                "Mesaja \"$who\" diye hitap ederek başlayabilirsin."
            val ask = buildString {
                append("İstek: ").append(instruction)
                if (!previous.isNullOrBlank()) append("\nÖnceki taslak: ").append(previous).append("\nBu isteğe göre yeniden yaz.")
            }
            val out = try { withTimeoutOrNull(30_000) { llm.complete(sys, listOf("user" to ask)) } } catch (_: Exception) { null }
            clean(out)?.let { return it }
        }
        return template(who, instruction)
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

    /** Yapay zekâ yoksa sık istekler için hazır mesajlar */
    private fun template(who: String, instruction: String): String? {
        val i = TurkishText.lower(instruction)
        val h = if (who.isBlank()) "" else "$who, "
        val hi = if (who.isBlank()) "Merhaba" else "Merhaba $who"
        return when {
            Regex("hal|hatır|nasıl|özle").containsMatchIn(i) -> "$hi, nasılsın? Uzun zamandır konuşamadık, iyisindir umarım. Neler yapıyorsun, işler nasıl gidiyor?"
            i.contains("doğum gün") -> "Doğum günün kutlu olsun ${who.ifBlank { "" }}! Nice sağlıklı, mutlu yıllara 🎉".replace(" !", "!")
            i.contains("günaydın") -> "Günaydın ${who}! Güzel bir gün geçirmeni dilerim ☀️".replace(" !", "!")
            i.contains("iyi gece") -> "İyi geceler ${who}, tatlı rüyalar 🌙".replace(" ,", ",")
            i.contains("teşekkür") -> "${h}çok teşekkür ederim, eline sağlık. Gerçekten çok sevindim.".replaceFirstChar { it.uppercase() }
            i.contains("özür") -> "${h}kusura bakma, gerçekten özür dilerim. Seni kırmak istemezdim.".replaceFirstChar { it.uppercase() }
            i.contains("geç") && i.contains("kal") -> "${h}biraz gecikeceğim, kusura bakma. Geldiğimde haber veririm.".replaceFirstChar { it.uppercase() }
            i.contains("bayram") -> "Bayramın kutlu olsun ${who}! Sevdiklerinle birlikte güzel bir bayram geçirmeni dilerim.".replace(" !", "!")
            i.contains("yılbaşı") || i.contains("yeni yıl") -> "Mutlu yıllar ${who}! Yeni yılın sağlık, mutluluk ve huzur getirmesini dilerim 🎆".replace(" !", "!")
            i.contains("geçmiş olsun") -> "Geçmiş olsun ${who}, çok üzüldüm. En kısa zamanda iyileşmeni dilerim, bir ihtiyacın olursa söyle.".replace(" ,", ",")
            i.contains("tebrik") || i.contains("kutla") -> "${h}tebrik ederim, çok sevindim! Başarılarının devamını dilerim.".replaceFirstChar { it.uppercase() }
            i.contains("seviyorum") || i.contains("romantik") || i.contains("sevgi") -> "${h}seni çok seviyorum, iyi ki varsın ❤️".replaceFirstChar { it.uppercase() }
            else -> null
        }
    }
}

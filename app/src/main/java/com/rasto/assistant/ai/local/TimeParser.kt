package com.rasto.assistant.ai.local

import com.rasto.assistant.core.text.TurkishNumbers
import com.rasto.assistant.core.text.TurkishText
import java.time.LocalDateTime

/** "yarın sabah sekize", "yarım saat sonra", "20 dakika sonra", "akşam 7 buçukta" gibi ifadeleri çözer. */
object TimeParser {

    data class TimeSpec(
        /** Göreli süre (dakika). Mutlak saat yerine "X dakika sonra" denmişse dolu. */
        val inMinutes: Int? = null,
        val hour: Int? = null,
        val minute: Int? = null,
        /** 0 = bugün/bir sonraki, 1 = yarın, 2 = öbür gün */
        val dayOffset: Int = 0,
        val dayExplicit: Boolean = false,
        /** Kullanılan ifade (komut metninden çıkarmak için) */
        val matchedText: String = "",
    ) {
        fun resolve(now: LocalDateTime): LocalDateTime? {
            if (inMinutes != null) return now.plusMinutes(inMinutes.toLong()).withSecond(0).withNano(0)
            val h = hour ?: return null
            var t = now.withHour(h % 24).withMinute(minute ?: 0).withSecond(0).withNano(0).plusDays(dayOffset.toLong())
            if (!dayExplicit && t.isBefore(now)) t = t.plusDays(1)
            return t
        }
    }

    private val relRegex = Regex(
        "((?:\\d+(?:[.,]\\d+)?|yarım|çeyrek|bir buçuk|iki buçuk|[a-zçğıöşü]+(?: [a-zçğıöşü]+)?)) ?(saniye|dakika|dk|saat)(?:lık|lik)? ?(?:sonra|sonrasına|sonraya|içinde|sonrası)"
    )

    fun parse(textIn: String, now: LocalDateTime = LocalDateTime.now()): TimeSpec? {
        val text = TurkishText.normalize(textIn)
        // Göreli
        relRegex.find(text)?.let { m ->
            val amountText = m.groupValues[1]
            val unit = m.groupValues[2]
            val amount = amountOf(amountText) ?: return@let
            val minutes = when (unit) {
                "saniye" -> maxOf(1.0, amount / 60.0)
                "saat" -> amount * 60.0
                else -> amount
            }
            return TimeSpec(inMinutes = Math.round(minutes).toInt(), matchedText = m.value)
        }
        if (Regex("yarım saat (?:sonra|sonrasına)").containsMatchIn(text)) return TimeSpec(inMinutes = 30, matchedText = "yarım saat sonra")

        // Mutlak
        val tokens = text.split(' ')
        var dayOffset = 0
        var dayExplicit = false
        when {
            text.contains("öbür gün") || text.contains("ertesi gün") -> { dayOffset = 2; dayExplicit = true }
            text.contains("yarın") -> { dayOffset = 1; dayExplicit = true }
            text.contains("bugün") || text.contains("bu akşam") || text.contains("bu sabah") -> { dayOffset = 0; dayExplicit = true }
        }
        val pm = text.contains("akşam") || text.contains("öğleden sonra") || text.contains("öğlen") && !text.contains("öğlene kadar")
        val night = text.contains("gece")
        val morning = text.contains("sabah")

        // "08:30", "8.30", "saat 8", "sekize", "7 buçukta"
        Regex("(?<![\\d])(\\d{1,2})[:.](\\d{2})").find(text)?.let { m ->
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
            if (h in 0..23 && mi in 0..59) {
                return TimeSpec(hour = adjust(h, pm, night, morning), minute = mi, dayOffset = dayOffset, dayExplicit = dayExplicit, matchedText = m.value)
            }
        }
        val idx = tokens.indexOfFirst { it == "saat" }
        val searchFrom = if (idx >= 0) idx + 1 else 0
        for (i in searchFrom until tokens.size) {
            val tk = tokens[i]
            if (tk == "saat" || tk in setOf("bir", "on") && i + 1 < tokens.size && tokens[i + 1] in setOf("şarkı", "dakika", "saniye")) continue
            val p = TurkishNumbers.parseAt(tokens, i) ?: continue
            var (v, used) = p
            if (v < 0 || v >= 24) continue
            // "kırk dakika", "iki saat" gibi süreler değil, saat değeri olmalı
            val next = tokens.getOrNull(i + used)
            if (next != null && (next.startsWith("dakika") || next.startsWith("saat") || next.startsWith("saniye") || next.startsWith("gün"))) continue
            // Bağlam: "saat" kelimesi, gün/zaman kelimesi ya da yönelme eki olmalı
            val hasCtx = idx >= 0 || dayExplicit || pm || night || morning ||
                Regex("(e|a|ye|ya|de|da|te|ta|'e|'a|'ye|'ya|'de|'da|'te|'ta|buçukta|buçuğa)$").containsMatchIn(tokens[i + used - 1])
            if (!hasCtx) continue
            var minute = 0
            if (v != Math.floor(v)) { minute = 30; v = Math.floor(v) }
            val after = tokens.getOrNull(i + used)
            if (after != null && after.startsWith("buçu")) minute = 30
            if (after == "çeyrek" && tokens.getOrNull(i + used + 1)?.startsWith("geç") == true) minute = 15
            // "sekizi on geçe"
            if (after != null) {
                val mm = TurkishNumbers.parseAt(tokens, i + used)
                if (mm != null && tokens.getOrNull(i + used + mm.second)?.startsWith("geç") == true) minute = mm.first.toInt()
            }
            return TimeSpec(
                hour = adjust(v.toInt(), pm, night, morning), minute = minute, dayOffset = dayOffset,
                dayExplicit = dayExplicit, matchedText = tokens.subList(i, i + used).joinToString(" ")
            )
        }
        return null
    }

    private fun adjust(h: Int, pm: Boolean, night: Boolean, morning: Boolean): Int = when {
        morning -> if (h == 12) 0 else h
        pm && h in 1..11 -> h + 12
        night && h in 7..11 -> h + 12
        else -> h
    }

    private fun amountOf(s: String): Double? {
        val t = s.trim()
        if (t == "yarım") return 0.5
        if (t == "çeyrek") return 0.25
        if (t == "bir buçuk") return 1.5
        if (t == "iki buçuk") return 2.5
        t.replace(',', '.').toDoubleOrNull()?.let { return it }
        val toks = t.split(' ')
        val p = TurkishNumbers.parseAt(toks, 0) ?: return null
        return if (p.second == toks.size) p.first else {
            // "on beş" gibi iki kelimenin yalnızca ikincisi regex'e takılmış olabilir
            TurkishNumbers.parseAt(toks, toks.size - 1)?.first
        }
    }
}

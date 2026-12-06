package com.rasto.assistant.tools.calc

import com.rasto.assistant.core.text.TurkishNumbers
import com.rasto.assistant.core.text.TurkishText
import kotlin.math.pow
import kotlin.math.sqrt

/** Türkçe sözlü ifadeleri de anlayan güvenli hesap makinesi (eval yok, kendi ayrıştırıcısı). */
object Calculator {

    class CalcException(msg: String) : Exception(msg)

    /** "on iki artı üç çarpı dört" -> "12 + 3 * 4" */
    fun toExpression(text: String): String {
        var t = TurkishText.normalize(text)
        t = t.replace(Regex("(?<![\\p{L}\\d])(kaç eder|kaçtır|kaç|eder|nedir|ne eder|hesapla|hesaplar mısın|sonuç|lütfen|bana|söyle|işlemi)(?![\\p{L}\\d])"), " ")
        t = TurkishNumbers.digitize(t.replace(Regex("\\s+"), " ").trim())
        // yüzde: "150'nin yüzde 20'si" -> (150*20/100)
        Regex("(\\d+(?:[.,]\\d+)?)'?n[ıi]n (?:yüzde|%) ?(\\d+(?:[.,]\\d+)?)'?s[ıi]").find(t)?.let { m ->
            if (t.contains("yüzde") || t.contains("%")) {
                return "(${m.groupValues[1].replace(',', '.')}*${m.groupValues[2].replace(',', '.')}/100)"
            }
        }
        Regex("(?:yüzde|%) ?(\\d+(?:[.,]\\d+)?)'?(?:s[ıi]|i|ı)? ?(\\d+(?:[.,]\\d+)?)").find(t)?.let { m ->
            return "(${m.groupValues[2].replace(',', '.')}*${m.groupValues[1].replace(',', '.')}/100)"
        }
        val map = linkedMapOf(
            "artı" to "+", "eksi" to "-", "çarpı" to "*", "kere" to "*", "x" to "*", "×" to "*",
            "bölü" to "/", "÷" to "/", "üzeri" to "^", "üssü" to "^", "karekökü" to "sqrt", "karekök" to "sqrt",
            "parantez aç" to "(", "parantez kapat" to ")"
        )
        val words = t.split(' ').map { w ->
            map[w] ?: w.replace(Regex("'[a-zçğıöşü]+$"), "")
        }
        val joined = words.joinToString(" ")
            .replace(Regex("(\\d),(\\d)"), "$1.$2")
        // "9 sqrt" (dokuzun karekökü) -> sqrt(9)
        val fixed = joined.replace(Regex("(\\d+(?:\\.\\d+)?)\\S* sqrt"), "sqrt($1)")
        return fixed.replace(Regex("[^0-9.+\\-*/^()sqrt ]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    fun looksLikeMath(text: String): Boolean {
        val e = try { toExpression(text) } catch (_: Exception) { return false }
        return Regex("\\d").containsMatchIn(e) && Regex("[+\\-*/^]|sqrt").containsMatchIn(e)
    }

    fun evaluate(expr: String): Double = Parser(expr.replace(" ", "")).parse()

    fun format(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "tanımsız"
        val r = Math.round(v * 1e6) / 1e6
        return if (r == Math.floor(r) && kotlin.math.abs(r) < 1e15) r.toLong().toString()
        else r.toString().replace('.', ',')
    }

    private class Parser(val s: String) {
        var pos = 0
        fun parse(): Double {
            if (s.isEmpty()) throw CalcException("İfade boş")
            val v = expr()
            if (pos < s.length) throw CalcException("Beklenmeyen karakter: ${s[pos]}")
            return v
        }
        fun expr(): Double {
            var v = term()
            while (pos < s.length && (s[pos] == '+' || s[pos] == '-')) {
                val op = s[pos++]
                val r = term()
                v = if (op == '+') v + r else v - r
            }
            return v
        }
        fun term(): Double {
            var v = factor()
            while (pos < s.length && (s[pos] == '*' || s[pos] == '/')) {
                val op = s[pos++]
                val r = factor()
                if (op == '/' && r == 0.0) throw CalcException("Sıfıra bölme tanımsız")
                v = if (op == '*') v * r else v / r
            }
            return v
        }
        fun factor(): Double {
            var v = unary()
            if (pos < s.length && s[pos] == '^') { pos++; v = v.pow(factor()) }
            return v
        }
        fun unary(): Double {
            if (pos < s.length && s[pos] == '-') { pos++; return -unary() }
            if (pos < s.length && s[pos] == '+') { pos++; return unary() }
            return primary()
        }
        fun primary(): Double {
            if (s.startsWith("sqrt", pos)) {
                pos += 4
                val v = primary()
                if (v < 0) throw CalcException("Negatif sayının karekökü yok")
                return sqrt(v)
            }
            if (pos < s.length && s[pos] == '(') {
                pos++
                val v = expr()
                if (pos >= s.length || s[pos] != ')') throw CalcException("Parantez kapanmadı")
                pos++
                return v
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            if (start == pos) throw CalcException("Sayı bekleniyordu")
            return s.substring(start, pos).toDoubleOrNull() ?: throw CalcException("Geçersiz sayı")
        }
    }
}

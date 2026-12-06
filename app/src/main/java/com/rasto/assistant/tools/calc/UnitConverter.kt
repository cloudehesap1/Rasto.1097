package com.rasto.assistant.tools.calc

import com.rasto.assistant.core.text.TurkishText

/** Birim dönüştürme: uzunluk, ağırlık, hacim, sıcaklık, hız, alan, veri, zaman. */
object UnitConverter {
    private data class U(val dim: String, val factor: Double, val names: List<String>, val display: String)

    private val units = listOf(
        U("len", 1.0, listOf("metre", "m", "metreyi"), "metre"),
        U("len", 1000.0, listOf("kilometre", "km"), "kilometre"),
        U("len", 0.01, listOf("santimetre", "santim", "cm"), "santimetre"),
        U("len", 0.001, listOf("milimetre", "mm"), "milimetre"),
        U("len", 1609.344, listOf("mil", "mile"), "mil"),
        U("len", 0.3048, listOf("feet", "fit", "ayak", "ft"), "feet"),
        U("len", 0.0254, listOf("inç", "inch", "inc", "parmak"), "inç"),
        U("len", 0.9144, listOf("yarda", "yard"), "yarda"),
        U("len", 1852.0, listOf("deniz mili"), "deniz mili"),
        U("mass", 1.0, listOf("kilogram", "kilo", "kg"), "kilogram"),
        U("mass", 0.001, listOf("gram", "gr", "g"), "gram"),
        U("mass", 1000.0, listOf("ton"), "ton"),
        U("mass", 0.45359237, listOf("pound", "libre", "lb", "paund"), "pound"),
        U("mass", 0.028349523, listOf("ons", "ounce", "oz"), "ons"),
        U("vol", 1.0, listOf("litre", "lt", "l"), "litre"),
        U("vol", 0.001, listOf("mililitre", "ml"), "mililitre"),
        U("vol", 3.785411784, listOf("galon", "gallon"), "galon"),
        U("vol", 1000.0, listOf("metreküp", "m3"), "metreküp"),
        U("vol", 0.24, listOf("su bardağı", "bardak"), "su bardağı"),
        U("speed", 1.0, listOf("km/s", "kilometre saat", "km saat", "kmh"), "km/saat"),
        U("speed", 1.609344, listOf("mil saat", "mph"), "mil/saat"),
        U("speed", 3.6, listOf("metre saniye", "m/s"), "metre/saniye"),
        U("speed", 1.852, listOf("knot", "deniz mili saat"), "knot"),
        U("area", 1.0, listOf("metrekare", "m2"), "metrekare"),
        U("area", 1000.0, listOf("dönüm"), "dönüm"),
        U("area", 10000.0, listOf("hektar"), "hektar"),
        U("area", 1_000_000.0, listOf("kilometrekare", "km2"), "kilometrekare"),
        U("area", 4046.8564224, listOf("akre", "acre"), "akre"),
        U("data", 1.0, listOf("byte", "bayt"), "bayt"),
        U("data", 1024.0, listOf("kilobayt", "kb", "kilobyte"), "kilobayt"),
        U("data", 1024.0 * 1024, listOf("megabayt", "mb", "megabyte"), "megabayt"),
        U("data", 1024.0 * 1024 * 1024, listOf("gigabayt", "gb", "gigabyte", "giga"), "gigabayt"),
        U("data", 1024.0 * 1024 * 1024 * 1024, listOf("terabayt", "tb", "terabyte"), "terabayt"),
        U("time", 1.0, listOf("saniye", "sn"), "saniye"),
        U("time", 60.0, listOf("dakika", "dk"), "dakika"),
        U("time", 3600.0, listOf("saat"), "saat"),
        U("time", 86400.0, listOf("gün"), "gün"),
        U("time", 604800.0, listOf("hafta"), "hafta"),
        U("temp", 1.0, listOf("santigrat", "derece", "celsius", "c"), "santigrat"),
        U("temp", 1.0, listOf("fahrenhayt", "fahrenheit", "f"), "fahrenhayt"),
        U("temp", 1.0, listOf("kelvin", "k"), "kelvin"),
    )

    data class Result(val value: Double, val from: String, val to: String, val output: Double)

    private fun find(name: String): U? {
        val n = TurkishText.lower(name).trim().replace(Regex("'[a-zçğıöşü]+$"), "")
            .replace(Regex("(yi|yı|yu|yü|ye|ya|ı|i|u|ü|a|e|da|de|dan|den)$"), "")
        return units.firstOrNull { u -> u.names.any { it == TurkishText.lower(name).trim() } }
            ?: units.firstOrNull { u -> u.names.any { it == n } }
            ?: units.firstOrNull { u -> u.names.any { it.length > 2 && n.startsWith(it) } }
    }

    fun convert(value: Double, fromName: String, toName: String): Result? {
        val from = find(fromName) ?: return null
        val to = find(toName) ?: return null
        if (from.dim != to.dim) return null
        val out = if (from.dim == "temp") {
            val c = when (from.display) { "fahrenhayt" -> (value - 32) * 5 / 9; "kelvin" -> value - 273.15; else -> value }
            when (to.display) { "fahrenhayt" -> c * 9 / 5 + 32; "kelvin" -> c + 273.15; else -> c }
        } else value * from.factor / to.factor
        return Result(value, from.display, to.display, out)
    }

    /** "5 km kaç mil", "100 fahrenhayt kaç derece", "3 litre kaç mililitre" */
    fun parse(text: String): Triple<Double, String, String>? {
        val t = TurkishText.normalize(text)
        val m = Regex("(\\d+(?:[.,]\\d+)?) ?([a-zçğıöşü/0-9]+(?: [a-zçğıöşü]+)?) (?:kaç|ne kadar|kaç tane|to|=) ?([a-zçğıöşü/0-9]+(?: [a-zçğıöşü]+)?)").find(t)
            ?: Regex("(\\d+(?:[.,]\\d+)?) ?([a-zçğıöşü/0-9]+)'?(?:y[ıi]|[ıiuü])? ?([a-zçğıöşü/0-9]+)'?(?:y[ae]|[ae]) (?:çevir|dönüştür)").find(t)
            ?: return null
        val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        var from = m.groupValues[2].trim()
        var to = m.groupValues[3].trim().removeSuffix(" eder").removeSuffix(" yapar")
        if (find(from) == null) from = from.split(' ').first()
        if (find(to) == null) to = to.split(' ').first()
        if (find(from) == null || find(to) == null) return null
        return Triple(v, from, to)
    }
}

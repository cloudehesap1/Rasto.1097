package com.rasto.assistant.tools

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import com.rasto.assistant.ai.local.TimeParser
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.data.MemoryFactEntity
import com.rasto.assistant.data.NoteEntity
import com.rasto.assistant.data.ReminderEntity
import com.rasto.assistant.service.ReminderReceiver
import com.rasto.assistant.tools.calc.Calculator
import com.rasto.assistant.tools.calc.UnitConverter
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TR = Locale("tr", "TR")
private fun hm(t: LocalDateTime) = t.format(DateTimeFormatter.ofPattern("HH:mm", TR))
private fun whenText(t: LocalDateTime): String {
    val today = LocalDateTime.now().toLocalDate()
    val day = when (t.toLocalDate()) {
        today -> "bugün"
        today.plusDays(1) -> "yarın"
        else -> t.format(DateTimeFormatter.ofPattern("d MMMM", TR))
    }
    return "$day ${hm(t)}"
}

class AlarmTool : Tool() {
    override val name = "alarm"
    override val description = "Saat uygulamasına alarm kurar. Ya hour+minute(+day) ya da in_minutes ver"
    override val params = listOf(
        Param("hour", ParamType.INT, "saat 0-23"),
        Param("minute", ParamType.INT, "dakika 0-59"),
        Param("day", ParamType.STRING, "today|tomorrow", false, listOf("today", "tomorrow")),
        Param("in_minutes", ParamType.INT, "şu andan kaç dakika sonra"),
        Param("label", ParamType.STRING, "alarm etiketi"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val now = LocalDateTime.now()
        val target: LocalDateTime = when {
            args.int("in_minutes") != null -> now.plusMinutes(args.int("in_minutes")!!.toLong())
            args.int("hour") != null -> {
                var t = now.withHour(args.int("hour")!!.coerceIn(0, 23)).withMinute((args.int("minute") ?: 0).coerceIn(0, 59)).withSecond(0)
                if (args.str("day") == "tomorrow") t = t.plusDays(1) else if (t.isBefore(now)) t = t.plusDays(1)
                t
            }
            else -> return ToolResult.ask("Alarmı saat kaça kurayım?", "hour", emptyList())
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, target.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, target.minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            putExtra(AlarmClock.EXTRA_MESSAGE, args.str("label") ?: "RASTO")
        }
        val o = ActivityLauncher.launch(ctx.app, intent, "Alarm: ${hm(target)}", verify = false)
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("Telefonda alarm kurabilecek bir saat uygulaması bulunamadı.")
        if (o == ActivityLauncher.Outcome.NOTIFIED || o == ActivityLauncher.Outcome.BLOCKED) return ToolResult.ok("Alarmı ${whenText(target)} için hazırladım ama arka planda saat uygulamasını açma izni olmadığı için bildirime dokunarak onaylaman gerekiyor.")
        // Saat uygulaması alarmı "bir sonraki" o saate kurar; 24 saatten uzak tarih için uyar
        val warn = if (target.isAfter(now.plusHours(24))) " Not: saat uygulaması alarmı bu saatin ilk gelişine kurar." else ""
        return ToolResult.ok("Alarmı ${whenText(target)} için kurdum.$warn")
    }
}

class TimerTool : Tool() {
    override val name = "timer"
    override val description = "Geri sayım zamanlayıcısı kurar"
    override val params = listOf(Param("seconds", ParamType.INT, "süre (saniye)", true), Param("label", ParamType.STRING, "etiket"))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val s = args.int("seconds") ?: return ToolResult.ask("Kaç dakikalık zamanlayıcı kurayım?", "seconds", emptyList())
        if (s <= 0 || s > 86400) return ToolResult.fail("Zamanlayıcı 1 saniye ile 24 saat arasında olmalı.")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, s)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            putExtra(AlarmClock.EXTRA_MESSAGE, args.str("label") ?: "RASTO")
        }
        val o = ActivityLauncher.launch(ctx.app, intent, "Zamanlayıcı", verify = false)
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("Zamanlayıcıyı destekleyen bir saat uygulaması bulunamadı.")
        val txt = if (s >= 60) "${s / 60} dakika${if (s % 60 > 0) " ${s % 60} saniye" else ""}" else "$s saniye"
        return launchedResult(o, "$txt zamanlayıcı kurdum.")
    }
}

object ReminderScheduler {
    fun schedule(context: Context, r: ReminderEntity) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context, r.id.toInt(),
            Intent(context, ReminderReceiver::class.java).putExtra(ReminderReceiver.EXTRA_ID, r.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAt, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAt, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAt, pi)
        }
    }

    fun cancel(context: Context, id: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context, id.toInt(), Intent(context, ReminderReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        ) ?: return
        am.cancel(pi)
    }

    fun exactAllowed(context: Context): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }
}

class ReminderTool : Tool() {
    override val name = "reminder"
    override val description = "Belirli zamanda bildirim ve sesli hatırlatma kurar (in_minutes veya hour/minute/day)"
    override val params = listOf(
        Param("text", ParamType.STRING, "neyi hatırlatayım", true),
        Param("in_minutes", ParamType.INT, "kaç dakika sonra"),
        Param("hour", ParamType.INT, "saat"),
        Param("minute", ParamType.INT, "dakika"),
        Param("day", ParamType.STRING, "today|tomorrow", false, listOf("today", "tomorrow")),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val text = args.str("text") ?: return ToolResult.ask("Neyi hatırlatayım?", "text", emptyList())
        val now = LocalDateTime.now()
        val t = when {
            args.int("in_minutes") != null -> now.plusMinutes(args.int("in_minutes")!!.toLong())
            args.int("hour") != null -> {
                var x = now.withHour(args.int("hour")!!.coerceIn(0, 23)).withMinute((args.int("minute") ?: 0).coerceIn(0, 59)).withSecond(0)
                if (args.str("day") == "tomorrow") x = x.plusDays(1) else if (x.isBefore(now)) x = x.plusDays(1)
                x
            }
            else -> TimeParser.parse(text)?.resolve(now) ?: return ToolResult.ask("Ne zaman hatırlatayım?", "in_minutes", emptyList())
        }
        val millis = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = ctx.c.db.reminders().insert(ReminderEntity(text = text.replaceFirstChar { it.uppercase() }, triggerAt = millis))
        ReminderScheduler.schedule(ctx.app, ReminderEntity(id = id, text = text, triggerAt = millis))
        val exactNote = if (!ReminderScheduler.exactAllowed(ctx.app)) " Tam zamanlı alarm izni olmadığı için birkaç dakika gecikebilir." else ""
        return ToolResult.ok("Tamam, ${whenText(t)} için \"$text\" hatırlatıcısı kurdum.$exactNote")
    }
}

class NotesTool : Tool() {
    override val name = "notes"
    override val description = "Not ekler, notları okur, siler"
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("add", "list", "delete_last", "clear")),
        Param("text", ParamType.STRING, "not metni"),
    )

    override fun needsConfirmation(args: ToolArgs) = args.str("action") == "clear"
    override fun confirmationPrompt(args: ToolArgs) = "Bütün notların silinecek. Emin misin?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val dao = ctx.c.db.notes()
        return when (args.str("action")) {
            "add" -> {
                val t = args.str("text") ?: return ToolResult.ask("Ne not alayım?", "text", emptyList())
                dao.insert(NoteEntity(text = t.replaceFirstChar { it.uppercase() }))
                ToolResult.ok("Not aldım: $t.")
            }
            "delete_last" -> {
                val n = dao.allOnce().firstOrNull() ?: return ToolResult.ok("Silinecek not yok.")
                dao.delete(n); ToolResult.ok("Son notu sildim: ${n.text}.")
            }
            "clear" -> { dao.clear(); ToolResult.ok("Bütün notları sildim.") }
            else -> {
                val list = dao.allOnce()
                if (list.isEmpty()) ToolResult.ok("Kayıtlı notun yok.", info = true)
                else ToolResult.ok("${list.size} notun var. " + list.take(5).mapIndexed { i, n -> "${i + 1}: ${n.text}" }.joinToString(". ") + ".", info = true)
            }
        }
    }
}

class MemoryTool : Tool() {
    override val name = "memory"
    override val description = "Kullanıcının söylediği kişisel bilgileri hatırlar/listeler/unutur. Takma ad için text='annem = Rehberdeki İsim' ve category=takma_ad"
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("remember", "list", "recall", "forget", "forget_all")),
        Param("text", ParamType.STRING, "bilgi ya da aranacak kelime"),
        Param("category", ParamType.STRING, "tür", false, listOf("tercih", "kişi", "genel", "takma_ad")),
    )

    override fun needsConfirmation(args: ToolArgs) = args.str("action") == "forget_all"
    override fun confirmationPrompt(args: ToolArgs) = "Hafızamdaki her şeyi sileyim mi? Bu geri alınamaz."

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val dao = ctx.c.db.memory()
        if (!ctx.c.settings.state.value.memoryEnabled && args.str("action") == "remember") {
            return ToolResult.fail("Kişisel hafıza Gizlilik ayarlarından kapatılmış, bu yüzden kaydetmedim.")
        }
        return when (args.str("action")) {
            "remember" -> {
                var t = args.str("text") ?: return ToolResult.ask("Neyi hatırlayayım?", "text", emptyList())
                if (t == "__previous__") t = ctx.previousUserText ?: return ToolResult.ask("Neyi hatırlamamı istersin?", "text", emptyList())
                val cat = args.str("category") ?: when {
                    t.contains("=") -> "takma_ad"
                    Regex("(sev|tercih|hoşlan|favori|dinle)").containsMatchIn(TurkishText.lower(t)) -> "tercih"
                    else -> "genel"
                }
                dao.insert(MemoryFactEntity(text = t.trim().replaceFirstChar { it.uppercase() }, category = cat))
                ToolResult.ok("Aklımda tutacağım: $t.")
            }
            "forget_all" -> { dao.clear(); ToolResult.ok("Hafızamdaki bütün kişisel bilgileri sildim.") }
            "forget" -> {
                val q = TurkishText.lower(args.str("text") ?: return ToolResult.ask("Neyi unutayım?", "text", emptyList()))
                val words = q.split(' ').filter { it.length >= 3 }
                val hits = dao.allOnce().filter { f -> val l = TurkishText.lower(f.text); words.any { l.contains(it.take(5)) } }
                if (hits.isEmpty()) return ToolResult.ok("Bununla ilgili kayıtlı bir bilgi bulamadım.")
                hits.forEach { dao.delete(it) }
                ToolResult.ok("${hits.size} kaydı sildim.")
            }
            else -> {
                val all = dao.allOnce().filter { it.category != "görev" }
                val q = args.str("text")
                if (q.isNullOrBlank() || args.str("action") == "list") {
                    return if (all.isEmpty()) ToolResult.ok("Hafızamda kayıtlı bilgi yok.", info = true)
                    else ToolResult.ok("Hatırladıklarım: " + all.take(8).joinToString(". ") { secondPerson(it.text) } + ".", info = true)
                }
                val kw = WebSnippets.keywords(q)
                val scored = all.map { f -> f to kw.count { k -> TurkishText.asciiFold(TurkishText.lower(f.text)).contains(k.take(4)) } }
                    .filter { it.second > 0 }.sortedByDescending { it.second }
                if (scored.isEmpty()) ToolResult.ok("Bununla ilgili bana söylediğin bir şey hafızamda yok. İstersen şimdi söyle, aklımda tutayım.", info = true)
                else ToolResult.ok("Evet, hatırlıyorum: " + scored.take(3).joinToString(". ") { secondPerson(it.first.text) } + ".", info = true)
            }
        }
    }

    /** "Benim sevdiğim müzik…" → "Senin sevdiğin müzik…" */
    private fun secondPerson(t: String): String {
        var x = " $t "
        listOf(
            " benim " to " senin ", " Benim " to " Senin ", " bana " to " sana ", " beni " to " seni ",
            "sevdiğim " to "sevdiğin ", "doğum günüm" to "doğum günün", " adım " to " adın ", " annem" to " annen", " babam" to " baban",
            " eşim" to " eşin", " kardeşim" to " kardeşin", " işim" to " işin", " evim" to " evin", " arabam" to " araban",
        ).forEach { (a, b) -> x = x.replace(a, b) }
        return x.trim()
    }
}

class CalculatorTool : Tool() {
    override val name = "calculator"
    override val description = "Matematik işlemi hesaplar (+ - * / ^ sqrt, yüzde)"
    override val params = listOf(Param("expression", ParamType.STRING, "ifade, ör. (12+3)*4 veya sözlü", true))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val raw = args.str("expression") ?: return ToolResult.ask("Neyi hesaplayayım?", "expression", emptyList())
        val expr = if (Regex("^[0-9.+\\-*/^() sqrt]+$").matches(raw)) raw else Calculator.toExpression(raw)
        return try {
            val v = Calculator.evaluate(expr)
            ToolResult.ok("Sonuç ${Calculator.format(v)}.", data = "$expr = ${Calculator.format(v)}", info = true)
        } catch (e: Exception) {
            ToolResult.fail("Bu işlemi hesaplayamadım: ${e.message}")
        }
    }
}

class UnitConvertTool : Tool() {
    override val name = "unit_convert"
    override val description = "Birim dönüştürür (uzunluk, ağırlık, hacim, sıcaklık, hız, alan, veri, zaman)"
    override val params = listOf(
        Param("value", ParamType.NUMBER, "değer", true),
        Param("from", ParamType.STRING, "kaynak birim", true),
        Param("to", ParamType.STRING, "hedef birim", true),
    )
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val r = UnitConverter.convert(args.num("value") ?: 1.0, args.str("from") ?: "", args.str("to") ?: "")
            ?: return ToolResult.fail("Bu birimleri birbirine çeviremiyorum.")
        return ToolResult.ok("${Calculator.format(r.value)} ${r.from}, ${Calculator.format(r.output)} ${r.to} eder.", info = true)
    }
}

class AssistantControlTool : Tool() {
    override val name = "assistant_control"
    override val description = "RASTO'nun kendisini kontrol eder: konuşmayı durdur, dinlemeyi kapat, son cevabı tekrarla"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("stop_speaking", "disable", "repeat")))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult = when (args.str("action")) {
        "disable" -> { ctx.c.controller.requestDisable(); ToolResult.ok("Dinlemeyi kapatıyorum. Tekrar açmak için hızlı ayarlardaki RASTO kutucuğuna dokun.") }
        "repeat" -> ToolResult.ok(ctx.c.controller.lastSpokenReply().ifBlank { "Henüz söylediğim bir şey yok." })
        else -> { ctx.c.controller.stopSpeaking(); ToolResult.ok("") }
    }
}

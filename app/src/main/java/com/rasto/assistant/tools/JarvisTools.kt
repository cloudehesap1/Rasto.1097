package com.rasto.assistant.tools

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.app.Notification
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.rasto.assistant.access.RastoAccessibilityService
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.Net
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.data.MemoryFactEntity
import com.rasto.assistant.service.RastoNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TRL = Locale("tr", "TR")
private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
private fun hhmm(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime().format(DateTimeFormatter.ofPattern("HH:mm", TRL))
private fun dayLabel(d: LocalDate): String = when (d) {
    LocalDate.now() -> "bugün"
    LocalDate.now().plusDays(1) -> "yarın"
    else -> d.format(DateTimeFormatter.ofPattern("d MMMM EEEE", TRL))
}

/** Yapılacaklar listesi (görev hafızası). */
class TodoTool : Tool() {
    override val name = "todo"
    override val description = "Yapılacaklar listesi: add (ekle), list (oku), done (tamamlandı/sil), clear"
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("add", "list", "done", "clear")),
        Param("text", ParamType.STRING, "görev"),
    )
    override fun needsConfirmation(args: ToolArgs) = args.str("action") == "clear"
    override fun confirmationPrompt(args: ToolArgs) = "Bütün yapılacaklar listesi silinsin mi?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val dao = ctx.c.db.memory()
        val todos = dao.allOnce().filter { it.category == "görev" }
        return when (args.str("action")) {
            "add" -> {
                val t = args.str("text") ?: return ToolResult.ask("Listeye ne ekleyeyim?", "text", emptyList())
                dao.insert(MemoryFactEntity(text = t.replaceFirstChar { it.uppercase() }, category = "görev"))
                ToolResult.ok("Yapılacaklar listene ekledim: $t.")
            }
            "done" -> {
                val q = args.str("text")
                val hit = if (q == null) todos.lastOrNull() else {
                    val kw = WebSnippets.keywords(q)
                    todos.maxByOrNull { f -> val t = TurkishText.asciiFold(TurkishText.lower(f.text)); kw.count { t.contains(it) } }
                        ?.takeIf { f -> val t = TurkishText.asciiFold(TurkishText.lower(f.text)); kw.any { t.contains(it) } }
                } ?: return ToolResult.fail("Listede böyle bir görev bulamadım.")
                dao.delete(hit)
                ToolResult.ok("\"${hit.text}\" görevini tamamlandı olarak listeden çıkardım.")
            }
            "clear" -> { todos.forEach { dao.delete(it) }; ToolResult.ok("Yapılacaklar listesini temizledim.") }
            else -> if (todos.isEmpty()) ToolResult.ok("Yapılacaklar listen boş.", info = true)
            else ToolResult.ok("${todos.size} işin var: " + todos.reversed().mapIndexed { i, f -> "${i + 1}) ${f.text}" }.joinToString(", ") + ".", info = true)
        }
    }
}

/** "Bugün / yarın neler var?": hatırlatıcılar, yapılacaklar, takvim ve sıradaki alarm. */
class AgendaTool : Tool() {
    override val name = "agenda"
    override val description = "Bugün/yarın planı: hatırlatıcılar, takvim etkinlikleri, yapılacaklar, sıradaki alarm"
    override val params = listOf(Param("day", ParamType.STRING, "gün", false, listOf("today", "tomorrow", "next_alarm")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val am = ctx.app.getSystemService(AlarmManager::class.java)
        val next = am?.nextAlarmClock
        val alarmText = if (next != null) {
            val t = Instant.ofEpochMilli(next.triggerTime).atZone(ZoneId.systemDefault()).toLocalDateTime()
            "Sıradaki alarmın ${dayLabel(t.toLocalDate())} saat ${t.format(DateTimeFormatter.ofPattern("HH:mm"))}."
        } else "Kurulu bir alarm görünmüyor."
        if (args.str("day") == "next_alarm") return ToolResult.ok(alarmText, info = true)

        val day = if (args.str("day") == "tomorrow") LocalDate.now().plusDays(1) else LocalDate.now()
        val zone = ZoneId.systemDefault()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val parts = ArrayList<String>()

        val rem = ctx.c.db.reminders().pending(System.currentTimeMillis()).filter { it.triggerAt in start until end }
        if (rem.isNotEmpty()) parts.add("Hatırlatıcılar: " + rem.joinToString(", ") { "${hhmm(it.triggerAt)} ${it.text}" })

        if (ctx.app.granted(Manifest.permission.READ_CALENDAR)) {
            val events = ArrayList<String>()
            try {
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                    android.content.ContentUris.appendId(it, start); android.content.ContentUris.appendId(it, end)
                }.build()
                ctx.app.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                    while (c.moveToNext() && events.size < 8) {
                        val title = c.getString(0) ?: continue
                        events.add(if (c.getInt(2) == 1) "$title (tüm gün)" else "${hhmm(c.getLong(1))} $title")
                    }
                }
            } catch (_: Exception) { }
            if (events.isNotEmpty()) parts.add("Takvim: " + events.joinToString(", "))
        }

        val todos = ctx.c.db.memory().allOnce().filter { it.category == "görev" }
        if (todos.isNotEmpty()) parts.add("Yapılacaklar: " + todos.reversed().take(5).joinToString(", ") { it.text })

        val head = if (parts.isEmpty()) "${dayLabel(day).replaceFirstChar { it.uppercase() }} için kayıtlı bir planın yok." else "${dayLabel(day).replaceFirstChar { it.uppercase() }} için: " + parts.joinToString(". ") + "."
        return ToolResult.ok("$head $alarmText", info = true)
    }
}

/** SMS gönderme (her zaman onaylı). */
class SmsTool : Tool() {
    override val name = "sms_send"
    override val description = "Bir kişiye SMS gönderir (onay alınır)"
    override val params = listOf(Param("contact", ParamType.STRING, "alıcı", true), Param("message", ParamType.STRING, "mesaj", true))
    override fun needsConfirmation(args: ToolArgs) = !args.str("contact").isNullOrBlank() && !args.str("message").isNullOrBlank()
    override fun confirmationPrompt(args: ToolArgs) = "${args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } }} kişisine SMS olarak \"${args.str("message")}\" göndereyim mi?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact") ?: return ToolResult.ask("Kime SMS göndereyim?", "contact", emptyList())
        val msg = args.str("message") ?: return ToolResult.ask("Ne yazayım?", "message", emptyList())
        if (!ctx.app.granted(Manifest.permission.READ_CONTACTS)) return ToolResult.fail("Rehbere erişim izni gerekiyor.")
        val (one, many) = ContactMatcher.resolve(who, Contacts.load(ctx.app), loadAliases(ctx))
        val c = one ?: return if (many.isEmpty()) ToolResult.fail("Rehberde \"$who\" bulunamadı.")
        else ToolResult.ask("Hangisi: ${many.joinToString(", ") { it.name }}?", "contact", many.map { it.name })
        if (!ctx.app.granted(Manifest.permission.SEND_SMS)) {
            val i = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:${Contacts.normalizeNumber(c.number)}")).putExtra("sms_body", msg)
            val pkg = android.provider.Telephony.Sms.getDefaultSmsPackage(ctx.app)
            if (pkg != null) i.setPackage(pkg)
            val o = ActivityLauncher.launch(ctx.app, i, "SMS hazır")
            // Erişilebilirlik açıksa gönder tuşuna ROZA basar ve mesajın gittiğini ekranda doğrular
            if (o == ActivityLauncher.Outcome.OPENED && pkg != null && com.rasto.assistant.access.RastoAccessibilityService.instance != null) {
                return when (com.rasto.assistant.access.MessengerSender.pressComposerSend(ctx.app, pkg, msg)) {
                    com.rasto.assistant.access.MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim. ${c.name} kişisine SMS ile \"$msg\" yazdım.")
                    com.rasto.assistant.access.MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli olduğu için SMS'i gönderemedim; kilidi açıp gönder tuşuna dokun.").copy(needsUserTap = true)
                    com.rasto.assistant.access.MessengerSender.Result.NOT_VERIFIED -> ToolResult.ok("SMS uygulamasında gönder'e bastım ama gittiğini doğrulayamadım; bir bakar mısın?")
                    else -> ToolResult.ok("${c.name} için SMS'i hazırladım ama gönder tuşunu bulamadım; gönder'e dokun.").copy(needsUserTap = true)
                }
            }
            val r = launchedResult(o, "Mesaj uygulamasında ${c.name} için SMS'i hazırladım, gönder tuşuna dokun.")
            return if (r.ok) r.copy(needsUserTap = true) else r
        }
        return try {
            @Suppress("DEPRECATION")
            val sm = if (Build.VERSION.SDK_INT >= 31) ctx.app.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
            val parts = sm.divideMessage(msg)
            sm.sendMultipartTextMessage(Contacts.normalizeNumber(c.number), null, parts, null, null)
            ToolResult.ok("${c.name} kişisine SMS gönderildi.")
        } catch (e: Exception) { ToolResult.fail("SMS gönderilemedi: ${e.message}") }
    }
}

/** Takvime etkinlik ekleme. */
class CalendarTool : Tool() {
    override val name = "calendar_add"
    override val description = "Takvime etkinlik ekler (title, hour, minute, day=today|tomorrow ya da in_minutes; süre dakika)"
    override val params = listOf(
        Param("title", ParamType.STRING, "başlık", true),
        Param("hour", ParamType.INT, "saat"), Param("minute", ParamType.INT, "dakika"),
        Param("day", ParamType.STRING, "gün", false, listOf("today", "tomorrow")),
        Param("in_minutes", ParamType.INT, "kaç dakika sonra"),
        Param("duration", ParamType.INT, "süre (dakika)"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val title = args.str("title") ?: return ToolResult.ask("Etkinliğin adı ne olsun?", "title", emptyList())
        val now = LocalDateTime.now()
        val startT = when {
            args.int("in_minutes") != null -> now.plusMinutes(args.int("in_minutes")!!.toLong())
            args.int("hour") != null -> {
                var t = now.withHour(args.int("hour")!!.coerceIn(0, 23)).withMinute((args.int("minute") ?: 0).coerceIn(0, 59)).withSecond(0)
                if (args.str("day") == "tomorrow") t = t.plusDays(1) else if (t.isBefore(now)) t = t.plusDays(1)
                t
            }
            else -> return ToolResult.ask("\"$title\" saat kaçta olsun?", "hour", emptyList())
        }
        val zone = ZoneId.systemDefault()
        val begin = startT.atZone(zone).toInstant().toEpochMilli()
        val end = begin + (args.int("duration") ?: 60) * 60_000L
        val whenTxt = "${dayLabel(startT.toLocalDate())} ${startT.format(DateTimeFormatter.ofPattern("HH:mm"))}"
        if (ctx.app.granted(Manifest.permission.WRITE_CALENDAR) && ctx.app.granted(Manifest.permission.READ_CALENDAR)) {
            try {
                var calId = -1L
                ctx.app.contentResolver.query(
                    CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val writable = c.getInt(2) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                        if (!writable) continue
                        if (calId < 0 || c.getInt(1) == 1) calId = c.getLong(0)
                    }
                }
                if (calId >= 0) {
                    val v = ContentValues().apply {
                        put(CalendarContract.Events.CALENDAR_ID, calId); put(CalendarContract.Events.TITLE, title.replaceFirstChar { it.uppercase() })
                        put(CalendarContract.Events.DTSTART, begin); put(CalendarContract.Events.DTEND, end)
                        put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                    }
                    ctx.app.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
                    return ToolResult.ok("Takvimine $whenTxt için \"$title\" etkinliğini ekledim.")
                }
            } catch (_: Exception) { }
        }
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
        val o = ActivityLauncher.launch(ctx.app, i, "Takvim: $title")
        return launchedResult(o, "Takvim izni olmadığı için $whenTxt \"$title\" etkinliğini takvim uygulamasında hazırladım, kaydet tuşuna basman yeterli.")
    }
}

/** Bütün bildirimleri okuma, özetleme ve temizleme. */
class NotificationsTool : Tool() {
    override val name = "notifications"
    override val description = "Bildirim panelindeki bildirimleri okur (read), özetler (summary) ya da temizler (clear, onaylı)"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", false, listOf("read", "summary", "clear")))
    override fun needsConfirmation(args: ToolArgs) = args.str("action") == "clear"
    override fun confirmationPrompt(args: ToolArgs) = "Bütün bildirimleri temizleyeyim mi?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val inst = RastoNotificationListener.instance
            ?: return ToolResult.fail("Bildirimleri okuyabilmem için Bildirim erişimi izni gerekiyor (Ayarlar > İzin yönetimi).")
        if (args.str("action") == "clear") {
            inst.cancelAllNotifications()
            return ToolResult.ok("Temizlenebilen bütün bildirimleri temizledim.")
        }
        val pm = ctx.app.packageManager
        val list = try { inst.activeNotifications?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        val items = list.filter { sbn ->
            val n = sbn.notification
            sbn.packageName != ctx.app.packageName && n.flags and Notification.FLAG_ONGOING_EVENT == 0 &&
                n.flags and Notification.FLAG_GROUP_SUMMARY == 0 && n.extras?.getCharSequence(Notification.EXTRA_TITLE) != null
        }.sortedByDescending { it.postTime }
        if (items.isEmpty()) return ToolResult.ok("Bildirim panelinde okunmamış bildirim yok.", info = true)
        fun label(p: String) = try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { p }
        val byApp = items.groupBy { label(it.packageName) }
        val head = "${items.size} bildirimin var: " + byApp.entries.joinToString(", ") { "${it.key} ${it.value.size}" } + "."
        val details = items.take(6).joinToString(" ") { sbn ->
            val e = sbn.notification.extras
            "${label(sbn.packageName)}: ${e.getCharSequence(Notification.EXTRA_TITLE)}${e.getCharSequence(Notification.EXTRA_TEXT)?.let { " – ${it.toString().take(120)}" } ?: ""}."
        }
        if (args.str("action") == "summary") {
            ctx.c.answerLlm()?.let { llm ->
                try {
                    val s = llm.complete("Bildirimleri Türkçe, en fazla 3 cümleyle özetle; önemli olanları öne al.", listOf("user" to details.take(1500))).trim()
                    if (s.isNotBlank() && (!llm.onDevice || s.length > 20)) return ToolResult.ok("$head $s", data = details, info = true)
                } catch (_: Exception) { }
            }
        }
        return ToolResult.ok("$head $details", data = details, info = true)
    }
}

/** Ekran eylemleri: geri, ana ekran, son uygulamalar, önceki uygulama, bildirim paneli, kilitle, ekran görüntüsü. */
class ScreenActionTool : Tool() {
    override val name = "screen_action"
    override val description = "Telefonu gezinme: back, home, recents, previous_app, notifications, quick_settings, lock, screenshot (erişilebilirlik izni gerekir)"
    override val params = listOf(Param("action", ParamType.STRING, "eylem", true, listOf("back", "home", "recents", "previous_app", "notifications", "quick_settings", "lock", "screenshot")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val svc = RastoAccessibilityService.instance
            ?: return ToolResult.fail("Bunun için ROZA'nın erişilebilirlik iznini açman gerekiyor (Ayarlar > İzin yönetimi).")
        val a = args.str("action") ?: "home"
        val ok = when (a) {
            "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "previous_app" -> {
                val r = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                delay(350)
                r && svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            }
            "notifications" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> Build.VERSION.SDK_INT >= 28 && svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            "screenshot" -> Build.VERSION.SDK_INT >= 28 && svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            else -> false
        }
        if (!ok) return ToolResult.fail("Bu ekran eylemi telefonunda yapılamadı.")
        return ToolResult.ok(
            when (a) {
                "back" -> "Geri gittim."; "home" -> "Ana ekrana döndüm."; "recents" -> "Son uygulamaları açtım."
                "previous_app" -> "Önceki uygulamaya geçtim."; "notifications" -> "Bildirim panelini açtım."; "quick_settings" -> "Hızlı ayarları açtım."
                "lock" -> "Ekranı kilitledim."; else -> "Ekran görüntüsü aldım."
            }
        )
    }
}

/** Bir web sayfasını özetler (link söylenir ya da panodan alınır). */
class WebPageTool : Tool() {
    override val name = "web_page"
    override val description = "Verilen bağlantıdaki web sayfasını okuyup özetler. url verilmezse panodaki bağlantı kullanılır"
    override val params = listOf(Param("url", ParamType.STRING, "sayfa adresi"))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        var url = args.str("url")
        if (url == null) {
            url = withContext(Dispatchers.Main) {
                try {
                    val cm = ctx.app.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx.app)?.toString()
                } catch (_: Exception) { null }
            }?.let { Regex("https?://\\S+").find(it)?.value }
        }
        if (url == null) return ToolResult.ask("Özetleyeceğim sayfanın bağlantısını panoya kopyalayıp tekrar söyler misin?", "url", emptyList())
        if (!Net.isOnline(ctx.app)) return ToolResult.fail("Sayfayı okumak için internet gerekiyor.")
        val html = try { Net.get(url, timeoutMs = 15000) } catch (e: Exception) { return ToolResult.fail("Sayfa açılamadı.") }
        val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)?.let { WebSnippets.clean(it) } ?: url
        val paras = Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).findAll(html).map { WebSnippets.clean(it.groupValues[1]) }.filter { it.length > 60 }.toList()
        val text = paras.joinToString(" ").take(3000)
        if (text.isBlank()) return ToolResult.fail("Sayfada okunabilir bir metin bulamadım.")
        ctx.c.answerLlm()?.let { llm ->
            try {
                val s = llm.complete("Web sayfasını Türkçe, en fazla 4 cümleyle özetle.", listOf("user" to "Başlık: $title\n\n${text.take(if (llm.onDevice) 1400 else 3000)}")).trim()
                if (s.length > 20) return ToolResult(true, "\"$title\" sayfasının özeti: $s", text, listOf(Source(title.take(90), url)), informational = false)
            } catch (_: Exception) { }
        }
        val first = text.split(Regex("(?<=[.!?])\\s+")).take(3).joinToString(" ")
        return ToolResult(true, "\"$title\" sayfası: $first", text, listOf(Source(title.take(90), url)), informational = false)
    }
}

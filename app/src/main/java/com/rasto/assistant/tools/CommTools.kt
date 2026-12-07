package com.rasto.assistant.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.whatsapp.WhatsAppStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

object Contacts {
    fun load(context: Context): List<ContactMatcher.Candidate> {
        if (!context.has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = ArrayList<ContactMatcher.Candidate>()
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.STARRED,
            ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
        )
        try {
            context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val name = cur.getString(1) ?: continue
                    val num = cur.getString(2) ?: continue
                    out.add(ContactMatcher.Candidate(cur.getString(0) ?: "", name, num, cur.getInt(3) == 1, if (cur.getInt(5) == 1) 5 else cur.getInt(4)))
                }
            }
        } catch (_: Exception) { }
        // Aynı kişinin aynı numarasını tekilleştir; birincil numara öne
        return out.sortedByDescending { it.timesContacted }.distinctBy { it.name + normalizeNumber(it.number) }
    }

    fun normalizeNumber(n: String): String = n.filter { it.isDigit() || it == '+' }

    /** WhatsApp için uluslararası biçim: 0532... -> 90532... */
    fun waNumber(n: String): String {
        var d = n.filter { it.isDigit() }
        if (n.trim().startsWith("+")) return d
        if (d.startsWith("00")) d = d.drop(2)
        else if (d.startsWith("0") && d.length == 11) d = "90" + d.drop(1)
        else if (d.length == 10 && d.startsWith("5")) d = "90$d"
        return d
    }

    fun speakNumber(n: String): String = normalizeNumber(n).chunked(3).joinToString(" ")
}

/** Hafızadaki "takma ad" kayıtları: "annem = Fatma Yılmaz" */
suspend fun loadAliases(ctx: ToolContext): Map<String, String> =
    ctx.c.db.memory().allOnce().filter { it.category == "takma_ad" && it.text.contains("=") }.associate {
        val (a, b) = it.text.split("=", limit = 2)
        TurkishText.asciiFold(TurkishText.normalize(a.trim())) to b.trim()
    }

internal suspend fun resolveContact(ctx: ToolContext, query: String, argName: String): Pair<ContactMatcher.Candidate?, ToolResult?> {
    if (!ctx.app.has(Manifest.permission.READ_CONTACTS)) {
        return null to ToolResult.fail("Rehberine erişmem için Kişiler izni gerekiyor. ROZA'nın İzinler ekranından verebilirsin.")
    }
    val list = Contacts.load(ctx.app)
    val (one, many) = ContactMatcher.resolve(query, list, loadAliases(ctx))
    if (one != null) return one to null
    if (many.isEmpty()) return null to ToolResult.fail("Rehberinde \"$query\" ile eşleşen birini bulamadım. Hafızama 'annem eşittir rehberdeki isim' gibi bir takma ad da ekleyebilirsin.")
    val names = many.map { it.name }
    return null to ToolResult.ask("Hangisini kastettin: ${names.joinToString(", ") { it }}?", argName, names)
}

class PhoneCallTool : Tool() {
    override val name = "phone_call"
    override val description = "Rehberdeki bir kişiyi veya numarayı arar"
    override val params = listOf(
        Param("contact", ParamType.STRING, "kişi adı (ekleriyle olabilir: annemi, Ayşe'yi)"),
        Param("number", ParamType.STRING, "doğrudan telefon numarası"),
    )

    @SuppressLint("MissingPermission")
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        var number = args.str("number")
        var display = number?.let { Contacts.speakNumber(it) } ?: ""
        if (number == null) {
            val q = args.str("contact") ?: return ToolResult.ask("Kimi arayayım?", "contact", emptyList())
            val (c, err) = resolveContact(ctx, q, "contact")
            if (err != null) return err
            number = c!!.number; display = c.name
            ctx.c.convo.lastContact = c.name
        }
        val uri = Uri.fromParts("tel", Contacts.normalizeNumber(number), null)
        if (ctx.app.has(Manifest.permission.CALL_PHONE)) {
            return try {
                val tm = ctx.app.getSystemService(TelecomManager::class.java)
                tm.placeCall(uri, Bundle())
                ToolResult.ok("$display aranıyor.")
            } catch (e: Exception) {
                val o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_DIAL, uri))
                launchedResult(o, "Doğrudan arama başlatılamadı; $display için arama ekranını hazırladım.")
            }
        }
        val o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_DIAL, uri))
        return launchedResult(o, "Arama izni olmadığı için $display numarasını tuşlama ekranına yazdım, aramak için yeşil tuşa bas.")
    }
}

class ContactLookupTool : Tool() {
    override val name = "contact_lookup"
    override val description = "Rehberde kişi bulur ve numarasını söyler"
    override val params = listOf(Param("name", ParamType.STRING, "kişi adı", true))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val q = args.str("name") ?: return ToolResult.ask("Kimi arayayım rehberde?", "name", emptyList())
        if (!ctx.app.has(Manifest.permission.READ_CONTACTS)) return ToolResult.fail("Rehbere erişmem için Kişiler izni gerekiyor.")
        val list = Contacts.load(ctx.app)
        val scored = ContactMatcher.score(q, list, loadAliases(ctx))
        if (scored.isEmpty()) return ToolResult.fail("Rehberinde \"$q\" bulunamadı.")
        val top = scored.first().score
        val matches = scored.filter { it.score >= top - 6 }.map { it.c }.take(4)
        ctx.c.convo.lastContact = matches.first().name
        val text = matches.joinToString(". ") { "${it.name}: ${Contacts.speakNumber(it.number)}" }
        return ToolResult.ok(if (matches.size == 1) "$text." else "${matches.size} kişi buldum. $text.", info = true)
    }
}

class CallLogTool : Tool() {
    override val name = "call_log"
    override val description = "Son aramaları (gelen, giden, cevapsız) söyler"
    override val params = listOf(Param("count", ParamType.INT, "kaç arama"))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        if (!ctx.app.has(Manifest.permission.READ_CALL_LOG)) return ToolResult.fail("Arama geçmişini görmem için Arama kaydı izni gerekiyor. İzinler ekranından verebilirsin.")
        val n = (args.int("count") ?: 3).coerceIn(1, 10)
        val items = ArrayList<String>()
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale("tr", "TR"))
        try {
            ctx.app.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                null, null, CallLog.Calls.DATE + " DESC"
            )?.use { c ->
                while (c.moveToNext() && items.size < n) {
                    val who = c.getString(0)?.takeIf { it.isNotBlank() } ?: Contacts.speakNumber(c.getString(1) ?: "bilinmeyen")
                    val type = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "gelen"; CallLog.Calls.OUTGOING_TYPE -> "giden"
                        CallLog.Calls.MISSED_TYPE -> "cevapsız"; CallLog.Calls.REJECTED_TYPE -> "reddedilen"; else -> "arama"
                    }
                    if (items.isEmpty()) ctx.c.convo.lastContact = who
                    items.add("$who, $type, ${fmt.format(Date(c.getLong(3)))}")
                }
            }
        } catch (e: Exception) { return ToolResult.fail("Arama geçmişi okunamadı.") }
        if (items.isEmpty()) return ToolResult.ok("Arama geçmişin boş.", info = true)
        return ToolResult.ok(if (n == 1) "Son arama: ${items[0]}." else "Son aramalar: ${items.joinToString("; ")}.", info = true)
    }
}

/** Yabancı dildeki mesajın Türkçesini ekler (ayarlardan kapatılabilir). */
private suspend fun foreignNote(ctx: ToolContext, text: String): String {
    if (!ctx.c.settings.state.value.autoTranslateMessages || text.isBlank() || !Translator.isForeign(text)) return ""
    val tr = Translator.translate(ctx, text, "tr") ?: return ""
    return " ${Translator.langName(Translator.detect(text))} mesajın Türkçesi: $tr."
}

class WhatsAppReadTool : Tool() {
    override val name = "whatsapp_read"
    override val description = "WhatsApp'a gelen son mesajları okur (sohbet listesi, bildirimler ve kayıtlı geçmiş). İsteğe bağlı kişi filtresi"
    override val params = listOf(
        Param("contact", ParamType.STRING, "kimden"),
        Param("count", ParamType.INT, "kaç mesaj/sohbet"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact")
        val n = (args.int("count") ?: 1).coerceIn(1, 10)

        // 1) En doğru kaynak: WhatsApp sohbet listesi (erişilebilirlik ile, sohbet açılmadan → mavi tik gitmez)
        if (com.rasto.assistant.access.RastoAccessibilityService.isEnabled(ctx.app)) {
            when (val r = com.rasto.assistant.access.WhatsAppScreenReader.read(ctx.app)) {
                is com.rasto.assistant.access.WhatsAppScreenReader.Result.Rows -> {
                    val rows = if (who != null) r.rows.filter { com.rasto.assistant.access.WhatsAppScreenReader.matches(it.name, who) } else r.rows
                    if (rows.isEmpty()) return ToolResult.ok("WhatsApp sohbet listende \"$who\" adında bir sohbet görünmüyor.", info = true)
                    val picked = if (who != null) rows.take(1) else rows.take(n)
                    ctx.c.convo.lastContact = picked.first().name
                    val parts = picked.map { row ->
                        val prev = row.preview.ifBlank { "(medya ya da boş mesaj)" }
                        val from = if (row.mine) "sen yazmışsın" else "yazmış"
                        val unread = if (row.unread > 0) " Okunmamış ${row.unread} mesaj var." else ""
                        "${row.name}${if (row.time.isNotBlank()) ", ${row.time}" else ""}: $from: $prev.${foreignNote(ctx, row.preview)}$unread"
                    }
                    return ToolResult.ok((if (who == null && n == 1) "Son sohbet: " else "") + parts.joinToString(" "), data = picked.joinToString("\n") { it.preview }, info = true)
                }
                is com.rasto.assistant.access.WhatsAppScreenReader.Result.Unavailable -> { /* diğer kaynaklara düş */ }
            }
        }

        // 2) Bildirimler + kayıtlı geçmiş
        if (WhatsAppStore.listenerEnabled(ctx.app) && !com.rasto.assistant.service.RastoNotificationListener.rescan()) {
            com.rasto.assistant.service.RastoNotificationListener.rebind(ctx.app)
            kotlinx.coroutines.delay(1500)
            com.rasto.assistant.service.RastoNotificationListener.rescan()
        }
        val msgs = WhatsAppStore.recent(who, n)
        if (msgs.isNotEmpty()) {
            ctx.c.convo.lastContact = msgs.first().sender
            val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr", "TR"))
            val text = msgs.map { m ->
                val group = if (m.group != null) "${m.group} grubunda " else ""
                "$group${m.sender}, saat ${fmt.format(java.util.Date(m.time))}: ${m.text}.${foreignNote(ctx, m.text)}"
            }.joinToString(" ")
            return ToolResult.ok(text, data = msgs.joinToString("\n") { it.text }, info = true)
        }
        val hint = when {
            !com.rasto.assistant.access.RastoAccessibilityService.isEnabled(ctx.app) ->
                " Okuduğun mesajları da okuyabilmem için Ayarlar > İzin yönetimi'nden 'WhatsApp okuyucu (erişilebilirlik)' iznini aç."
            (ctx.app.getSystemService(android.app.KeyguardManager::class.java))?.isKeyguardLocked == true ->
                " Ekran kilitliyken WhatsApp sohbet listesini okuyamıyorum; kilidi açınca tekrar sor."
            else -> ""
        }
        return ToolResult.ok(
            (if (who != null) "$who kişisinden kayıtlı bir WhatsApp mesajı bulamadım." else "Kayıtlı yeni bir WhatsApp mesajı bulamadım.") + hint,
            info = true
        )
    }
}

class WhatsAppSendTool : Tool() {
    companion object { @Volatile private var hintGiven = false }
    override val name = "whatsapp_send"
    override val description = "Bir kişiye WhatsApp mesajı gönderir (her zaman kullanıcı onayı alınır)"
    override val params = listOf(
        Param("contact", ParamType.STRING, "alıcı", true),
        Param("message", ParamType.STRING, "gönderilecek mesaj, düzgün yazılmış", true),
        Param("group", ParamType.BOOL, "alıcı bir WhatsApp grubu mu"),
    )

    // Kişi ve mesaj belli olunca onay sorulur; eksikse önce "Ne yazayım?" diye sorulur
    override fun needsConfirmation(args: ToolArgs) = !args.str("contact").isNullOrBlank() && !args.str("message").isNullOrBlank()
    override fun confirmationPrompt(args: ToolArgs): String {
        val who = args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } } ?: ""
        val target = if (args.bool("group") == true || who.lowercase(TurkishText.TR).endsWith("grubu")) "$who sohbetine" else "$who kişisine"
        return "$target \"${args.str("message")}\" mesajını göndereyim mi?"
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact") ?: return ToolResult.ask("Kime yazayım?", "contact", emptyList())
        val msg = args.str("message")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.ask("${TurkishText.stripName(who).replaceFirstChar { it.uppercase() }} kişisine ne yazayım?", "message", emptyList())
        // 1) Bildirimdeki "Yanıtla" eylemi (gerçek gönderim, uygulama açılmadan)
        val reply = WhatsAppStore.findReplyTarget(who)
        if (reply != null) {
            val sent = WhatsAppStore.sendReply(ctx.app, reply, msg)
            if (sent) return ToolResult.ok("Mesajı WhatsApp bildirimi üzerinden ${reply.title} sohbetine gönderdim.")
        }
        // 2) Grup (ya da rehberde olmayan bir sohbet): WhatsApp'ın paylaşım ekranından sohbeti bulup gönder
        val isGroup = args.bool("group") == true || Regex("(^| )(grubu|grup)$").containsMatchIn(TurkishText.normalize(who))
        if (isGroup) return sendViaPicker(ctx, who, msg, group = true)
        // 3) Rehberden numara bulup sohbeti hazır mesajla aç (gönder tuşuna kullanıcı basar)
        val (c, err) = resolveContact(ctx, who, "contact")
        if (err != null) {
            // Rehberde yok ama erişilebilirlik açıksa: WhatsApp'taki sohbet adıyla dene
            if (err.clarification == null && com.rasto.assistant.access.RastoAccessibilityService.instance != null) return sendViaPicker(ctx, who, msg, group = false)
            return err
        }
        val num = Contacts.waNumber(c!!.number)
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$num&text=${Uri.encode(msg)}")
        val pkgs = listOf("com.whatsapp", "com.whatsapp.w4b")
        val pkg = pkgs.firstOrNull { p -> try { ctx.app.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply { if (pkg != null) setPackage(pkg) }
        val o = ActivityLauncher.launch(ctx.app, intent, "WhatsApp mesajı hazır")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("WhatsApp yüklü görünmüyor.")
        // 3) Kullanıcı onayladı: erişilebilirlik servisi açıksa gönder tuşuna ROZA basar ve sonucu doğrular
        if (o == ActivityLauncher.Outcome.OPENED && pkg != null && com.rasto.assistant.access.RastoAccessibilityService.instance != null) {
            when (com.rasto.assistant.access.WhatsAppSender.pressSend(ctx.app, pkg, msg)) {
                com.rasto.assistant.access.WhatsAppSender.Result.SENT -> return ToolResult.ok("Gönderdim. ${c.name} kişisine WhatsApp'tan \"$msg\" yazdım.")
                com.rasto.assistant.access.WhatsAppSender.Result.LOCKED -> return ToolResult.ok("${c.name} sohbetini mesaj yazılmış halde açtım ama ekran kilitli olduğu için gönder tuşuna basamadım. Kilidi açıp gönder tuşuna dokun.")
                com.rasto.assistant.access.WhatsAppSender.Result.NOT_VERIFIED -> return ToolResult.ok("${c.name} sohbetinde gönder tuşuna bastım ama mesajın gittiğini doğrulayamadım. WhatsApp'a bir bakar mısın?")
                else -> return ToolResult.ok("${c.name} sohbetini mesaj yazılmış halde açtım ama gönder tuşunu bulamadım; göndermek için gönder tuşuna dokun.")
            }
        }
        // Erişilebilirlik ipucu oturumda yalnızca bir kez söylenir
        val hint = if (!com.rasto.assistant.access.RastoAccessibilityService.isEnabled(ctx.app) && !hintGiven) {
            hintGiven = true; " Gönder tuşuna benim basabilmem için erişilebilirlik izni gerekiyor (Ayarlar > Tanılama)."
        } else ""
        val r = launchedResult(o, "${c.name} sohbetini mesaj yazılmış halde açtım; gönder tuşuna dokun.$hint")
        return if (r.ok) r.copy(needsUserTap = true) else r
    }

    /** WhatsApp paylaşım ekranı: mesaj hazır gelir; erişilebilirlik açıksa ROZA sohbeti/grubu seçip gönderir ve sohbette doğrular. */
    private suspend fun sendViaPicker(ctx: ToolContext, who: String, msg: String, group: Boolean): ToolResult {
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b")
            .firstOrNull { p -> try { ctx.app.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
            ?: return ToolResult.fail("WhatsApp yüklü görünmüyor.")
        val name = TurkishText.stripName(who).replace(Regex("(^| )(grubu|grup)$"), "").trim().ifBlank { who }
        val shown = name.replaceFirstChar { it.uppercase(TurkishText.TR) } + if (group) " grubu" else ""
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, msg); setPackage(pkg) }
        val o = ActivityLauncher.launch(ctx.app, intent, "WhatsApp mesajı hazır")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("WhatsApp'ın paylaşım ekranı açılamadı.")
        if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "WhatsApp'ta mesaj hazır; $shown sohbetini seçip gönder'e dokun.")
        if (com.rasto.assistant.access.RastoAccessibilityService.instance == null)
            return ToolResult.ok("WhatsApp'ta mesajı hazırladım; $shown sohbetini seçip gönder'e dokun.").copy(needsUserTap = true)
        return when (com.rasto.assistant.access.MessengerSender.pickAndSend(ctx.app, pkg, name, msg)) {
            com.rasto.assistant.access.MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim. $shown sohbetine WhatsApp'tan \"$msg\" yazdım.")
            com.rasto.assistant.access.MessengerSender.Result.NOT_FOUND -> ToolResult.ok("WhatsApp'ta \"$shown\" adlı sohbeti bulamadım; mesaj hazır, sohbeti sen seçip gönder'e dokun. Gönderim doğrulanmadı.")
            com.rasto.assistant.access.MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli olduğu için gönderemedim; kilidi açınca sohbeti seçip gönder'e dokun.")
            else -> ToolResult.ok("$shown sohbetini seçip gönder'e bastım ama mesajın gittiğini doğrulayamadım; WhatsApp'a bir bakar mısın?")
        }
    }
}


/**
 * Telegram'dan yazılı mesaj: Telegram'ın paylaşım ekranını mesaj hazır halde açar; erişilebilirlik izni açıksa
 * kişiyi listeden seçip gönder'e basar ve pencerenin kapandığını doğrular. Her zaman önce kullanıcı onayı alınır.
 */
class TelegramSendTool : Tool() {
    override val name = "telegram_send"
    override val description = "Bir kişiye Telegram'dan yazılı mesaj gönderir (her zaman kullanıcı onayı alınır)"
    override val params = listOf(
        Param("contact", ParamType.STRING, "alıcı", true),
        Param("message", ParamType.STRING, "gönderilecek mesaj, düzgün yazılmış", true),
    )
    override fun needsConfirmation(args: ToolArgs) = !args.str("contact").isNullOrBlank() && !args.str("message").isNullOrBlank()
    override fun confirmationPrompt(args: ToolArgs) =
        "${args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } }} kişisine Telegram'dan \"${args.str("message")}\" mesajını göndereyim mi?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact") ?: return ToolResult.ask("Telegram'da kime yazayım?", "contact", emptyList())
        val shown = TurkishText.stripName(who).replaceFirstChar { it.uppercase() }
        val msg = args.str("message")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.ask("$shown kişisine Telegram'dan ne yazayım?", "message", emptyList())
        val pkg = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus")
            .firstOrNull { p -> try { ctx.app.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
            ?: return ToolResult.fail("Telegram yüklü görünmüyor.")
        // Telegram'daki ad çoğu zaman rehberdeki adla aynıdır; rehberde bulunursa o ad aranır
        val name = try {
            if (ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                ContactMatcher.resolve(who, Contacts.load(ctx.app), loadAliases(ctx)).first?.name ?: who
            else who
        } catch (_: Exception) { who }
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, msg); setPackage(pkg) }
        val o = ActivityLauncher.launch(ctx.app, intent, "Telegram mesajı hazır")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("Telegram'ın paylaşım ekranı açılamadı.")
        if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "Telegram'da mesaj hazır; $name sohbetini seçip gönder'e dokun.")
        if (com.rasto.assistant.access.RastoAccessibilityService.instance == null) {
            return ToolResult.ok("Telegram'da mesajı hazırladım; $name sohbetini seçip gönder'e dokun.").copy(needsUserTap = true)
        }
        val tName = TurkishText.stripName(name)
        return when (com.rasto.assistant.access.MessengerSender.telegramPickAndSend(ctx.app, pkg, tName)) {
            com.rasto.assistant.access.MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim. $name kişisine Telegram'dan \"$msg\" yazdım.")
            com.rasto.assistant.access.MessengerSender.Result.NOT_FOUND -> ToolResult.ok("Telegram'ın listesinde \"$tName\" adını göremedim; mesaj hazır, sohbeti sen seçip gönder'e dokun. Gönderim doğrulanmadı.")
            com.rasto.assistant.access.MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli olduğu için Telegram'da gönderemedim; kilidi açınca sohbeti seçip gönder'e dokun.")
            else -> ToolResult.ok("Telegram'da sohbeti seçip gönder'e bastım ama gönderildiğini doğrulayamadım; Telegram'a bir bakar mısın?")
        }
    }
}

/** Yazılı mesaj gönderilebilen uygulamalar (paylaşım ekranı üzerinden). */
object MessagingApps {
    data class App(val key: String, val label: String, val packages: List<String>)
    val ALL = listOf(
        App("instagram", "Instagram", listOf("com.instagram.android", "com.instagram.lite")),
        App("tiktok", "TikTok", listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go")),
        App("messenger", "Messenger", listOf("com.facebook.orca", "com.facebook.mlite")),
        App("signal", "Signal", listOf("org.thoughtcrime.securesms")),
        App("viber", "Viber", listOf("com.viber.voip")),
        App("discord", "Discord", listOf("com.discord")),
        App("snapchat", "Snapchat", listOf("com.snapchat.android")),
        App("line", "LINE", listOf("jp.naver.line.android")),
        App("x", "X", listOf("com.twitter.android")),
    )
    fun byKey(k: String?) = ALL.firstOrNull { it.key == k }
}

/**
 * Instagram, TikTok, Messenger, Signal, Viber, Discord, Snapchat… için yazılı mesaj:
 * uygulamanın paylaşım ekranı mesaj hazır açılır; erişilebilirlik açıksa ROZA kişiyi bulur (gerekirse arar),
 * gönder'e basar. Uygulama ekranda "Gönderildi" göstermezse başarı iddia edilmez.
 */
class AppMessageTool : Tool() {
    override val name = "app_message"
    override val description = "Instagram, TikTok, Messenger, Signal, Viber, Discord, Snapchat gibi bir uygulamadan bir kişiye yazılı mesaj gönderir (onay alınır)"
    override val params = listOf(
        Param("app", ParamType.STRING, "uygulama", true, MessagingApps.ALL.map { it.key }),
        Param("contact", ParamType.STRING, "alıcı (o uygulamadaki adı)", true),
        Param("message", ParamType.STRING, "gönderilecek mesaj", true),
    )
    override fun needsConfirmation(args: ToolArgs) = !args.str("contact").isNullOrBlank() && !args.str("message").isNullOrBlank()
    override fun confirmationPrompt(args: ToolArgs): String {
        val app = MessagingApps.byKey(args.str("app"))?.label ?: "uygulama"
        val who = args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } }
        return "$who kişisine $app üzerinden \"${args.str("message")}\" mesajını göndereyim mi?"
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val app = MessagingApps.byKey(args.str("app")) ?: return ToolResult.ask("Hangi uygulamadan göndereyim?", "app", MessagingApps.ALL.map { it.label })
        val who = args.str("contact") ?: return ToolResult.ask("${app.label}'da kime yazayım?", "contact", emptyList())
        val name = TurkishText.stripName(who)
        val shown = name.replaceFirstChar { it.uppercase(TurkishText.TR) }
        val msg = args.str("message")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.ask("$shown kişisine ${app.label}'dan ne yazayım?", "message", emptyList())
        val pm = ctx.app.packageManager
        val pkg = app.packages.firstOrNull { p -> try { pm.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
            ?: return ToolResult.fail("${app.label} yüklü görünmüyor.")
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, msg); setPackage(pkg) }
        @Suppress("DEPRECATION")
        val accepts = try { pm.queryIntentActivities(intent, 0).isNotEmpty() } catch (_: Exception) { false }
        if (!accepts) {
            // Uygulama yazı paylaşımını kabul etmiyor (ör. TikTok): mesajı panoya koy, uygulamayı aç; dürüstçe söyle
            try {
                ctx.app.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("ROZA mesajı", msg))
            } catch (_: Exception) { }
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) ActivityLauncher.launch(ctx.app, launch, app.label)
            return ToolResult.ok("${app.label} dışarıdan yazı gönderilmesine izin vermiyor, bu yüzden kendim gönderemiyorum. Mesajı panoya kopyaladım ve ${app.label}'u açtım; $shown sohbetine yapıştırıp gönderebilirsin.").copy(needsUserTap = true)
        }
        val o = ActivityLauncher.launch(ctx.app, intent, "${app.label} mesajı hazır")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("${app.label} paylaşım ekranı açılamadı.")
        if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "${app.label}'da mesaj hazır; $shown kişisini seçip gönder'e dokun.").let { if (it.ok) it.copy(needsUserTap = true) else it }
        if (com.rasto.assistant.access.RastoAccessibilityService.instance == null)
            return ToolResult.ok("${app.label}'da mesajı hazırladım; $shown kişisini seçip gönder'e dokun.").copy(needsUserTap = true)
        return when (com.rasto.assistant.access.MessengerSender.pickAndSend(ctx.app, pkg, name, null, closeMeansSent = false, markerOnly = true)) {
            com.rasto.assistant.access.MessengerSender.Result.SENT -> ToolResult.ok("Gönderdim. $shown kişisine ${app.label} üzerinden \"$msg\" yazdım.")
            com.rasto.assistant.access.MessengerSender.Result.NOT_FOUND -> ToolResult.ok("${app.label}'da \"$shown\" adını bulamadım; mesaj hazır, kişiyi sen seçip gönder'e dokun. Gönderim doğrulanmadı.").copy(needsUserTap = true)
            com.rasto.assistant.access.MessengerSender.Result.LOCKED -> ToolResult.ok("Ekran kilitli olduğu için gönderemedim; kilidi açınca kişiyi seçip gönder'e dokun.").copy(needsUserTap = true)
            else -> ToolResult.ok("${app.label}'da $shown kişisini seçip gönder'e bastım ama gönderildiğini ekranda göremedim; ${app.label}'a bir bakar mısın?")
        }
    }
}

/** Gelen WhatsApp mesajına cevap taslağı hazırlar; göndermeden önce mutlaka onay alınır. */
class WhatsAppDraftTool : Tool() {
    override val name = "whatsapp_draft"
    override val description = "Bir kişinin son WhatsApp mesajına cevap taslağı hazırlar (göndermez; kullanıcı 'gönder' deyince gönderilir)"
    override val params = listOf(Param("contact", ParamType.STRING, "kime", true), Param("hint", ParamType.STRING, "cevabın içeriği hakkında ipucu"))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact") ?: return ToolResult.ask("Kime cevap yazayım?", "contact", emptyList())
        if (WhatsAppStore.listenerEnabled(ctx.app)) com.rasto.assistant.service.RastoNotificationListener.rescan()
        var last = WhatsAppStore.recent(who, 1).firstOrNull()?.let { it.sender to it.text }
        if (last == null && com.rasto.assistant.access.RastoAccessibilityService.isEnabled(ctx.app)) {
            val r = com.rasto.assistant.access.WhatsAppScreenReader.read(ctx.app)
            if (r is com.rasto.assistant.access.WhatsAppScreenReader.Result.Rows) {
                r.rows.firstOrNull { com.rasto.assistant.access.WhatsAppScreenReader.matches(it.name, who) && !it.mine }?.let { last = it.name to it.preview }
            }
        }
        val (sender, text) = last ?: (who to "")
        ctx.c.convo.draftContact = sender
        val llm = ctx.c.answerLlm()
        if (llm != null && text.isNotBlank()) {
            try {
                val d = llm.complete(
                    "Kullanıcının ağzından, gelen WhatsApp mesajına kısa ve samimi bir Türkçe cevap taslağı yaz. Yalnızca cevap metnini yaz, en fazla 2 cümle.",
                    listOf("user" to "Gelen mesaj ($sender): $text${args.str("hint")?.let { "\nCevapta şunu söyle: $it" } ?: ""}")
                ).trim().trim('"')
                if (d.isNotBlank() && d.length < 300) {
                    ctx.c.convo.draftMessage = d
                    return ToolResult.ok("$sender yazmış: \"$text\". Taslak cevabım: \"$d\". Göndereyim mi, yoksa ne yazmamı istersin?")
                }
            } catch (_: Exception) { }
        }
        ctx.c.convo.draftMessage = null
        return ToolResult.ok(if (text.isNotBlank()) "$sender yazmış: \"$text\". Ne cevap yazayım?" else "$sender kişisine ne yazayım?")
    }
}

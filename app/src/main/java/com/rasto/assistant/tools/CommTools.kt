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

private suspend fun resolveContact(ctx: ToolContext, query: String, argName: String): Pair<ContactMatcher.Candidate?, ToolResult?> {
    if (!ctx.app.has(Manifest.permission.READ_CONTACTS)) {
        return null to ToolResult.fail("Rehberine erişmem için Kişiler izni gerekiyor. RASTO'nun İzinler ekranından verebilirsin.")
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
                ToolResult.ok("Doğrudan arama başlatılamadı; $display için arama ekranını hazırladım." + ActivityLauncher.suffix(o))
            }
        }
        val o = ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_DIAL, uri))
        return ToolResult.ok("Arama izni olmadığı için $display numarasını tuşlama ekranına yazdım, aramak için yeşil tuşa bas." + ActivityLauncher.suffix(o))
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

class WhatsAppReadTool : Tool() {
    override val name = "whatsapp_read"
    override val description = "Bildirimlerden gelen son WhatsApp mesajlarını okur (isteğe bağlı kişi filtresi)"
    override val params = listOf(
        Param("contact", ParamType.STRING, "kimden"),
        Param("count", ParamType.INT, "kaç mesaj"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        if (!WhatsAppStore.listenerEnabled(ctx.app)) {
            return ToolResult.fail("WhatsApp mesajlarını okuyabilmem için Bildirim erişimi iznini açman gerekiyor. İzinler ekranında bulabilirsin.")
        }
        val who = args.str("contact")
        val n = (args.int("count") ?: 1).coerceIn(1, 10)
        // Panelde duran bildirimleri yeniden tara; bağlantı kopmuşsa yeniden bağlan
        if (!com.rasto.assistant.service.RastoNotificationListener.rescan()) {
            com.rasto.assistant.service.RastoNotificationListener.rebind(ctx.app)
            kotlinx.coroutines.delay(1500)
            com.rasto.assistant.service.RastoNotificationListener.rescan()
        }
        val msgs = WhatsAppStore.recent(who, n)
        if (msgs.isEmpty()) {
            return ToolResult.ok(
                if (who != null) "$who adlı kişiden bildirimlerde görünen yeni bir WhatsApp mesajı yok."
                else if (com.rasto.assistant.service.RastoNotificationListener.instance == null)
                    "Bildirim erişimi bağlantısı kopmuş görünüyor; yeniden bağlanmayı denedim. Olmazsa Ayarlar > İzin yönetimi'nden Bildirim erişimini kapatıp tekrar aç."
                else "Bildirim panelinde okunmamış WhatsApp mesajı yok. Okuduğun ya da silinen bildirimleri göremem.",
                info = true
            )
        }
        msgs.firstOrNull()?.let { ctx.c.convo.lastContact = it.sender }
        val text = msgs.joinToString(" ") { m ->
            val group = if (m.group != null) "${m.group} grubunda " else ""
            "$group${m.sender} yazmış: ${m.text}."
        }
        return ToolResult.ok(text, info = true)
    }
}

class WhatsAppSendTool : Tool() {
    override val name = "whatsapp_send"
    override val description = "Bir kişiye WhatsApp mesajı gönderir (her zaman kullanıcı onayı alınır)"
    override val params = listOf(
        Param("contact", ParamType.STRING, "alıcı", true),
        Param("message", ParamType.STRING, "gönderilecek mesaj, düzgün yazılmış", true),
    )

    override fun needsConfirmation(args: ToolArgs) = true
    override fun confirmationPrompt(args: ToolArgs) =
        "${args.str("contact")?.let { TurkishText.stripName(it).replaceFirstChar { c -> c.uppercase() } }} kişisine \"${args.str("message")}\" mesajını göndereyim mi?"

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val who = args.str("contact") ?: return ToolResult.ask("Kime yazayım?", "contact", emptyList())
        val msg = args.str("message") ?: return ToolResult.ask("Ne yazayım?", "message", emptyList())
        // 1) Bildirimdeki "Yanıtla" eylemi (gerçek gönderim, uygulama açılmadan)
        val reply = WhatsAppStore.findReplyTarget(who)
        if (reply != null) {
            val sent = WhatsAppStore.sendReply(ctx.app, reply, msg)
            if (sent) return ToolResult.ok("Mesajı WhatsApp bildirimi üzerinden ${reply.title} sohbetine gönderdim.")
        }
        // 2) Rehberden numara bulup sohbeti hazır mesajla aç (gönder tuşuna kullanıcı basar)
        val (c, err) = resolveContact(ctx, who, "contact")
        if (err != null) return err
        val num = Contacts.waNumber(c!!.number)
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$num&text=${Uri.encode(msg)}")
        val pkgs = listOf("com.whatsapp", "com.whatsapp.w4b")
        val pkg = pkgs.firstOrNull { p -> try { ctx.app.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply { if (pkg != null) setPackage(pkg) }
        val o = ActivityLauncher.launch(ctx.app, intent, "WhatsApp mesajı hazır")
        if (o == ActivityLauncher.Outcome.NOT_FOUND) return ToolResult.fail("WhatsApp yüklü görünmüyor.")
        return ToolResult.ok(
            "${c.name} sohbetini mesaj yazılmış halde açtım. Android, WhatsApp'ta gönder tuşuna benim basmama izin vermiyor; göndermek için gönder tuşuna dokun." +
                ActivityLauncher.suffix(o)
        )
    }
}

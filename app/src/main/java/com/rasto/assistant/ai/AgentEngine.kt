package com.rasto.assistant.ai

import android.os.Build
import com.rasto.assistant.AppContainer
import com.rasto.assistant.ai.local.LocalIntentEngine
import com.rasto.assistant.ai.model.ToolCall
import com.rasto.assistant.core.Net
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.data.CommandLogEntity
import com.rasto.assistant.tools.InstalledApps
import com.rasto.assistant.tools.Source
import com.rasto.assistant.tools.ToolContext
import com.rasto.assistant.tools.ToolRegistry
import com.rasto.assistant.tools.ToolResult
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class AgentReply(
    val speech: String,
    val expectReply: Boolean = false,
    val sources: List<Source> = emptyList(),
    val success: Boolean = true,
    val engine: String = "yerel",
    val tools: List<String> = emptyList(),
)

/**
 * Yapay zekâ ajan motoru:
 * Metin → Bağlam → Niyet (yerel motor + isteğe bağlı LLM) → Görev planı → Araç seçimi →
 * İzin/onay → Çalıştırma → Sonuç doğrulama → Cevap üretimi.
 */
class AgentEngine(private val c: AppContainer) {

    private val local = LocalIntentEngine { name -> InstalledApps.find(c.app, name) != null }

    private data class Pending(val call: ToolCall, val rest: List<ToolCall>, val argName: String? = null, val options: List<String> = emptyList())
    @Volatile private var pendingConfirm: Pending? = null
    @Volatile private var pendingClarify: Pending? = null
    @Volatile private var previousUserText: String? = null
    /** Son başarılı bilgi aracının ham çıktısı ("bunu çevir", "onu not al" için) */
    @Volatile private var lastData: String? = null

    /** Basit cihaz komutları: yapay zekâya gitmeden anında yerelde yapılır. */
    private val fastLocal = setOf(
        "flashlight", "volume", "brightness", "media_control", "battery_info", "storage_info", "system_info", "time_date",
        "timer", "alarm", "bluetooth", "wifi", "mobile_data", "airplane_mode", "open_settings", "assistant_control",
        "calculator", "unit_convert", "phone_call", "open_app", "notes", "whatsapp_read", "call_log", "contact_lookup",
        "currency", "weather", "navigation", "say", "news", "youtube", "phone_mode",
        "media_find", "share_file", "camera", "file_search",
        "todo", "agenda", "notifications", "screen_action", "calendar_add", "memory", "reminder",
    )

    private val summarizeTools = setOf("web_search", "news")

    fun hasPending(): Boolean = pendingConfirm != null || pendingClarify != null

    companion object {
        /** Dikte edilen mesajın sonundaki talimat kısmını atar: "… yazalım ikisine de", "… diye gönder", "… herkese yaz" */
        fun stripDictationTail(text: String): String {
            var t = text.trim().trimEnd('.', '!', ' ')
            val who = "(ikisine de|ikisine|ikimize de|her ikisine de|hepsine de|hepsine|herkese|onlara da|onlara|ona da|ona|ikisi için de)"
            val verb = "(diye )?(yazalım|yazar mısın|yazsana|yazın|yaz|gönderelim|gönder|yollayalım|yolla|atalım|at|ilet|söyle)"
            repeat(2) {
                t = t.replace(Regex("\\s+$who\\s+$verb$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s+$verb\\s+$who$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s+$who$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s+(diye )?(yazalım|yazar mısın|yazsana|yazın|gönderelim|yollayalım|atalım)$", RegexOption.IGNORE_CASE), "")
                    .trim()
            }
            return t
        }

        private val FILLER = setOf("roza", "hadi", "tamam", "ben", "artık", "şimdi", "evet", "lütfen", "rutini", "rutinini", "başlat", "çalıştır", "modu", "moduna", "geç")

        /**
         * Rutin yalnızca cümle rutinin kendisiyse çalışır ("iyi geceler", "roza günaydın", "işe gidiyorum rutini").
         * "Hakan'a günaydın mesajı yaz" gibi içinde geçtiği başka komutlarda çalışmaz.
         */
        fun routineMatches(normText: String, trigger: String): Boolean {
            val t = TurkishText.normalize(trigger).split(' ').filter { it.isNotBlank() }
            val w = TurkishText.normalize(normText).split(' ').filter { it.isNotBlank() }
            if (t.isEmpty() || w.size > t.size + 3) return false
            // tetik kelimeleri art arda geçmeli
            val start = (0..(w.size - t.size)).firstOrNull { i -> w.subList(i, i + t.size) == t } ?: return false
            val rest = w.take(start) + w.drop(start + t.size)
            return rest.all { it in FILLER }
        }
    }

    /**
     * Alıcı listesi: "Hakan'a hem de Kadir'e gönder" → ([hakan, kadir], false); "Kadir'e de gönder" → ([kadir], true)
     * Mesaj metni içermeyen, yalnızca kişi + gönder fiili olan cümleler.
     */
    private fun recipients(text: String): Pair<List<String>, Boolean>? {
        val t = TurkishText.normalize(text).trim()
        val m = Regex("^(.+?) (gönder|yolla|at|ilet|yaz)$").find(t) ?: return null
        val body = m.groupValues[1]
        val also = Regex("(^| )(de|da)$").containsMatchIn(body) && !body.contains("hem de")
        val parts = body.replace(Regex(" (de|da)$"), "").split(Regex(",| ve | hem de | hem | ile ")).map { it.trim() }.filter { it.isNotBlank() }
        val names = parts.map { p -> Regex("^([\\p{L}\\d]+(?: \\d+)?)'?(?:y[ae]|n[ae]|[ae])?( de| da)?$").find(p)?.groupValues?.get(1) ?: return null }
        if (names.isEmpty() || names.size > 5) return null
        if (names.any { it in setOf("bana", "sana", "ona", "buna", "mesaj", "bunu", "şunu") }) return null
        return names to also
    }

    /** Ses tanımanın birden çok tahmininden ROZA'nın anlayabildiği komuta en uygun olanı seçer. */
    fun pickBest(alternatives: List<String>): String {
        if (alternatives.size <= 1) return alternatives.firstOrNull() ?: ""
        // Önce: bekleyen soru/onay varsa ilk tahmin (serbest metin olabilir)
        if (hasPending() || c.convo.draftContact != null) return alternatives.first()
        val scored = alternatives.take(5).mapIndexed { i, t ->
            val p = local.parse(t)
            val known = p.calls.firstOrNull()?.args?.get("contact")?.let { isKnownContact(it.toString()) } ?: true
            val score = (if (p.confident) 10 else 0) + (if (p.calls.any { it.args["_fallback"] == true }) -5 else 0) + (if (known) 3 else -4) - i
            t to score
        }
        return scored.maxByOrNull { it.second }?.first ?: alternatives.first()
    }

    /** Rehberde gerçekten böyle biri var mı? ("Burad" gibi yanlış ayrıştırılmış adları yeni komut sanmamak için) */
    private fun isKnownContact(name: String): Boolean = try {
        val (one, many) = com.rasto.assistant.tools.ContactMatcher.resolve(name, com.rasto.assistant.tools.Contacts.load(c.app))
        one != null || many.isNotEmpty()
    } catch (_: Exception) { false }

    /** Sıradaki cevap uzun bir mesaj metni olabilir mi (dikte modu: kullanıcı durunca kesme) */
    fun wantsDictation(): Boolean =
        pendingClarify?.argName in setOf("message", "text", "hint") ||
            pendingConfirm?.call?.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message") ||
            c.convo.draftContact != null

    /** "Ne yazayım?" cevabındaki tekrar edilmiş komutu ve "şunu yaz" gibi kalıpları temizler. */
    private fun cleanDictated(pq: Pending, text: String): String {
        // "nasılsın iyi misin yazalım ikisine de" → "Nasılsın iyi misin"
        val t0 = stripDictationTail(text)
        val p = local.parse(t0).calls.firstOrNull { it.tool == pq.call.tool }
        val m = p?.args?.get("message")?.toString()
        if (!m.isNullOrBlank() && p.args["contact"]?.toString()?.let { isKnownContact(it) } == true) return m
        return t0.trim()
            .replace(Regex("^(?i)(şunu yaz|şöyle yaz|şunu de|yaz ki|de ki|şunu|şöyle)(?=[\\s,:]|$)[,:]?\\s*"), "")
            .replace(Regex("\\s+(diye yaz|diye gönder|olarak yaz|yaz)$", RegexOption.IGNORE_CASE), "")
            .trim().replaceFirstChar { it.uppercase() }
    }
    fun cancelPending() { pendingConfirm = null; pendingClarify = null }


    suspend fun handle(input: String, allowRoutines: Boolean = true): AgentReply {
        val text = input.trim()
        if (text.isBlank()) return AgentReply("Seni duyamadım.", success = false)
        val started = System.currentTimeMillis()
        val reply = try { route(text, allowRoutines) } catch (e: Exception) {
            AgentReply("Bir hata oluştu: ${e.message ?: "bilinmeyen hata"}", success = false)
        }
        if (allowRoutines) {
            previousUserText = text
            try {
                c.db.commands().insert(
                    CommandLogEntity(
                        input = text, tools = reply.tools.joinToString(", "), success = reply.success,
                        response = reply.speech.take(500), engine = reply.engine, durationMs = System.currentTimeMillis() - started
                    )
                )
            } catch (_: Exception) { }
        }
        return reply
    }

    private suspend fun route(text: String, allowRoutines: Boolean): AgentReply {
        // 1) Bekleyen onay
        val pc = pendingConfirm
        if (pc != null) {
            pendingConfirm = null
            // "Ne gönderiyorsun?", "ne dedin", "tekrar et", "anlamadım" → onay sorusunu yavaşça tekrar et
            val qn = TurkishText.normalize(text)
            if (Regex("(ne (gönderiyorsun|yazıyorsun|yapıyorsun|dedin|diyorsun|yazacaksın|göndereceksin)|tekrar (et|söyle)|anlamadım|anlayamadım|duymadım|bir daha söyle|ne mesajı|hangi mesaj|kime)").containsMatchIn(qn)) {
                pendingConfirm = pc
                val v = c.registry.validate(pc.call)
                val prompt = if (v is ToolRegistry.Validation.Ok) v.tool.confirmationPrompt(v.args) else "Bu işlemi"
                return AgentReply("$prompt Evet ya da hayır de.", expectReply = true, tools = listOf(pc.call.tool))
            }
            // Aynı mesajı başka kişilere de: "Hakan'a hem de Kadir'e gönder", "Kadir'e de gönder", "ikisine de yolla"
            if (pc.call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message") && pc.call.args["message"] != null && TurkishText.yesNo(text) == null) {
                recipients(text)?.takeIf { (names, _) -> names.all { isKnownContact(it) } }?.let { (names, also) ->
                    val current = pc.call.args["contact"]?.toString()
                    val all = (if (also && current != null) listOf(current) + names else names).distinctBy { TurkishText.asciiFold(TurkishText.normalize(it)) }
                    val calls = all.map { n -> pc.call.copy(args = pc.call.args + ("contact" to n)) }
                    pendingConfirm = Pending(calls.first(), calls.drop(1).map { it.copy(args = it.args + ("_confirmed" to true)) } + pc.rest)
                    val shown = all.map { TurkishText.stripName(it).replaceFirstChar { ch -> ch.uppercase(TurkishText.TR) } }
                    return AgentReply("${shown.joinToString(" ve ")} kişilerine \"${pc.call.args["message"]}\" mesajını göndereyim mi?", expectReply = true, tools = listOf(pc.call.tool))
                }
            }
            // Onay beklerken bambaşka bir komut geldiyse ("Anjelika'ya günaydın mesajı yazalım", "feneri aç"):
            // eski işlemi bırak, yeni komutu çalıştır
            val fresh = local.parse(text).calls.firstOrNull()
            val editLike = MessageEditor.isStructural(text) || MessageEditor.isStyle(text) ||
                (MessageComposer.isComposeRequest(text) && fresh?.args?.get("contact") == null)
            val newCommand = fresh != null && fresh.args["_fallback"] != true && TurkishText.yesNo(text) != true && !editLike &&
                ((fresh.args["contact"] != null && fresh.tool != "share_file" && isKnownContact(fresh.args["contact"].toString())) ||
                    (fresh.tool !in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message", "say") && looksLikeCommand(text) && TurkishText.yesNo(text) == null))
            if (!newCommand) {
            // Mesaj onayı beklerken düzeltme: "Hayır, burada da kar yağıyor yaz" / mesajı yeniden söyleme
            if (pc.call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message")) {
                val tn = TurkishText.lower(text)
                val prev = pc.call.args["message"]?.toString() ?: ""
                val who = MessageComposer.addressOf(pc.call.args["contact"]?.toString() ?: "")
                val reask = { nc: ToolCall ->
                    pendingConfirm = Pending(nc, pc.rest)
                    val v = c.registry.validate(nc)
                    AgentReply(if (v is ToolRegistry.Validation.Ok) v.tool.confirmationPrompt(v.args) else "Göndereyim mi?", expectReply = true, tools = listOf(nc.tool))
                }
                // 1) Kesin düzenleme: "X yerine Y yaz", "sonuna ... ekle", "... kısmını çıkar", "emoji ekle", "ismini ekle"
                if (TurkishText.yesNo(text) != true || tn.split(' ').size > 3) {
                    if (MessageEditor.isStructural(text)) {
                        MessageEditor.edit(prev, text, who)?.let { return reask(pc.call.copy(args = pc.call.args + ("message" to it))) }
                    }
                }
                // 2) Yeniden yazma / stil: "daha kısa", "daha samimi", "başka bir şey yaz", "değiştir", "beğenmedim"
                val wantsRewrite = MessageComposer.isComposeRequest(text) || MessageEditor.isStyle(text) ||
                    Regex("başka (bir )?(şey|mesaj|türlü)|değiştir|yeniden yaz|tekrar yaz|beğenmedim|olmamış|olmadı|güzel değil|daha iyi").containsMatchIn(tn)
                if (wantsRewrite && TurkishText.yesNo(text) != true) {
                    val original = pc.call.args["_instruction"]?.toString()
                    val instr = listOfNotNull(original ?: "Şu mesajı yeniden yaz: $prev", text).joinToString(". ")
                    // Kullanıcının kendi söylediği mesajsa önce kesin düzenleme; serbest yeniden yazmayı yalnızca yapay zekâ yapar
                    val composed = if (original == null) {
                        MessageEditor.edit(prev, text, who)
                            ?: if (MessageComposer.hasWriter(c)) MessageComposer.compose(c, pc.call.args["contact"]?.toString() ?: "", instr, prev) else null
                    } else {
                        MessageComposer.compose(c, pc.call.args["contact"]?.toString() ?: "", instr, prev) ?: MessageEditor.edit(prev, text, who)
                    }
                    if (composed != null && composed != prev) {
                        return reask(pc.call.copy(args = pc.call.args + ("message" to composed) + ("_instruction" to instr)))
                    }
                    pendingConfirm = pc
                    return AgentReply(
                        "Nasıl değiştireyim? Örneğin \"daha kısa yap\", \"sonuna görüşürüz ekle\", \"merhaba yerine selam yaz\", \"emoji ekle\" diyebilir ya da mesajı baştan kendin söyleyebilirsin.",
                        expectReply = true, tools = listOf(pc.call.tool)
                    )
                }
                fixMessageConfirm(pc, text)?.let { return it }
            }
            val yn = TurkishText.yesNo(text)
            if (yn == true) return execute(listOf(pc.call.copy(args = pc.call.args + ("_confirmed" to true))) + pc.rest, "onay")
            if (yn == false) return AgentReply("Tamam, iptal ettim.", tools = listOf(pc.call.tool))
            if (text.split(' ').size <= 2) {
                pendingConfirm = pc
                return AgentReply("Evet ya da hayır der misin?", expectReply = true)
            }
            }
        }
        // 2) Bekleyen soru (hangi Ahmet? / ne yazayım?)
        val pq = pendingClarify
        if (pq != null) {
            pendingClarify = null
            if (TurkishText.yesNo(text) == false && text.split(' ').size <= 2) return AgentReply("Tamam, vazgeçtim.")
            val norm = TurkishText.asciiFold(TurkishText.normalize(text))
            val choice: String? = pq.options.firstOrNull { o -> TurkishText.asciiFold(TurkishText.normalize(o)) == norm }
                // Kısa cevaplarda kelime eşleşmesi ("Ayşe Yılmaz" → "yılmaz olan"); uzun cümle seçim değil yeni komuttur
                ?: pq.options.takeIf { text.split(' ').size <= 3 }?.firstOrNull { o ->
                    val on = TurkishText.asciiFold(TurkishText.normalize(o))
                    norm.split(' ').any { w -> w.length >= 3 && on.split(' ').any { ow -> ow.startsWith(w) || w.startsWith(ow) && ow.length >= 3 } }
                }
                ?: ordinal(norm)?.let { pq.options.getOrNull(it) }
                ?: (if (pq.options.isEmpty()) text else null)
            val arg = pq.argName
            // Zaman sorusuna cevap: "Saat kaçta?" → "sabah sekizde" / "yarım saat sonra" / "5 dakika"
            if (arg in setOf("hour", "in_minutes", "seconds")) {
                val ts = com.rasto.assistant.ai.local.TimeParser.parse(text)
                    ?: com.rasto.assistant.ai.local.TimeParser.parse("$text sonra")
                val extra = HashMap<String, Any?>()
                when {
                    arg == "seconds" && ts?.inMinutes != null -> extra["seconds"] = ts.inMinutes * 60
                    ts?.inMinutes != null -> extra["in_minutes"] = ts.inMinutes
                    ts?.hour != null -> {
                        extra["hour"] = ts.hour; extra["minute"] = ts.minute ?: 0
                        if (ts.dayOffset == 1) extra["day"] = "tomorrow"
                    }
                }
                if (extra.isNotEmpty()) return execute(listOf(pq.call.copy(args = pq.call.args + extra)) + pq.rest, "soru")
                if (text.split(' ').size <= 4) {
                    pendingClarify = pq
                    return AgentReply("Saati anlayamadım. Örneğin \"sabah sekizde\" ya da \"yarım saat sonra\" diyebilirsin.", expectReply = true)
                }
            } else if (arg == "message" && pq.options.isEmpty()) {
                // Kullanıcı komutu tekrar ederek mesajı söylediyse ("Kadir 2'ye yaz eğer bu mesaj...") yalnızca mesajı al
                val sends = setOf("whatsapp_send", "sms_send", "telegram_send", "app_message")
                val again = local.parse(text).calls.firstOrNull { it.tool in sends && it.args["contact"] != null }
                val sameTarget = again != null && again.tool == pq.call.tool &&
                    TurkishText.asciiFold(TurkishText.stripName(again.args["contact"].toString())) ==
                    TurkishText.asciiFold(TurkishText.stripName(pq.call.args["contact"]?.toString() ?: ""))
                if (again != null && again.args["message"] == null) {
                    if (sameTarget) {
                        pendingClarify = pq
                        return AgentReply("Dinliyorum, ne yazayım? Rahat konuş, sen susunca yazarım.", expectReply = true)
                    }
                    // Başka uygulama/kişi: "Kadir'e mesaj yaz Telegram" → yeni komut (aşağıda normal akışa düşer)
                } else if (again != null && !sameTarget && isKnownContact(again.args["contact"].toString())) {
                    // Komutu baştan, mesajıyla birlikte söyledi → yeni komut
                } else {
                    val msg = cleanDictated(pq, text)
                    if (msg.isNotBlank()) {
                        // Aynı soruyu birden çok kişi için sorduysak ("Kadir ve Hakan'a ne yazayım?") cevap hepsine gider
                        val more = pq.rest.takeWhile { it.tool == pq.call.tool && it.args["message"] == null && it.args["contact"] != null }
                        val filled = (listOf(pq.call) + more).map { it.copy(args = it.args + ("message" to msg)) }
                        return execute(filled + pq.rest.drop(more.size), "soru")
                    }
                }
            } else if (choice != null && arg != null) {
                return execute(listOf(pq.call.copy(args = pq.call.args + (arg to choice))) + pq.rest, "soru")
            }
            // Cevap seçeneklere uymuyor: yeni komut olarak değerlendir
        }
        // 2b) WhatsApp cevap taslağı akışı
        val dc = c.convo.draftContact
        if (dc != null) {
            val dm = c.convo.draftMessage
            val yn = TurkishText.yesNo(text)
            val short = text.split(' ').size <= 3
            when {
                dm != null && yn == true && short -> {
                    c.convo.draftContact = null; c.convo.draftMessage = null
                    return execute(listOf(ToolCall("whatsapp_send", mapOf("contact" to dc, "message" to dm, "_confirmed" to true))), "taslak")
                }
                yn == false && short -> { c.convo.draftContact = null; c.convo.draftMessage = null; return AgentReply("Tamam, göndermiyorum.") }
                !looksLikeCommand(text) -> {
                    // Kullanıcı kendi cevabını söyledi: onayla gönder
                    c.convo.draftContact = null; c.convo.draftMessage = null
                    val msg = text.trim().removeSuffix(" yaz").removeSuffix(" de").replaceFirstChar { it.uppercase() }
                    return execute(listOf(ToolCall("whatsapp_send", mapOf("contact" to dc, "message" to msg))), "taslak")
                }
                else -> { c.convo.draftContact = null; c.convo.draftMessage = null }
            }
        }

        // 3) Kullanıcı rutinleri
        if (allowRoutines) {
            val norm = TurkishText.normalize(text)
            c.db.routines().enabledOnce().firstOrNull { r -> r.trigger.isNotBlank() && routineMatches(norm, r.trigger) }?.let { r ->
                val lines = r.commands.lines().map { it.trim() }.filter { it.isNotBlank() }
                val outs = lines.map { handle(it, allowRoutines = false) }
                return AgentReply(
                    "${r.name} rutini: " + outs.joinToString(" ") { it.speech },
                    success = outs.all { it.success }, engine = "rutin", tools = outs.flatMap { it.tools }
                )
            }
        }
        // 4) Niyet anlama
        val parsed0 = local.parse(text)
        val parsed = parsed0.copy(calls = restoreCase(parsed0.calls, text))
        val settings = c.settings.state.value
        val llm = c.llm()
        val online = Net.isOnline(c.app)
        val simple = parsed.confident && parsed.calls.all { it.tool in fastLocal } &&
            !(parsed.calls.size == 1 && parsed.calls[0].tool == "youtube" && llm != null && online)
        if (simple && (settings.localFirst || llm == null || !online)) {
            return execute(parsed.calls, "yerel")
        }
        if (llm != null && online) {
            try {
                return planWithLlm(text)
            } catch (e: Exception) {
                if (parsed.calls.isNotEmpty()) {
                    val r = execute(parsed.calls, "yerel")
                    return r.copy(speech = r.speech + " (Yapay zekâ servisine ulaşılamadı, yerel motorla yaptım.)")
                }
                return AgentReply("Yapay zekâ servisine ulaşılamadı: ${shortErr(e)}", success = false, engine = "yapay zekâ")
            }
        }
        // Kurallar tam anlayamadıysa: telefondaki yapay zekâ "ne demek istedi?" diye yorumlasın
        val unsure = !parsed.confident || parsed.calls.all { it.args["_fallback"] == true }
        if (unsure && llm == null) {
            understandOnDevice(text)?.let { calls -> return execute(restoreCase(calls, text), "telefondaki yapay zekâ") }
        }
        if (parsed.calls.isNotEmpty()) return execute(parsed.calls, "yerel")
        val hint = when {
            llm == null && c.onDevice.readyModels().none { it.id == "gemma4-e2b" } -> " Daha serbest konuşmayı anlamam için Ayarlar > Telefondaki yapay zekâ bölümünden Gemma 4 modelini indirebilirsin."
            llm == null -> " Biraz farklı söyler misin?"
            !online -> " İnternet olmadığı için yapay zekâya soramadım."
            else -> ""
        }
        val n = TurkishText.normalize(text)
        val example = when {
            listOf("yaz", "mesaj", "gönder", "whatsapp").any { n.contains(it) } -> " Mesaj için örneğin \"Kadir 2 kişisine WhatsApp'tan yaz\" de, sonra mesajı söyle."
            listOf("ara", "telefon").any { n.contains(it) } -> " Arama için örneğin \"annemi ara\" de."
            listOf("alarm", "uyandır", "hatırlat").any { n.contains(it) } -> " Örneğin \"yarın sabah 8'e alarm kur\" ya da \"10 dakika sonra hatırlat\" de."
            listOf("şarkı", "müzik", "youtube").any { n.contains(it) } -> " Örneğin \"Tarkan Kuzu Kuzu aç\" de."
            else -> " Yapabildiklerimin listesi ve örnek cümleler Yetenekler sekmesinde."
        }
        return AgentReply("\"$text\" cümlesini bir komuta çeviremedim.$example$hint", success = false)
    }

    /** Cümle bilinen bir komut gibi mi duruyor? (taslak akışında yeni komutu cevap sanmamak için) */
    /**
     * Mesaj gönderme onayında kullanıcı evet/hayır yerine düzeltme yaptıysa mesajı günceller ve yeniden onay ister.
     * Hiçbir zaman onaysız göndermez.
     */
    private fun fixMessageConfirm(pc: Pending, text: String): AgentReply? {
        val words = text.trim().split(Regex("\\s+"))
        if (words.size < 2) return null
        val lower = TurkishText.normalize(text)
        // "Evet gönder", "tamam yolla", "evet gönder lütfen" → düz onay, düzeltme değil
        val confirmWords = setOf(
            "evet", "evt", "tamam", "olur", "gönder", "gonder", "yolla", "at", "onayla", "onaylıyorum", "aynen", "doğru",
            "kesinlikle", "tabii", "tabi", "elbette", "devam", "ok", "okey", "lütfen", "hadi", "bas", "onu", "bunu",
            "mesajı", "mesaj", "şimdi", "hemen", "et", "gönderebilirsin", "gönderin", "yap"
        )
        if (lower.split(' ').filter { it.isNotBlank() }.all { it.trim('.', ',', '!') in confirmWords }) return null
        if (TurkishText.yesNo(text) == true && words.size <= 4 && !Regex("\\s(yaz|diye)").containsMatchIn(lower)) return null
        val startsNo = Regex("^(hayır|yok|değil|olmaz)([\\s,.!]|$)").containsMatchIn(lower)
        var rest = text.trim()
            .replace(Regex("^(?i)(hayır|yok|değil|olmaz|onun yerine|şunu|şöyle|bunun yerine)(?=[\\s,.!]|$)[,.!]?\\s*"), "")
            .replace(Regex("^(?i)(onun yerine|şunu|şöyle)\\s+"), "")
            .trim().trimEnd('.', '!', ',')
        val ask = { call: ToolCall ->
            val v = c.registry.validate(call)
            if (v is ToolRegistry.Validation.Ok) {
                pendingConfirm = Pending(call, pc.rest)
                AgentReply(v.tool.confirmationPrompt(v.args), expectReply = true, tools = listOf(call.tool))
            } else null
        }
        // "... yaz" / "... diye yaz" / "... olarak yaz" → yeni mesaj
        val suffix = Regex("\\s+(diye yaz|olarak yaz|diye gönder|yaz|yazsın|gönder)$", RegexOption.IGNORE_CASE)
        if (suffix.containsMatchIn(rest)) {
            val body = rest.replace(suffix, "").trim()
            // "Ahmet'e merhaba yaz" gibi alıcısı da olan yeni bir komutsa düzeltme sayma
            val p = local.parse(text)
            val newRecipient = p.calls.firstOrNull { it.tool == pc.call.tool }?.args?.get("contact")?.toString()
            val sameContact = newRecipient == null || TurkishText.normalize(newRecipient) == TurkishText.normalize(pc.call.args["contact"]?.toString() ?: "")
            if (body.isNotBlank() && (startsNo || sameContact || !body.contains('\''))) {
                return ask(pc.call.copy(args = pc.call.args + ("message" to body.replaceFirstChar { it.uppercase() })))
            }
        }
        val contact = TurkishText.normalize(pc.call.args["contact"]?.toString() ?: "")
        // "Hayır, Kadir 2 kişisine" → alıcı doğru, mesajı yeniden sor
        if (startsNo && rest.isNotBlank() && contact.isNotBlank() && TurkishText.normalize(rest).split(' ').any { it.length >= 3 && contact.contains(it.take(4)) }) {
            pendingClarify = Pending(pc.call.copy(args = pc.call.args - "message"), pc.rest, "message", emptyList())
            return AgentReply("Tamam, ${TurkishText.stripName(pc.call.args["contact"].toString()).replaceFirstChar { it.uppercase() }} kişisine ne yazayım?", expectReply = true)
        }
        // Evet/hayır yok, komut da değil: mesajı yeniden söyledi say
        if (!startsNo && TurkishText.yesNo(text) == null && words.size >= 3 && !looksLikeCommand(text)) {
            return ask(pc.call.copy(args = pc.call.args + ("message" to text.trim().replaceFirstChar { it.uppercase() })))
        }
        return null
    }

    private fun looksLikeCommand(text: String): Boolean {
        val p = local.parse(text)
        return p.confident && p.calls.none { it.tool == "web_search" || it.tool == "say" }
    }

    private fun ordinal(norm: String): Int? = when {
        norm.contains("ilk") || norm.contains("birinci") || norm == "1" -> 0
        norm.contains("ikinci") || norm == "2" -> 1
        norm.contains("ucuncu") || norm == "3" -> 2
        norm.contains("dorduncu") || norm == "4" -> 3
        else -> null
    }

    private fun shortErr(e: Exception): String {
        val m = e.message ?: return "bilinmeyen hata"
        return when {
            m.contains("HTTP 401") || m.contains("HTTP 403") -> "API anahtarı geçersiz ya da yetkisiz."
            m.contains("HTTP 429") -> "istek sınırı doldu, biraz sonra tekrar dene."
            m.contains("HTTP 404") -> "model adı bulunamadı, ayarlardan modeli kontrol et."
            else -> m.take(120)
        }
    }

    private suspend fun systemPrompt(): String {
        val now = LocalDateTime.now()
        val tr = Locale("tr", "TR")
        val facts = try {
            if (c.settings.state.value.memoryEnabled) c.db.memory().allOnce().take(25).joinToString("\n") { "- ${it.text}" } else ""
        } catch (_: Exception) { "" }
        val langNote = when (c.settings.state.value.language) { "en" -> "Cevapları İngilizce ver."; "ru" -> "Cevapları Rusça ver."; else -> "Cevapları Türkçe ver." }
        return """
Sen ROZA'sın: Android telefonda çalışan kişisel sesli yapay zekâ asistanı. Kullanıcıyı anla, gerekirse telefon araçlarını çağır.
Şu an: ${now.format(DateTimeFormatter.ofPattern("d MMMM yyyy EEEE HH:mm", tr))}. Cihaz: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}. $langNote
${if (facts.isNotBlank()) "Kullanıcının kaydettiği bilgiler:\n$facts" else ""}
${c.convo.referenceHints()}

ARAÇLAR:
${c.registry.schema()}

ÇIKTI: Yalnızca tek bir JSON nesnesi döndür, öncesinde/sonrasında metin yazma:
{"say": "kısa sözlü cevap", "actions": [{"tool": "araç_adı", "args": {...}}], "expect_reply": false}

KURALLAR:
- Birden fazla istek varsa hepsini sırayla actions içine yaz ("annemi ara sonra alarm kur" → 2 action).
- Araç çağırıyorsan "say" alanında işlemin yapıldığını İDDİA ETME (sonucu araçlar bildirir); say boş kalabilir.
- Belirsiz veya riskli istekte tahmin yürütme: say ile kısa bir soru sor, actions boş, expect_reply true. Örn. "Tarkan aç" → hangi şarkı belli değilse doğrudan sanatçıyı ara ya da sor.
- Kullanıcı önceki soruna cevap veriyorsa (örn. "en sevilenini") önceki konuşmayı kullanarak işlemi tamamla.
- WhatsApp mesajını kullanıcının ağzından düzgün yaz: "anneme eve geç geleceğimi söyle" → contact "annem", message "Eve geç geleceğim."
- Güncel bilgi gerektiren her şeyde (haber, fiyat, kur, maç, kişiler, ürün yorumları, son gelişmeler) web_search/news/weather/currency kullan; kendi bilginden güncel bilgi uydurma.
- Sohbet/genel kültür sorularında say alanında en fazla 3 cümlelik doğal konuşma dili kullan. Markdown, emoji, madde işareti yok; metin sesli okunacak.
- Kişi adlarını kullanıcının söylediği gibi geçir (ek alabilir); rehber eşleştirmesini araç yapar.
- Ses ve parlaklık seviyesi yüzde 0-100.
- Bir adımın sonucu sonraki adımda kullanılacaksa (ör. "son WhatsApp mesajını Türkçeye çevir") ilk adımı çağır, sonraki adımın ilgili argümanına "__previous_result__" yaz. "Bunu/onu çevir" gibi önceki cevaba atıfta "__last_data__" kullan.
- Shell komutu, kod ya da listede olmayan araç üretme.
""".trim()
    }

    private suspend fun planWithLlm(text: String): AgentReply {
        val llm = c.llm() ?: throw IllegalStateException("Yapay zekâ yapılandırılmamış")
        val history = c.convo.recent() + ("user" to text)
        val raw = llm.complete(systemPrompt(), history, json = true)
        val obj = extractJson(raw) ?: return AgentReply(raw.trim().ifBlank { "Bir cevap üretemedim." }, engine = "yapay zekâ")
        val say = obj.optString("say", "").trim()
        val expect = obj.optBoolean("expect_reply", false)
        val actions = obj.optJSONArray("actions") ?: JSONArray()
        val calls = ArrayList<ToolCall>()
        for (i in 0 until minOf(actions.length(), 6)) {
            val a = actions.optJSONObject(i) ?: continue
            val tool = a.optString("tool")
            if (tool.isBlank()) continue
            calls.add(ToolCall(tool, jsonToMap(a.optJSONObject("args") ?: JSONObject())))
        }
        if (calls.isEmpty()) {
            return AgentReply(say.ifBlank { "Anlaşıldı." }, expectReply = expect, engine = "yapay zekâ")
        }
        val r = execute(calls, "yapay zekâ", userText = text)
        // Sohbet cümlesi + araç sonuçları
        val prefix = if (say.isNotBlank() && calls.none { it.tool in summarizeTools } && say.length < 160 && !r.expectReply &&
            calls.all { it.tool in setOf("say") }) "$say " else ""
        return r.copy(speech = (prefix + r.speech).trim(), expectReply = r.expectReply || expect)
    }

    /**
     * Kural motoru cümleyi tam anlayamadığında telefondaki açık kaynak yapay zekâya (Qwen) "ne demek istedi?" diye sorar.
     * Kısa ve sınırlı bir araç listesi verilir; çıkan sonuç yine araç kayıt defterinde doğrulanır, mesaj/arama yine onay ister.
     */
    private suspend fun understandOnDevice(text: String): List<ToolCall>? {
        val s = c.settings.state.value
        if (!s.useOnDeviceAi) return null
        // En iyi anlayan model (Gemma 4) indirildiyse o, yoksa indirilmiş en büyük model
        // Planlama için yalnızca Gemma 4 (küçük modeller araç seçiminde güvenilir değil)
        if (c.onDevice.readyModels().none { it.id == "gemma4-e2b" }) return null
        val client = c.onDevice.client("gemma4-e2b") ?: return null
        val sys = """Sen ROZA adlı Türkçe telefon operatörünün karar birimisin. Kullanıcının cümlesinin NE DEMEK İSTEDİĞİNİ anla ve telefonda yapılacak ADIMLARA çevir.
Yalnızca JSON yaz: {"steps":[{"tool":"...","args":{...}}, ...]} — açıklama yazma. Birden çok iş istenmişse sırayla birden çok adım yaz.
Araçlar:
media_find {"kind":"photo|screenshot|video|music|audio|pdf|document","query","source":"camera|whatsapp|telegram|download","date":"today|yesterday|this_week","count","action":"find|show|info"}  (galeride/telefonda dosya bul, göster)
share_file {"app":"whatsapp|telegram|any","contact"}  (bir ÖNCEKİ adımda bulunan/çekilen dosyayı gönder)
camera {"action":"open|photo|video_start|video_stop","facing":"front|back","delay":saniye,"duration":saniye}
whatsapp_send {"contact","message","group":true|false}  (yazılı mesaj; WhatsApp grubuna yazılıyorsa group:true ve contact grubun adı; "güzel bir mesaj yaz" gibi isteklerde message alanına isteği aynen yaz)
sms_send {"contact","message"}
telegram_send {"contact","message"}  (Telegram'dan yazılı mesaj)
app_message {"app":"instagram|tiktok|messenger|signal|viber|discord|snapchat","contact","message"}  (bu uygulamalardan yazılı mesaj)
social_stats {"app":"instagram|tiktok","what":"profile|last_post|likes","count"}
youtube_studio {"what":"views48|subs|subs_today|revenue|summary|ask","question"}  (YouTube kanal istatistikleri: izlenme, abone, kazanç)
app_task {"app","kind":"play|search|open|url|free","query","season","episode","url","goal"}  (HERHANGİ bir uygulamanın içinde iş: Netflix'te dizi/bölüm aç, Trendyol'da ürün ara, Spotify'da çal, Chrome'da site aç; goal'a cümleyi aynen yaz)  (sosyal medya sayıları: takipçi, son gönderi/video durumu, beğeni analizi)
phone_call {"contact"}
whatsapp_read {"contact"}
notifications {"action":"read|summary"}
youtube {"query"}  (şarkı/video çal)
alarm {"hour","minute","day":"today|tomorrow"}
reminder {"text","in_minutes"}
timer {"seconds"}
open_app {"name"}
weather {"city"}
web_search {"query"}  (bilgi sorusu)
flashlight {"state":"on|off"}
volume {"action":"up|down|set|mute","level"}
notes {"action":"add","text"}
brightness {"action":"up|down|max|min|set|auto","level"}  (ekran ışığı/parlaklık)
media_control {"action":"play|pause|next|previous"}
screen_action {"action":"back|home|recents|lock|screenshot|notifications|quick_settings"}
wifi {"action":"on|off|settings|status"}
bluetooth {"action":"on|off|settings|status"}
navigation {"destination","mode":"navigate|nearby"}
call_log {"count"}
todo {"action":"add|list|done","text"}
agenda {"day":"today|tomorrow"}
calendar_add {"title","day":"today|tomorrow","hour","minute"}
translate {"text","target":"en|de|ru|fr|ar|es"}
currency {"from","to","amount"}
none {"say": kısa Türkçe cevap}  (sohbet, hiçbiri değilse)
Kurallar: Kişi adını yalın yaz (Hakan'a -> Hakan). Dosya göndermek için önce media_find ya da camera, sonra share_file.
Örnek: "galerideki son fotoğrafı Angelica'ya at sonra müzik aç" -> {"steps":[{"tool":"media_find","args":{"kind":"photo","count":1}},{"tool":"share_file","args":{"app":"whatsapp","contact":"Angelica"}},{"tool":"youtube","args":{"query":""}}]}
Örnek: "annemle konuşmam lazım" -> {"steps":[{"tool":"phone_call","args":{"contact":"annem"}}]}
Örnek: "on saniye sonra bir selfie çeksene" -> {"steps":[{"tool":"camera","args":{"action":"photo","facing":"front","delay":10}}]}"""
        val raw = try {
            kotlinx.coroutines.withTimeoutOrNull(30_000) { client.complete(sys, listOf("user" to text)) }
        } catch (_: Exception) { null } ?: return null
        val obj = extractJson(raw) ?: return null
        val stepsJson = obj.optJSONArray("steps") ?: JSONArray().put(obj)
        val calls = ArrayList<ToolCall>()
        for (k in 0 until minOf(stepsJson.length(), 6)) {
            val st = stepsJson.optJSONObject(k) ?: continue
            val tool = st.optString("tool").trim()
            if (tool.isBlank()) continue
            if (tool == "none") {
                val say = st.optJSONObject("args")?.optString("say")?.takeIf { it.isNotBlank() } ?: st.optString("say")
                if (!say.isNullOrBlank()) calls.add(ToolCall("say", mapOf("text" to say)))
                continue
            }
            val call = ToolCall(tool, jsonToMap(st.optJSONObject("args") ?: JSONObject()))
            // Araç çağrısı doğrulanır; bilinmeyen/yanlış araç çalıştırılmaz
            if (c.registry.validate(call) is ToolRegistry.Validation.Ok) calls.add(call)
        }
        return calls.ifEmpty { null }
    }

    /** Ayrıştırıcı küçük harfe çevirir; mesaj metnini kullanıcının yazdığı büyük/küçük harflerle geri getir. */
    private fun restoreCase(calls: List<ToolCall>, original: String): List<ToolCall> = calls.map { call ->
        val m = call.args["message"] as? String ?: return@map call
        val lo = TurkishText.lower(original)
        val i = lo.indexOf(TurkishText.lower(m))
        if (i < 0 || lo.length != original.length) call
        else call.copy(args = call.args + ("message" to original.substring(i, i + m.length).replaceFirstChar { it.uppercase() }))
    }

    private fun extractJson(raw: String): JSONObject? {
        val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try { JSONObject(raw.substring(s, e + 1)) } catch (_: Exception) { null }
    }

    private fun jsonToMap(o: JSONObject): Map<String, Any?> {
        val m = HashMap<String, Any?>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = o.opt(k)
            m[k] = when (v) {
                JSONObject.NULL -> null
                is Long -> v.toInt()
                is JSONArray, is JSONObject -> v.toString()
                else -> v
            }
        }
        return m
    }

    /** Planı sırayla çalıştırır; onay/soru gerekirse durur ve kalan adımları saklar. */
    private fun myAppsCategory(call: ToolCall): com.rasto.assistant.control.MyApps.Category? = when (call.args["app"]) {
        "@film" -> com.rasto.assistant.control.MyApps.Category.FILM
        "@tv" -> com.rasto.assistant.control.MyApps.Category.TV
        "@browser" -> com.rasto.assistant.control.MyApps.Category.BROWSER
        "@shop" -> com.rasto.assistant.control.MyApps.Category.SHOP
        "@music" -> com.rasto.assistant.control.MyApps.Category.MUSIC
        else -> null
    }

    /**
     * Uygulama adı söylenmeyen çağrıları "Uygulamalarım"daki seçime çevirir. null → uygun uygulama yok.
     * - app_task @film/@tv/@browser/@shop → seçili paket
     * - youtube çalma (YouTube adı söylenmediyse) → müzik uygulaması YouTube değilse o uygulamada arayıp aç
     * - whatsapp_send (WhatsApp adı söylenmediyse) → seçili mesaj uygulaması (Telegram, SMS, Messenger…)
     */
    /** Aranacak adı kullanıcının yazdığı biçime geri getirir: "ınception" → "Inception" (küçük harfe çevirmede I → ı olur) */
    private fun restoreQuery(q: String, userText: String): String {
        val words = userText.split(Regex("\\s+")).map { it.trim(',', '.', '!', '?', '"') }.filter { it.isNotBlank() }
        val qs = q.split(' ').filter { it.isNotBlank() }
        if (qs.isEmpty()) return q
        fun f(x: String) = TurkishText.asciiFold(TurkishText.normalize(x)).replace("'", "")
        for (i in 0..words.size - qs.size) {
            if (qs.indices.all { j -> f(words[i + j]).startsWith(f(qs[j])) }) {
                return qs.indices.joinToString(" ") { j -> words[i + j].take(qs[j].length) }
            }
        }
        return q
    }

    private fun applyMyApps(call0: ToolCall, userText: String): ToolCall? {
        val call = if (call0.tool == "app_task" && call0.args["query"] is String)
            call0.copy(args = call0.args + ("query" to restoreQuery(call0.args["query"] as String, userText))) else call0
        val MA = com.rasto.assistant.control.MyApps
        val json = c.settings.state.value.defaultApps
        myAppsCategory(call)?.let { cat ->
            val (v, _) = MA.resolve(c.app, json, cat)
            if (v == null || v == MA.YOUTUBE_FLOW || v == MA.SMS) return null
            return call.copy(args = call.args + ("app" to "pkg:$v"))
        }
        val saidYouTube = Regex("(?i)(youtube|yutup|yutub|you tube)").containsMatchIn(userText)
        if (call.tool == "youtube" && call.args["mode"] == "play" && !saidYouTube && call.args["query"] != "__last_song__") {
            val (v, _) = MA.resolve(c.app, json, com.rasto.assistant.control.MyApps.Category.MUSIC)
            if (v != null && v != MA.YOUTUBE_FLOW && v != "com.google.android.youtube")
                return ToolCall("app_task", mapOf("app" to "pkg:$v", "kind" to "play", "query" to call.args["query"], "goal" to userText))
        }
        if (call.tool == "whatsapp_send" && call.args["_explicit"] != true && call.args["group"] != true) {
            val (v, chosen) = MA.resolve(c.app, json, com.rasto.assistant.control.MyApps.Category.MESSAGE)
            if (chosen && v != null) {
                val base = call.args - "_explicit" - "group"
                return when (v) {
                    MA.SMS, "com.google.android.apps.messaging" -> call.copy(tool = "sms_send", args = base)
                    "org.telegram.messenger" -> call.copy(tool = "telegram_send", args = base)
                    "com.whatsapp", "com.whatsapp.w4b" -> call
                    else -> com.rasto.assistant.tools.MessagingApps.ALL.firstOrNull { a -> v in a.packages }
                        ?.let { a -> call.copy(tool = "app_message", args = base + ("app" to a.key)) } ?: call
                }
            }
        }
        return call
    }

    private suspend fun execute(calls: List<ToolCall>, engine: String, userText: String? = null): AgentReply {
        val ctx = ToolContext(c.app, c, previousUserText)
        val spoken = ArrayList<String>()
        val sources = ArrayList<Source>()
        val used = ArrayList<String>()
        val infos = ArrayList<Pair<ToolCall, ToolResult>>()
        var ok = true
        var prevData: String? = null
        for ((i, rawCall) in calls.withIndex()) {
            // Önceki adımın sonucunu sonraki adıma aktar: "son mesajı oku ve Türkçeye çevir"
            var call = rawCall.copy(args = rawCall.args.mapValues { (_, v) ->
                when (v) {
                    "__previous_result__" -> prevData ?: lastData ?: c.controller.lastSpokenReply()
                    "__last_data__" -> lastData ?: c.controller.lastSpokenReply()
                    else -> v
                }
            })
            // "Uygulamalarım": uygulama adı söylenmeyen istekler seçili uygulamaya gider
            call = applyMyApps(call, userText ?: previousUserText ?: "") ?: run {
                val cat = myAppsCategory(rawCall)
                return AgentReply("${cat?.title ?: "Bu iş"} için telefonda uygun bir uygulama bulamadım. Ayarlar > Uygulamalarım'dan bir uygulama seçebilirsin.", tools = used)
            }
            // "Halini hatırını soran güzel bir mesaj yaz" → mesajı ROZA yazar (göndermeden önce yine onay sorulur)
            if (call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message") && call.args["_confirmed"] != true) {
                val m = call.args["message"] as? String
                if (m != null && MessageComposer.isComposeRequest(m)) {
                    val composed = MessageComposer.compose(c, call.args["contact"]?.toString() ?: "", m)
                    if (composed == null) {
                        pendingClarify = Pending(call.copy(args = call.args - "message"), calls.drop(i + 1), "message", emptyList())
                        return AgentReply("Bu mesajı kendim yazamadım (telefondaki yapay zekâ modeli henüz hazır değil). Ne yazmamı istediğini kelimesi kelimesine söyler misin?", expectReply = true, tools = used + call.tool)
                    }
                    call = call.copy(args = call.args + ("message" to composed) + ("_instruction" to m))
                }
            }
            used.add(call.tool)
            when (val v = c.registry.validate(call)) {
                is ToolRegistry.Validation.Bad -> { spoken.add("Bir adımı yapamadım: ${v.message}."); ok = false }
                is ToolRegistry.Validation.Ok -> {
                    if (v.tool.needsConfirmation(v.args) && !v.args.confirmed) {
                        // Aynı mesaj birden çok kişiye: tek onay sor
                        val same = calls.drop(i + 1).takeWhile { it.tool == call.tool && it.args["message"] == call.args["message"] && it.args["contact"] != null }
                        if (call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message") && same.isNotEmpty()) {
                            val names = (listOf(call) + same).map { TurkishText.stripName(it.args["contact"].toString()).replaceFirstChar { ch -> ch.uppercase(TurkishText.TR) } }
                            pendingConfirm = Pending(call, same.map { it.copy(args = it.args + ("_confirmed" to true)) } + calls.drop(i + 1 + same.size))
                            spoken.add("${names.joinToString(" ve ")} kişilerine \"${call.args["message"]}\" mesajını göndereyim mi?")
                            return AgentReply(spoken.joinToString(" "), expectReply = true, sources = sources, success = ok, engine = engine, tools = used)
                        }
                        pendingConfirm = Pending(call, calls.drop(i + 1))
                        spoken.add(v.tool.confirmationPrompt(v.args))
                        return AgentReply(spoken.joinToString(" "), expectReply = true, sources = sources, success = ok, engine = engine, tools = used)
                    }
                    val r = try { v.tool.run(ctx, v.args) } catch (e: SecurityException) {
                        ToolResult.fail("Bu işlem için gerekli izin verilmemiş.")
                    } catch (e: Exception) {
                        ToolResult.fail("Bu işlem sırasında hata oluştu: ${e.message ?: e.javaClass.simpleName}")
                    }
                    val cl = r.clarification
                    if (cl != null) {
                        pendingClarify = Pending(call, calls.drop(i + 1), cl.argName, cl.options)
                        val others = if (cl.argName == "message" && call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message"))
                            calls.drop(i + 1).takeWhile { it.tool == call.tool && it.args["message"] == null && it.args["contact"] != null } else emptyList()
                        if (others.isNotEmpty()) {
                            val names = (listOf(call) + others).map { TurkishText.stripName(it.args["contact"].toString()).replaceFirstChar { ch -> ch.uppercase(TurkishText.TR) } }
                            spoken.add("${names.joinToString(" ve ")} kişilerine ne yazayım? Söylediğin mesaj hepsine gidecek.")
                            return AgentReply(spoken.joinToString(" "), expectReply = true, sources = sources, success = ok, engine = engine, tools = used)
                        }
                        spoken.add(r.speech)
                        return AgentReply(spoken.joinToString(" "), expectReply = true, sources = sources, success = ok, engine = engine, tools = used)
                    }
                    if (r.ok && !r.data.isNullOrBlank()) { prevData = r.data; if (r.informational) lastData = r.data }
                    // Sonucu bir sonraki adımda kullanılacaksa (ör. okunup çevrilecek) yalnızca son adım konuşulur
                    val piped = calls.getOrNull(i + 1)?.args?.values?.any { it == "__previous_result__" } == true
                    if (r.speech.isNotBlank() && !piped) spoken.add(r.speech)
                    sources.addAll(r.sources)
                    if (!r.ok) ok = false
                    if (r.ok && r.informational && call.tool in summarizeTools) infos.add(call to r)
                    // Sohbet açıldı, gönder'e kullanıcı basacak: sıradaki sohbeti hemen açarsak bu ekran kaybolur → bekle
                    val next = calls.getOrNull(i + 1)
                    if (r.needsUserTap && next != null) {
                        pendingConfirm = Pending(next.copy(args = next.args + ("_confirmed" to true)), calls.drop(i + 2))
                        val who = next.args["contact"]?.toString()?.let { TurkishText.stripName(it).replaceFirstChar { ch -> ch.uppercase(TurkishText.TR) } }
                        spoken.add(if (who != null && next.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message"))
                            "Gönderince \"devam\" de, $who sohbetini açayım." else "Bitince \"devam\" de, sıradaki adıma geçeyim.")
                        return AgentReply(spoken.joinToString(" "), expectReply = true, sources = sources, success = ok, engine = engine, tools = used)
                    }
                }
            }
        }
        // Araştırma sonuçlarını yapay zekâ ile özetle (varsa)
        if (infos.isNotEmpty()) {
            val llm = c.answerLlm()
            val question = userText ?: previousUserText ?: infos.first().first.args["query"]?.toString() ?: ""
            // Telefondaki küçük model: internetten bulunmuş iyi bir cevap varsa ona dokunma
            val extractiveOk = infos.all { (_, r) -> !r.speech.startsWith("Bu soruya güvenilir") && !r.speech.startsWith("Bulduğum başlıklar") }
            if (llm != null && !(llm.onDevice && extractiveOk)) {
                try {
                    val data = infos.joinToString("\n\n") { it.second.data ?: "" }
                    val summary = if (llm.onDevice) {
                        llm.complete(
                            "Kısa ve doğru Türkçe cevap ver. Yalnızca soruyu cevapla.",
                            listOf("user" to "Bilgiler:\n${data.take(1400)}\n\nSoru: $question\nCevap (en fazla 2 cümle):")
                        ).trim()
                    } else {
                        llm.complete(
                            "Sen ROZA'sın. Aşağıdaki arama sonuçlarına dayanarak kullanıcının sorusunu sesli okunacak şekilde, en fazla 3 cümleyle, " +
                                "düz metinle yanıtla. Sonuçlar soruyla ilgisizse kendi genel bilginle kısa cevap ver; emin değilsen bilmediğini söyle. Uydurma. " +
                                "Markdown ve emoji kullanma. ${if (c.settings.state.value.language == "tr") "Türkçe yaz." else ""}",
                            listOf("user" to "Soru: $question\n\nSonuçlar:\n${data.take(2200)}")
                        ).trim()
                    }
                    if (summary.isNotBlank() && (!llm.onDevice || com.rasto.assistant.tools.WebSnippets.relevant(question, summary))) {
                        infos.forEach { (_, r) -> spoken.remove(r.speech) }
                        spoken.add(summary)
                    }
                } catch (_: Exception) { /* özet yoksa ham sonuç okunur */ }
            }
        }
        val speech = spoken.filter { it.isNotBlank() }.joinToString(" ").ifBlank { if (ok) "Tamam." else "Bunu yapamadım." }
        return AgentReply(speech, sources = sources.distinctBy { it.url }, success = ok, engine = engine, tools = used)
    }
}

package com.rasto.assistant.ai.local

import com.rasto.assistant.ai.model.ToolCall
import com.rasto.assistant.core.text.TurkishNumbers
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.tools.calc.Calculator
import com.rasto.assistant.tools.calc.UnitConverter

/**
 * İnternet ve yapay zekâ anahtarı olmadan çalışan Türkçe niyet anlama motoru.
 * Sabit cümle listesi değil: anahtar kavram + eylem + parametre çıkarımı yapar,
 * "sonra / ardından" ile bağlanmış çok adımlı komutları ayırır.
 */
class LocalIntentEngine(
    /** Cihazda bu isimde bir uygulama var mı? (Android tarafından sağlanır) */
    private val isAppName: (String) -> Boolean = { false },
) {
    data class Parse(val calls: List<ToolCall>, val confident: Boolean, val unparsed: List<String>)

    fun parse(input: String): Parse {
        val clauses = splitClauses(input)
        // "WhatsApp'tan X grubuna biz ilgilenmiyoruz. Canım yazar mısın?" → mesajın içindeki nokta cümleyi bölmesin
        if (clauses.size > 1) {
            val whole = stripPrefix(TurkishText.normalize(input.replace(Regex("[.!?;,]+(?=\\s|$)"), " ")))
            val msg = if (Regex(" (yaz|yazar mısın|yazsana|yazalım|gönder|gönderir misin|gönderelim|yolla|at|atar mısın|de|söyle|ilet)$").containsMatchIn(whole)) sendMessage(whole) else null
            if (msg != null && msg.args["message"] != null && msg.args["contact"] != null) return Parse(expandRecipients(listOf(msg)), true, emptyList())
        }
        val calls = ArrayList<ToolCall>()
        val unparsed = ArrayList<String>()
        for (c in clauses) {
            // Cihaz operatörü: galeri/müzik/dosya, paylaşım, kamera (bir cümleden birden çok adım)
            val dev = DeviceIntents.parse(c)
            if (dev != null) { calls.addAll(dev); continue }
            val chain = translateChain(c)
            if (chain != null) { calls.addAll(chain); continue }
            // "YouTube'u aç ve müzik çal": "ve" ile bağlı iki komut (her parça tek başına komutsa)
            if (clauses.size > 1 && c.contains(" ve ")) {
                val parts = c.split(" ve ").map { it.trim() }.filter { it.isNotBlank() }
                val sub = parts.map { DeviceIntents.parse(it) ?: listOfNotNull(parseClause(it)?.takeIf { p -> p.args["_fallback"] != true }) }
                // "şarkıyı bul ve oynat" gibi tek fiilli ikinci parça ayrı komut değildir
                if (parts.size > 1 && parts.all { it.split(' ').size >= 2 } && sub.all { it.isNotEmpty() }) { sub.forEach { calls.addAll(it) }; continue }
            }
            val call = parseClause(c)
            // Çok cümleli komutlarda tanınmayan cümle ("birazdan çıkacağım") aramaya gönderilmez
            if (call != null && call.args["_fallback"] == true && clauses.size > 1) { if (!isFiller(c)) unparsed.add(c); continue }
            if (call != null) calls.add(call) else if (!isFiller(c)) unparsed.add(c)
        }
        // "X ve Y" gibi bağlaçlı ama ayrılmamış cümleleri dene
        if (calls.isEmpty() && clauses.size == 1 && clauses[0].contains(" ve ")) {
            val parts = clauses[0].split(" ve ")
            val sub = parts.mapNotNull { parseClause(it) }
            if (sub.size == parts.size) return Parse(sub, true, emptyList())
        }
        val expanded = expandRecipients(calls)
        calls.clear(); calls.addAll(expanded)
        // "YouTube'u aç, sonra şarkıyı oynat" → yalnızca oynat (uygulama zaten açılacak)
        if (calls.any { it.tool == "youtube" && it.args["mode"] == "play" }) calls.removeAll { it.tool == "open_app" && (it.args["name"] as? String)?.contains("youtube") == true }
        val confident = calls.isNotEmpty() && unparsed.isEmpty() && calls.none { it.args["_fallback"] == true }
        return Parse(calls, confident, unparsed)
    }

    /** Birden çok alıcı: "Ercan'a ve Bekir'e günaydın yaz" → iki ayrı mesaj */
    private fun expandRecipients(calls: List<ToolCall>): List<ToolCall> {
        val expanded = ArrayList<ToolCall>()
        for (call in calls) {
            val who = call.args["contact"] as? String
            if (call.tool in setOf("whatsapp_send", "sms_send", "telegram_send", "app_message") && who != null && Regex(" (ve|hem de|ile) |, ").containsMatchIn(who)) {
                who.split(Regex(",| ve | hem de | hem | ile ")).map { it.trim().replace(Regex("'(y[ae]|n[ae]|[ae])$"), "") }.filter { it.isNotBlank() }
                    .forEach { n -> expanded.add(call.copy(args = call.args + ("contact" to cleanName(n)))) }
            } else expanded.add(call)
        }
        return expanded
    }

    private val timeUnits = setOf("dakika", "saat", "saniye", "gün", "hafta", "dk")

    fun splitClauses(input: String): List<String> =
        input.split(Regex("(?:(?<!\\d)\\.|[!?;])+(?=\\s|$)|\\n")).filter { it.isNotBlank() }.flatMap { splitSentence(it) }.flatMap { splitSocial(it) }

    /** "instagram'daki beğenileri analiz et tiktoktaki son videom nasıl" → iki ayrı istek */
    private fun splitSocial(c: String): List<String> {
        val ig = Regex("(instagram|instegram|ınstagram|insta)").find(c)
        val tt = Regex("(tiktok|tik tok|tiktak)").find(c)
        if (ig == null || tt == null) return listOf(c)
        val cut = maxOf(ig.range.first, tt.range.first)
        val a = c.substring(0, cut).trim(); val b = c.substring(cut).trim()
        return if (a.split(' ').size >= 2 && b.split(' ').size >= 2) listOf(a, b) else listOf(c)
    }

    private fun splitSentence(input: String): List<String> {
        val t = stripPrefix(TurkishText.normalize(input))
        val tokens = t.split(' ').filter { it.isNotBlank() }
        val out = ArrayList<String>()
        val cur = ArrayList<String>()
        var i = 0
        while (i < tokens.size) {
            val tk = tokens[i]
            val prev = tokens.getOrNull(i - 1)
            val isBoundary = (tk == "sonra" || tk == "ardından" || tk == "akabinde") &&
                (prev == null || prev !in timeUnits && TurkishNumbers.wordValue(prev) == null && prev != "yarım") &&
                cur.isNotEmpty()
            if (isBoundary) {
                if (cur.lastOrNull() == "ve" || cur.lastOrNull() == "daha") cur.removeAt(cur.size - 1)
                if (cur.isNotEmpty()) out.add(cur.joinToString(" "))
                cur.clear()
                i++
                while (i < tokens.size && tokens[i] in setOf("da", "de", "ise", "bir", "ayrıca")) {
                    if (tokens[i] == "bir" && tokens.getOrNull(i + 1) != "de") break
                    i++
                }
                continue
            }
            cur.add(tk); i++
        }
        if (cur.isNotEmpty()) out.add(cur.joinToString(" "))
        return out.map { stripPrefix(it) }.filter { it.isNotBlank() }
    }

    private fun stripPrefix(s: String): String {
        var t = s.trim()
        val prefixes = listOf("roza", "hey roza", "lütfen", "acaba", "şimdi", "hemen", "bir de", "bi de", "bi", "ayrıca", "tamam")
        var changed = true
        while (changed) {
            changed = false
            for (p in prefixes) {
                if (t == p) return ""
                if (t.startsWith("$p ")) { t = t.removePrefix("$p ").trim(); changed = true }
            }
        }
        return t.removeSuffix(" lütfen").removeSuffix(" roza").trim()
    }

    private fun isFiller(c: String): Boolean {
        val fillers = listOf("dışarı çıkacağım", "birazdan", "geldim", "evdeyim", "yorgunum", "işteyim", "şey", "hmm", "eee")
        return fillers.any { c.contains(it) } && c.split(' ').size <= 6
    }

    private fun has(c: String, vararg words: String) = words.any { c.contains(it) }
    private fun word(c: String, vararg words: String): Boolean {
        val ws = c.split(' ')
        return words.any { w -> if (w.contains(' ')) c.contains(w) else ws.contains(w) }
    }

    private fun percent(c: String): Int? {
        Regex("(?:yüzde|%) ?(\\d{1,3})").find(c)?.let { return it.groupValues[1].toInt().coerceIn(0, 100) }
        val tokens = c.split(' ')
        val yi = tokens.indexOf("yüzde")
        if (yi >= 0) TurkishNumbers.parseAt(tokens, yi + 1)?.let { return it.first.toInt().coerceIn(0, 100) }
        Regex("(\\d{1,3})'?(?:e|a|ye|ya)? (?:ayarla|getir|yap|çek|indir|çıkar)").find(c)?.let { return it.groupValues[1].toInt().coerceIn(0, 100) }
        return null
    }

    fun parseClause(raw: String): ToolCall? {
        val c = stripPrefix(TurkishText.normalize(raw))
        socialCall(c)?.let { return it }
        studioCall(c)?.let { return it }
        appTaskCall(c)?.let { return it }
        myAppsCall(c, raw)?.let { return it }
        if (c.isBlank()) return null

        // 1) Asistan kontrolü
        if (Regex("^(sus|dur|yeter|kes|sessiz ol|konuşmayı kes|tamam yeter|sus artık)$").matches(c)) return ToolCall("assistant_control", mapOf("action" to "stop_speaking"))
        if (has(c, "dinlemeyi bırak", "dinlemeyi kapat", "dinlemeyi durdur", "kendini kapat", "rozayı kapat", "roza kapan", "uykuya geç", "dinlemeyi sonlandır"))
            return ToolCall("assistant_control", mapOf("action" to "disable"))
        if (has(c, "tekrarla", "tekrar söyle", "ne dedin", "bir daha söyle")) return ToolCall("assistant_control", mapOf("action" to "repeat"))

        // 2) Saat / tarih
        if (Regex("^(saat kaç|şu an saat kaç|saati söyle|saat ne)").containsMatchIn(c) || c == "saat") return ToolCall("time_date", mapOf("what" to "time"))
        if (has(c, "günlerden ne", "bugün hangi gün", "bugünün tarihi", "tarih ne", "ayın kaçı", "bugün ayın", "hangi gündeyiz", "tarihi söyle"))
            return ToolCall("time_date", mapOf("what" to "date"))

        // 2b) Ekran / gezinme eylemleri (erişilebilirlik)
        screenAction(c)?.let { return ToolCall("screen_action", mapOf("action" to it)) }

        // 2c) Ajanda, sıradaki alarm
        if (has(c, "sıradaki alarm", "alarmım kaçta", "alarm kurulu mu", "alarmlarımı kontrol", "alarmımı kontrol", "kurulu alarm")) return ToolCall("agenda", mapOf("day" to "next_alarm"))
        if (Regex("(bugün|yarın|yarınki|bugünkü) (neler var|ne var|planım|programım|işlerim|ajandam|neler yapacağım)").containsMatchIn(c) ||
            has(c, "takvimimde ne var", "takvimimde neler", "hatırlatıcılarım neler", "hatırlatıcılarımı söyle", "planım ne", "programım ne")) {
            return ToolCall("agenda", mapOf("day" to if (has(c, "yarın")) "tomorrow" else "today"))
        }

        // 2d) Yapılacaklar
        if (Regex("(yapılacaklar|görevlerim|görev listem|yapılacak işler)").containsMatchIn(c)) {
            if (has(c, "temizle", "hepsini sil", "boşalt")) return ToolCall("todo", mapOf("action" to "clear"))
            Regex("^(.+?) (?:yapılacaklar(?:ıma|a)?|yapılacaklar listeme|yapılacaklar listesine|görevlerime|görev listeme) (?:ekle|yaz|kaydet)$").find(c)?.let { return ToolCall("todo", mapOf("action" to "add", "text" to it.groupValues[1])) }
            Regex("^(?:yapılacaklar(?:ıma|a)?|yapılacaklar listeme|görevlerime|görev listeme) (.+?) (?:ekle|yaz|kaydet)$").find(c)?.let { return ToolCall("todo", mapOf("action" to "add", "text" to it.groupValues[1])) }
            Regex("^(.+?)'?(?:y[ıiuü]|[ıiuü])? (?:yapılacaklardan|listeden|görevlerden) (?:sil|çıkar)$").find(c)?.let { return ToolCall("todo", mapOf("action" to "done", "text" to it.groupValues[1])) }
            return ToolCall("todo", mapOf("action" to "list"))
        }
        Regex("^(.+?) (?:görevini|işini) (?:tamamla|tamamladım|bitirdim|sil|yaptım)$").find(c)?.let { return ToolCall("todo", mapOf("action" to "done", "text" to it.groupValues[1])) }

        // 2e) Bildirimler (WhatsApp'a özel değil, hepsi)
        if (has(c, "bildirim") && !has(c, "bildirim ayar", "bildirim sesi", "bildirim panel", "bildirim çubuğ")) {
            when {
                has(c, "temizle", "sil", "kaldır") -> return ToolCall("notifications", mapOf("action" to "clear"))
                has(c, "özetle", "özet") -> return ToolCall("notifications", mapOf("action" to "summary"))
                has(c, "oku", "var mı", "göster", "neler", "ne var", "söyle") -> return ToolCall("notifications", mapOf("action" to "read"))
            }
        }

        // 2f) Hafızadan hatırlama
        if (has(c, "hatırlıyor musun", "hatırlıyormusun", "hatırlıyor mısın", "unutmadın", "ne söylemiştim", "ne demiştim")) {
            val q = c.replace(Regex("(hatırlıyor musun|hatırlıyormusun|hatırlıyor mısın|unutmadın değil mi|unutmadın|ne söylemiştim|ne demiştim|benim|bana)"), " ").replace(Regex("\\s+"), " ").trim()
            return ToolCall("memory", mapOf("action" to "recall", "text" to q.ifBlank { null }))
        }

        // 2g) Web sayfası özeti
        if (has(c, "özetle", "özetler misin") && (has(c, "sayfa", "link", "bağlantı", "makale", "haberi", "http") || raw.contains("http"))) {
            val url = Regex("https?://\\S+").find(raw)?.value
            return ToolCall("web_page", mapOf("url" to url))
        }

        // 2h) Takvim
        if (has(c, "takvime", "takvimime", "etkinlik ekle", "etkinlik oluştur", "randevu ekle", "toplantı ekle", "randevusu ekle", "toplantısı ekle", "randevusu oluştur")) {
            val ts = TimeParser.parse(c)
            var title = c
            ts?.matchedText?.takeIf { it.isNotBlank() }?.let { title = title.replace(it, " ") }
            title = title.replace(Regex("(?<![\\p{L}])(takvime|takvimime|etkinlik|olarak|ekle|oluştur|kaydet|yarın|bugün|sabah|akşam|öğlen|öğleden sonra|gece|saat|için|bir|diye)(?![\\p{L}])"), " ")
                .replace(Regex("\\s+"), " ").trim().ifBlank { if (has(c, "toplantı")) "Toplantı" else if (has(c, "randevu")) "Randevu" else "Etkinlik" }
            val args = HashMap<String, Any?>()
            args["title"] = title
            if (ts?.inMinutes != null) args["in_minutes"] = ts.inMinutes
            else if (ts?.hour != null) {
                // Etkinliklerde "saat 3" çoğunlukla öğleden sonradır (sabah/gece denmediyse)
                val h = if (ts.hour in 1..6 && !has(c, "sabah", "gece")) ts.hour + 12 else ts.hour
                args["hour"] = h; args["minute"] = ts.minute ?: 0; args["day"] = if (ts.dayOffset == 1) "tomorrow" else "today"
            }
            else if (has(c, "yarın")) args["day"] = "tomorrow"
            return ToolCall("calendar_add", args)
        }

        // 2h2) WhatsApp cevap taslağı
        Regex("^(.+?)'?(?:y[ae]|n[ae]|[ae]) (?:bir )?(?:cevap|yanıt) (?:yaz|ver|hazırla|taslağı hazırla|taslağı yaz|gönder)$").find(c)?.let {
            if (!has(it.groupValues[1], "soru")) return ToolCall("whatsapp_draft", mapOf("contact" to cleanName(it.groupValues[1])))
        }
        Regex("^(.+?)'?(?:n[ıiuü]n|[ıiuü]n) mesajına (?:cevap|yanıt) (?:yaz|ver|hazırla)$").find(c)?.let { return ToolCall("whatsapp_draft", mapOf("contact" to cleanName(it.groupValues[1]))) }

        // 2i) SMS
        smsCall(c)?.let { return it }

        // 3) Notlar ve hafıza (alarm/hatırlatıcıdan önce kontrol edilir)
        if (Regex("(notlarımı|notları|kayıtlı notlar|notlarım)").containsMatchIn(c) && has(c, "göster", "oku", "listele", "neler", "ne var", "aç")) {
            return ToolCall("notes", mapOf("action" to "list"))
        }
        if (has(c, "notları sil", "notlarımı sil", "tüm notları sil")) return ToolCall("notes", mapOf("action" to "clear"))
        Regex("^(?:not al|not et|nota ekle|not yaz)[: ]+(.+)$").find(c)?.let { return ToolCall("notes", mapOf("action" to "add", "text" to it.groupValues[1])) }
        Regex("^(.+?) (?:diye |şeklinde )?(?:not al|not et|nota ekle|not olarak kaydet)$").find(c)?.let { return ToolCall("notes", mapOf("action" to "add", "text" to it.groupValues[1])) }

        // "bunu hatırla, annemin doğum günü 5 mayıs"
        Regex("^(?:bunu |şunu )?(?:hatırla|unutma|kaydet|aklında tut)[,:]? (.{6,})$").find(c)?.let { if (!has(c, "hatırlat")) return ToolCall("memory", mapOf("action" to "remember", "text" to it.groupValues[1])) }
        if (has(c, "hakkımda ne biliyorsun", "neyi hatırlıyorsun", "neleri hatırlıyorsun", "hafızanda ne var", "ne hatırlıyorsun", "kayıtlı bilgilerim"))
            return ToolCall("memory", mapOf("action" to "list"))
        if (has(c, "her şeyi unut", "tüm hafızayı sil", "hafızanı sil", "hafızayı temizle")) return ToolCall("memory", mapOf("action" to "forget_all"))
        if (c == "bunu hatırla" || c == "bunu unutma" || c == "bunu kaydet") return ToolCall("memory", mapOf("action" to "remember", "text" to "__previous__"))
        Regex("^(.+?) (?:unut|hafızandan sil)$").find(c)?.let { return ToolCall("memory", mapOf("action" to "forget", "text" to it.groupValues[1])) }
        if (!has(c, "hatırlat")) {
            Regex("^(.+?) (?:hatırla|unutma|aklında tut|kaydet)$").find(c)?.let {
                if (!has(it.groupValues[1], "not")) return ToolCall("memory", mapOf("action" to "remember", "text" to it.groupValues[1].removeSuffix(" bunu").removeSuffix(" diye")))
            }
            if (c.startsWith("benim ") && c.split(' ').size >= 4 && !has(c, "numaram", "mesaj", "telefonum kaç"))
                return ToolCall("memory", mapOf("action" to "remember", "text" to raw.trim()))
        }

        // 3b) Telefon modları (gece modu, sessiz, titreşim, rahatsız etmeyin)
        modeCall(c)?.let { return it }

        // 4) Fener
        if (has(c, "fener", "flaş", "flash", "ışığı yak", "ışığını yak", "ışığı kapat", "ışığı söndür", "ışığı aç", "telefonun ışığı", "telefonun ışığını", "lambayı", "lamba")) {
            val state = when {
                has(c, "açık mı", "durum", "yanıyor mu") -> "status"
                has(c, "kapat", "söndür", "kapa") -> "off"
                else -> "on"
            }
            return ToolCall("flashlight", mapOf("state" to state))
        }

        // 5) Alarm / zamanlayıcı / hatırlatıcı
        if (word(c, "alarm", "alarmı", "alarmını", "alarma") || c.contains("alarm kur") || c.contains("beni uyandır") || Regex("(^| )uyandır(ır mısın|sana)?( beni)?$").containsMatchIn(c)) {
            if (has(c, "alarm sesi")) return volumeCall(c, "alarm")
            val ts = TimeParser.parse(c)
            val args = HashMap<String, Any?>()
            if (ts?.inMinutes != null) args["in_minutes"] = ts.inMinutes
            else if (ts?.hour != null) { args["hour"] = ts.hour; args["minute"] = ts.minute ?: 0; if (ts.dayOffset == 1) args["day"] = "tomorrow" }
            else if (has(c, "yarın")) args["day"] = "tomorrow"
            return ToolCall("alarm", args)
        }
        if (has(c, "zamanlayıcı", "geri sayım", "sayaç", "kronometre", "timer") || Regex("^\\S+ (dakika|saniye|dk|sn) (say|tut|kur)$").containsMatchIn(c)) {
            val ts = TimeParser.parse(c.replace("lık", " sonra").replace("lik", " sonra"))
            val secs = ts?.inMinutes?.let { it * 60 }
                ?: Regex("(\\d+) ?(saniye|sn)").find(c)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(\\d+) ?(dakika|dk)").find(c)?.groupValues?.get(1)?.toIntOrNull()?.let { it * 60 }
                ?: TimeParser.parse(c.replace(Regex(" (say|tut|kur)$"), "") + " sonra")?.inMinutes?.let { it * 60 }
            return ToolCall("timer", mapOf("seconds" to secs))
        }
        if (has(c, "hatırlat")) {
            val ts = TimeParser.parse(c)
            var text = c
            ts?.matchedText?.takeIf { it.isNotBlank() }?.let { text = text.replace(it, " ") }
            text = text.replace(Regex("(?<![\\p{L}\\d])(bana|beni|hatırlat|hatırlatır mısın|hatırlatsana|diye|yarın|bugün|sabah|akşam|öğlen|gece|saat|sonra|lütfen)(?![\\p{L}\\d])"), " ")
                .replace(Regex("\\s+"), " ").trim()
            val args = HashMap<String, Any?>()
            args["text"] = text.ifBlank { "Hatırlatma" }
            if (ts?.inMinutes != null) args["in_minutes"] = ts.inMinutes
            else if (ts?.hour != null) { args["hour"] = ts.hour; args["minute"] = ts.minute ?: 0; args["day"] = if (ts.dayOffset == 1) "tomorrow" else "today" }
            return ToolCall("reminder", args)
        }

        // 5a) Son dinlenen şarkı
        if (has(c, "son dinlediğim", "son açtığın", "son çaldığın", "en son dinlediğim", "aynı şarkıyı", "o şarkıyı tekrar", "şarkıyı tekrar aç", "tekrar çal")) {
            return ToolCall("youtube", mapOf("query" to "__last_song__", "mode" to "play"))
        }

        // 5b) Açıkça şarkı/müzik isteniyorsa (ses komutu değil) doğrudan YouTube
        val songWord = Regex("(?<![\\p{L}])(şarkı|şarkısı|şarkısını|şarkıyı|şarkılar|şarkıları|türkü|türküsü|türküsünü|klip|klibi|klibini|albüm|albümü|albümünü|parçası|parçasını)(?![\\p{L}])").containsMatchIn(c)
        val playVerb = Regex("(?<![\\p{L}])(aç|açar mısın|çal|çalar mısın|oynat|dinlet|koy|aç bakalım|dinlemek istiyorum)(?![\\p{L}])").containsMatchIn(c)
        val volumeWord = Regex("(?<![\\p{L}])(ses|sesi|sesini|sesin|volume)(?![\\p{L}])").containsMatchIn(c)
        if (songWord && playVerb && !volumeWord && !has(c, "youtube", "yutup")) {
            val q = c.replace(Regex("(?<![\\p{L}\\d])(aç|açar mısın|çal|çalar mısın|oynat|dinlet|koy|bakalım|dinlemek istiyorum|bana|bir|biraz|şu)(?![\\p{L}\\d])"), " ").replace(Regex("\\s+"), " ").trim()
            return ToolCall("youtube", mapOf("query" to cleanSongQuery(q), "mode" to "play", "random" to has(c, "rastgele", "herhangi", "rasgele", "karışık")))
        }

        // 6) Ses (ekran ışığı/parlaklık cümleleri sese gitmez)
        if (isVolume(c) && !has(c, "ekran", "parlak")) {
            val stream = when {
                has(c, "zil", "arama sesi", "telefon sesi") -> "ring"
                has(c, "alarm") -> "alarm"
                has(c, "bildirim") -> "notification"
                has(c, "görüşme") -> "call"
                else -> "media"
            }
            return volumeCall(c, stream)
        }

        // 7) Parlaklık
        if (has(c, "parlaklık", "parlaklığı", "ekran ışığı", "ekranın ışığı", "ekranın parlaklığı", "ekranı karart", "ekranı aydınlat", "ekran parlak", "ekranı parlat") || Regex("ekranı (biraz |daha |tamamen |full |sonuna kadar )?(karart|aydınlat|parlat)").containsMatchIn(c)) {
            val action = when {
                has(c, "otomatik") -> "auto"
                percent(c) != null -> "set"
                has(c, "en düşü", "en aza", "minimum") || (has(c, "tamamen", "full", "sonuna kadar") && (KIS.containsMatchIn(c) || has(c, "karart", "azalt", "düşür"))) -> "min"
                has(c, "sonuna kadar", "en yükse", "maksimum", "tam parlak", "tamamen", "full", "fulle", "son ses", "en parlak", "tam aç", "yüzde yüz") -> "max"
                KIS.containsMatchIn(c) || has(c, "azalt", "düşür", "karart", "daha az", "kapat") -> "down"
                has(c, "artır", "yükselt", "aç", "aydınlat", "parlat", "daha çok") -> "up"
                else -> "status"
            }
            return ToolCall("brightness", mapOf("action" to action, "level" to percent(c)))
        }

        // 8) Medya kontrolü
        if (Regex("(sonraki (şarkı|parça|video)|sonrakine geç|şarkıyı geç|parçayı geç|diğer şarkı|sıradaki şarkı)").containsMatchIn(c)) return ToolCall("media_control", mapOf("action" to "next"))
        if (Regex("(önceki (şarkı|parça|video)|öncekine dön|bir önceki)").containsMatchIn(c)) return ToolCall("media_control", mapOf("action" to "previous"))
        if (Regex("^(müziği|şarkıyı|videoyu|medyayı|çalanı|oynatmayı)? ?(durdur|duraklat|beklet)$").matches(c) || has(c, "müziği durdur", "müziği kapat", "şarkıyı durdur", "videoyu durdur", "müziği duraklat"))
            return ToolCall("media_control", mapOf("action" to "pause"))
        if (has(c, "müziğe devam", "devam ettir", "kaldığı yerden", "müziği devam", "şarkıya devam", "oynatmaya devam") || c == "devam et" || c == "oynat")
            return ToolCall("media_control", mapOf("action" to "play"))

        // 9) Bağlantılar
        if (has(c, "bluetooth", "blutut", "blutus", "bluetut", "bluetoot")) {
            val action = when {
                has(c, "eşleş", "bağlı cihaz", "kayıtlı cihaz", "hangi cihaz") -> "paired"
                has(c, "açık mı", "durum", "bağlı mı", "bağlı mıyım") -> "status"
                has(c, "kapat", "kapa") -> "off"
                has(c, "ayar") -> "settings"
                has(c, "aç", "etkinleştir", "çalıştır") -> "on"
                else -> "status"
            }
            return ToolCall("bluetooth", mapOf("action" to action))
        }
        if (has(c, "wifi", "wi fi", "wi-fi", "vayfay", "kablosuz ağ", "kablosuz internet", "kablosuz")) {
            val action = when {
                has(c, "bağlı mı", "açık mı", "durum", "bağlı mıyım", "hangi ağ") -> "status"
                has(c, "kapat", "kapa") -> "off"
                has(c, "ayar") -> "settings"
                has(c, "aç", "bağlan", "etkinleştir") -> "on"
                else -> "status"
            }
            return ToolCall("wifi", mapOf("action" to action))
        }
        if (has(c, "mobil veri", "hücresel veri", "mobil internet", "mobil ağ") || Regex("^interneti(mi)? (aç|kapat)$").containsMatchIn(c)) {
            return ToolCall("mobile_data", mapOf("action" to if (has(c, "durum", "açık mı", "bağlı mı")) "status" else "settings"))
        }
        if (has(c, "internet var mı", "internete bağlı mı", "internet bağlantısı", "internetim var mı", "bağlantı durumu"))
            return ToolCall("system_info", mapOf("topic" to "network"))
        if (has(c, "uçak mod")) {
            return ToolCall("airplane_mode", mapOf("action" to if (has(c, "açık mı", "durum")) "status" else "settings"))
        }

        // 10) Pil / depolama / sistem
        if (has(c, "pil tasarruf", "güç tasarruf")) return ToolCall("open_settings", mapOf("page" to "battery_saver"))
        if (has(c, "pil tüketimi", "pil kullanımı", "pili ne", "pili kim", "şarjı ne bitiriyor", "pil neden")) return ToolCall("battery_info", mapOf("detail" to "usage"))
        if (PIL.containsMatchIn(c) || has(c, "şarj", "batarya")) return ToolCall("battery_info", mapOf("detail" to if (has(c, "sağlı", "sıcaklı")) "health" else "level"))
        if (has(c, "önbellek", "cache")) return ToolCall("open_settings", mapOf("page" to "storage"))
        if (has(c, "depolama", "boş alan", "kaç gb", "ne kadar yer", "telefonun hafızası", "hafızada ne kadar", "dolu alan", "kullanılan alan"))
            return ToolCall("storage_info", emptyMap())
        if (has(c, "android sürüm", "hangi android", "android versiyon", "sürümüm")) return ToolCall("system_info", mapOf("topic" to "android"))
        if (has(c, "cihaz model", "telefonun model", "hangi telefon", "telefonun markası", "modelim")) return ToolCall("system_info", mapOf("topic" to "model"))
        if (Regex("(?<![\\p{L}\\d])(ram|ram'i|ramim|ramım|ram'im)(?![\\p{L}\\d])").containsMatchIn(c) || has(c, "bellek kullan")) return ToolCall("system_info", mapOf("topic" to "ram"))
        if (has(c, "sistem bilgi", "telefon bilgi", "cihaz bilgi")) return ToolCall("system_info", mapOf("topic" to "all"))

        // 11) Ayar kısayolları
        settingsPage(c)?.let { return ToolCall("open_settings", mapOf("page" to it)) }

        // 12a) "Ercan ne yazmış", "kim yazmış", "bana ne gelmiş"
        Regex("^(?:(.+?) )?(?:ne yazmış|neler yazmış|ne yazdı|ne demiş)$").find(c)?.let { m0 ->
            val who = m0.groupValues[1].replace(Regex("(whatsapp|vatsap)'?(tan|dan|ta|da)?"), "").trim().takeIf { it.isNotBlank() && it !in setOf("bana", "en son", "son") }
            return ToolCall("whatsapp_read", mapOf("contact" to who?.let { cleanName(it) }, "count" to 1))
        }
        if (Regex("^(kim yazmış|kim yazdı|bana ne gelmiş|bana kim yazmış|(whatsapp|vatsap)'?(tan|dan)? (bana )?ne gelmiş|yeni mesaj var mı|mesaj var mı)$").containsMatchIn(c))
            return ToolCall("whatsapp_read", mapOf("count" to 1))
        // 12) WhatsApp okuma
        if (has(c, "whatsapp", "vatsap", "watsap", "wotsap", "mesaj")) {
            val from = Regex("^(.+?)'?(?:dan|den|tan|ten|nden|ndan) (?:mesaj|whatsapp|yeni mesaj|ne yazmış|ne gelmiş|bir şey gelmiş)").find(c)?.groupValues?.get(1)
            val isRead = has(c, "oku", "var mı", "göster", "kimden", "son mesaj", "ne yazmış", "gelmiş mi", "geldi mi", "mesajlarım")
            if (isRead && !has(c, " yaz", "gönder", "at ", "çevir", "tercüme")) {
                return ToolCall("whatsapp_read", mapOf("contact" to from?.let { cleanName(it) }, "count" to if (has(c, "mesajları", "mesajlarım", "tüm")) 5 else 1))
            }
        }

        // 13) Rehber ve arama
        if (Regex("(son ara(dığım|yan|nan)|beni kim aradı|kim aradı|kimler aradı|beni arayan|cevapsız arama|arama geçmiş|son aramalar)").containsMatchIn(c))
            return ToolCall("call_log", mapOf("count" to if (has(c, "kişi", "kimdi")) 1 else 3))
        Regex("^(.+?)(?:'?n[ıiuü]n|'?[ıiuü]n|'?y[ıiuü]n) (?:numarası|numarasını|telefon numarası|telefonu|numarası ne|numarası kaç)").find(c)?.let {
            return ToolCall("contact_lookup", mapOf("name" to cleanName(it.groupValues[1])))
        }
        if (!has(c, "youtube", "internet", "google", "web", "harita", "rehberde ara", "dosya", "araştır")) {
            Regex("^(.+?) (?:ara|arar mısın|arasana|arayalım|arayın|aramak istiyorum|çaldır|telefonla ara|ile görüş|ile görüşmek istiyorum)$").find(c)?.let {
                val name = it.groupValues[1].removePrefix("telefonla ").removeSuffix(" telefonla")
                if (name.isNotBlank() && !name.startsWith("bir şey") && name.split(' ').size <= 4) {
                    val num = Regex("^[+\\d ]{5,}$").matches(name)
                    return ToolCall("phone_call", if (num) mapOf("number" to name.replace(" ", "")) else mapOf("contact" to cleanName(name)))
                }
            }
        }

        // 14) WhatsApp gönderme
        sendMessage(c)?.let { return it }

        // 15) Çeviri
        translate(c)?.let { return it }

        // 16) Döviz
        currency(c)?.let { return it }

        // 17) Birim / hesap
        UnitConverter.parse(c)?.let { (v, f, t) -> return ToolCall("unit_convert", mapOf("value" to v, "from" to f, "to" to t)) }
        if (Calculator.looksLikeMath(c) || has(c, "hesapla", "kaç eder")) {
            return ToolCall("calculator", mapOf("expression" to Calculator.toExpression(c)))
        }

        // 18) Hava durumu
        if (has(c, "dışarısı soğuk", "dışarısı sıcak", "dışarı soğuk", "dışarı sıcak", "mont giy", "şemsiye alayım", "hava durumu", "hava nasıl", "havalar nasıl", "yağmur yağacak", "yağmur var mı", "kar yağacak", "şemsiye", "kaç derece", "hava sıcak", "hava soğuk", "sıcaklık kaç", "hava ne") ||
            (word(c, "hava", "havası") && !has(c, "hava yolu", "havalimanı", "hava kuvvet"))) {
            val city = Regex("^(?:.*? )?([a-zçğıöşü]+)'?(?:da|de|ta|te|daki|deki|nda|nde) (?:hava|yarın hava|bugün hava|yağmur)").find(c)?.groupValues?.get(1)
                ?: Regex("hava durumu ([a-zçğıöşü]+)$").find(c)?.groupValues?.get(1)
            val cityClean = city?.takeIf { it !in setOf("bugün", "yarın", "şu", "burada", "dışarı", "dışarıda", "evde", "akşam", "sabah", "hafta", "sonu") }
            return ToolCall("weather", mapOf("city" to cityClean, "day" to if (has(c, "yarın")) "tomorrow" else if (has(c, "hafta")) "week" else "today"))
        }

        // 19) Haberler
        if (has(c, "haber", "gündem", "neler oldu", "son dakika", "ne olmuş", "ne var ne yok")) {
            val topic = when {
                has(c, "teknoloji") -> "teknoloji"; has(c, "spor", "maç", "futbol") -> "spor"; has(c, "ekonomi", "borsa", "piyasa") -> "ekonomi"
                has(c, "dünya") -> "dünya"; has(c, "bilim") -> "bilim"; has(c, "sağlık") -> "sağlık"; has(c, "yapay zeka", "yapay zekâ") -> "yapay zeka"
                else -> null
            }
            return ToolCall("news", mapOf("topic" to topic))
        }

        // 20) Navigasyon
        Regex("^(.+?)'?(?:y[ae]|[ae]|n[ae]) (?:yol tarifi|git|gidelim|götür|nasıl giderim|nasıl gidilir|navigasyon|rota)").find(c)?.let {
            return ToolCall("navigation", mapOf("destination" to it.groupValues[1], "mode" to "navigate"))
        }
        Regex("(?:yol tarifi|navigasyon|rota)(?: başlat| aç| ver)? (.+)$").find(c)?.let {
            return ToolCall("navigation", mapOf("destination" to it.groupValues[1].removeSuffix(" için"), "mode" to "navigate"))
        }
        Regex("(?:en yakın|yakındaki|yakınımdaki|yakınlardaki|civardaki) (.+?)(?: nerede| göster| bul| hangisi| var mı)?$").find(c)?.let {
            return ToolCall("navigation", mapOf("destination" to it.groupValues[1], "mode" to "nearby"))
        }
        Regex("^(?:haritada|haritalarda) (.+?)(?: göster| aç| bul)?$").find(c)?.let { return ToolCall("navigation", mapOf("destination" to it.groupValues[1], "mode" to "show")) }
        Regex("^(.+?)'?(?:y[ıi]|[ıi]) haritada (?:göster|aç|bul)$").find(c)?.let { return ToolCall("navigation", mapOf("destination" to it.groupValues[1], "mode" to "show")) }

        // 21) Dosyalar
        if (has(c, "pdf", "dosya", "indirilen", "belge", "büyük dosya", "indirdiğim")) {
            val type = when {
                has(c, "pdf") -> "pdf"; has(c, "indiri", "indirdiğim") -> "download"; has(c, "büyük") -> "large"
                has(c, "fotoğraf", "resim", "görsel") -> "image"; has(c, "video") -> "video"; has(c, "ses kaydı", "müzik dosya") -> "audio"
                has(c, "belge", "word", "excel") -> "document"; else -> "any"
            }
            val q = Regex("(.+?) (?:adlı|isimli|diye) (?:dosya|pdf|belge)").find(c)?.groupValues?.get(1)
                ?: Regex("^(.+?) (?:dosyasını|pdfini|pdf'ini|belgesini) (?:bul|aç|göster)").find(c)?.groupValues?.get(1)
            val action = when { has(c, "sil") -> "delete"; has(c, "paylaş", "gönder") -> "share"; has(c, " aç") && q != null -> "open"; else -> "find" }
            return ToolCall("file_search", mapOf("type" to type, "query" to q?.takeIf { it !in setOf("son", "tüm", "bütün", "benim") }, "action" to action))
        }

        // 22) YouTube
        if (has(c, "youtube", "yutup", "yutub", "you tube", "yotube")) {
            var q = c.replace(Regex("(youtube|yutup|yutub|you tube|yotube)('?[a-zçğıöşü]*)?"), " ")
            val mode = if (has(c, " ara", "bul", "listele") && !has(c, " aç", "çal", "oynat", "dinlet", "izlet")) "search" else "play"
            q = q.replace(Regex("(?<![\\p{L}\\d])(aç|çal|oynat|dinlet|izlet|ara|bul|başlat|bana|bir|şu|şunu|üzerinden|uygulamasını|uygulaması|bak)(?![\\p{L}\\d])"), " ").replace(Regex("\\s+"), " ").trim()
            if (q.isBlank() && has(c, "aç")) return ToolCall("open_app", mapOf("name" to "youtube"))
            return ToolCall("youtube", mapOf("query" to cleanSongQuery(q), "mode" to mode, "random" to has(c, "rastgele", "herhangi", "rasgele", "karışık")))
        }

        // 23) Uygulama açma
        Regex("^(.+?)(?:'?y[ıiuü]|'?[ıiuü]|'?n[ıiuü])? ?(?:aç|açar mısın|açsana|başlat|çalıştır)$").find(c)?.let {
            val name = it.groupValues[1].trim().removeSuffix(" uygulamasını").removeSuffix(" uygulaması")
            val candidates = listOf(name, TurkishText.stripName(name)) + TurkishText.stemCandidates(name)
            candidates.firstOrNull { n -> n.isNotBlank() && isAppName(n) }?.let { n -> return ToolCall("open_app", mapOf("name" to n)) }
        }

        // 24) Müzik isteği (YouTube)
        if (Regex("(şarkı|şarkısı|şarkısını|müzik|müziği|klip|türkü|parça|albüm)").containsMatchIn(c) && has(c, "aç", "çal", "oynat", "dinlet", "dinlemek istiyorum", "koy")) {
            val q = c.replace(Regex("(?<![\\p{L}\\d])(aç|çal|oynat|dinlet|dinlemek istiyorum|koy|bana|bir|biraz|şu)(?![\\p{L}\\d])"), " ").replace(Regex("\\s+"), " ").trim()
            return ToolCall("youtube", mapOf("query" to cleanSongQuery(q), "mode" to "play"))
        }
        Regex("^(.+?) (?:çal|dinlet|oynat)$").find(c)?.let { return ToolCall("youtube", mapOf("query" to cleanSongQuery(it.groupValues[1]), "mode" to "play")) }
        Regex("^(.+?) aç$").find(c)?.let {
            // Uygulama değilse büyük ihtimalle sanatçı/şarkı: "Tarkan aç", "Kallavi aç"
            val q = TurkishText.stripName(it.groupValues[1])
            if (q.split(' ').size <= 5 && !has(q, "ekran", "kapı", "ışık", "ayar", "mod", "tema", "kilit", "konum", "gps", "bildirim", "internet", "veri")) return ToolCall("youtube", mapOf("query" to cleanSongQuery(q), "mode" to "play"))
        }

        Regex("^(?:rehberde |kişilerde )?(.+?)'?(?:y[ıiuü]|[ıiuü]) (?:rehberde )?bul$").find(c)?.let {
            if (!has(c, "dosya", "pdf", "belge", "şarkı", "video", "fotoğraf", "resim", "kur", "fiyat", "bilgi", "haber"))
                return ToolCall("contact_lookup", mapOf("name" to cleanName(it.groupValues[1])))
        }

        // 25) Sohbet
        smallTalk(c)?.let { return ToolCall("say", mapOf("text" to it)) }

        // 26) Araştırma / soru
        if (has(c, "araştır", "internette ara", "internetten bak", "google", "webde ara", "hakkında bilgi", "bilgi ver", "nedir", "kimdir", "ne demek", "nerede", "neresi", "ne zaman", "neden", "niçin", "nasıl yapılır", "nasıl yapılır", "alınır mı", "kaç yaşında", "kimin", "hangisi", "hangi", "anlat", "kaçtır", "kaç tane", "kaç kişi", "ne kadar", "kim icat", "kim buldu", "kim yazdı", "ne anlama", "başkenti", "nüfusu", "kaç yılında")) {
            val deep = has(c, "araştır", "detaylı", "ayrıntılı")
            val q = c.replace(Regex("(?<![\\p{L}\\d])(araştır|araştırır mısın|internette ara|internetten bak|google'da ara|googleda ara|webde ara|detaylı|ayrıntılı|bana|lütfen|bilgi ver|hakkında bilgi|anlat)(?![\\p{L}\\d])"), " ").replace(Regex("\\s+"), " ").trim()
            return ToolCall("web_search", mapOf("query" to q.ifBlank { c }, "deep" to deep))
        }
        // Tanınmayan her cümle: anlamadım demek yerine internette ara (yapay zekâ varsa önce o yorumlar)
        // Ama açıkça bir KOMUT gibiyse ("... yaz", "... aç") internetten saçma cevap getirme: anlamadığını söyle
        val ws = c.split(' ').filter { it.isNotBlank() }
        val imperative = setOf("yaz", "gönder", "yolla", "at", "ara", "aç", "kapat", "kur", "ekle", "sil", "yap", "çal", "oynat", "başlat", "durdur", "hatırlat", "söyle", "oku", "göster", "bul", "kaydet", "değiştir", "ayarla")
        val question = c.endsWith("?") || ws.any { it in setOf("mi", "mı", "mu", "mü", "ne", "kim", "nasıl", "neden", "niye", "kaç", "nerede", "hangi") }
        if (!question && ws.lastOrNull() in imperative) return null
        if (ws.size >= 2) return ToolCall("web_search", mapOf("query" to c, "deep" to false, "_fallback" to true))
        return null
    }

    private val KIS = Regex("(?<![\\p{L}])kıs(ar|ın|abilir|alım|sana|ıver|ar mısın)?(?![\\p{L}])")
    private val PIL = Regex("(?<![\\p{L}])pil(i|in|im|imi|ini|de|e|ler)?(?![\\p{L}])")

    private fun screenAction(c: String): String? = when {
        Regex("^(geri git|geri dön|geri gel|bir önceki ekrana dön|geri)$").matches(c) -> "back"
        Regex("^(ana ekrana dön|ana ekrana git|ana ekran|ana sayfaya dön|eve dön)$").matches(c) -> "home"
        has(c, "son uygulamalar", "açık uygulamaları göster", "açık uygulamalar") -> "recents"
        has(c, "önceki uygulamaya", "uygulamalar arasında geç", "diğer uygulamaya geç", "bir önceki uygulama") -> "previous_app"
        has(c, "bildirim panelini aç", "bildirim çubuğunu aç", "bildirimleri aç") -> "notifications"
        has(c, "hızlı ayarları aç", "kontrol merkezini aç") -> "quick_settings"
        has(c, "ekranı kilitle", "telefonu kilitle", "ekranı kapat") -> "lock"
        has(c, "ekran görüntüsü al", "ekran resmi al", "ss al", "screenshot") -> "screenshot"
        else -> null
    }

    /** "Instagram'daki beğenileri analiz et", "TikTok'taki son videomun durumu", "Instagram'da kaç takipçim var" */
    private fun socialCall(c: String): ToolCall? {
        val app = when {
            Regex("(instagram|instegram|ınstagram|insta)").containsMatchIn(c) -> "instagram"
            Regex("(tiktok|tik tok|tiktak)").containsMatchIn(c) -> "tiktok"
            else -> return null
        }
        // Mesaj gönderme / açma komutları değil
        if (Regex(" (yaz|gönder|yolla|at)$").containsMatchIn(c) || Regex("^\\S+ (aç|kapat)$").matches(c)) return null
        val lastPost = has(c, "son video", "son gönderi", "son paylaşım", "son post", "son reel", "videomun", "videom ", "gönderimin", "son attığım", "son paylaştığım", "en son video")
        val likes = has(c, "beğeni") && has(c, "analiz", "incele", "ortalama", "karşılaştır", "nasıl", "durum", "rapor")
        val profile = has(c, "takipçi", "takip ettiğim", "profilim", "istatistik", "hesabım", "durumum")
        val asks = has(c, "analiz", "durum", "nasıl", "kaç", "ne kadar", "incele", "rapor", "istatistik", "göster", "söyle", "bak")
        val what = when {
            lastPost -> "last_post"
            likes -> "likes"
            profile && asks -> "profile"
            else -> return null
        }
        return ToolCall("social_stats", mapOf("app" to app, "what" to what))
    }

    /**
     * Uygulama içi görev: "Netflix'te Breaking Bad'in 3. sezon 5. bölümünü aç", "Trendyol'da kablosuz kulaklık ara".
     * Kendi aracı olan işler (YouTube çalma, mesajlaşma, sosyal medya sayıları, galeri) burada yakalanmaz.
     */
    private fun appTaskCall(c: String): ToolCall? {
        if (Regex("^(youtube|yutup|you tube|whatsapp|vatsap|telegram)").containsMatchIn(c) && !c.startsWith("youtube music")) return null
        val g = com.rasto.assistant.control.GoalParser.parse(c, isAppName) ?: return null
        if (g.app in setOf("galeri", "google fotoğraflar") && g.kind != com.rasto.assistant.control.AppGoal.Kind.SEARCH) return null
        val args = linkedMapOf<String, Any?>("app" to g.app, "kind" to g.kind.name.lowercase(), "goal" to c)
        g.query?.let { args["query"] = it }; g.season?.let { args["season"] = it }; g.episode?.let { args["episode"] = it }; g.url?.let { args["url"] = it }
        return ToolCall("app_task", args)
    }

    /** Kanal adları (uygulama adı söylenmeden "TRT 1'i aç" → seçili canlı TV uygulaması) */
    private val CHANNELS = Regex("^(trt ?1|trt ?haber|trt ?spor|trt ?çocuk|trt ?belgesel|trt ?müzik|show ?tv|star ?tv|atv|kanal ?d|kanal ?7|fox|now ?tv|now|tv ?8|tv8 ?buçuk|tv ?8,5|teve ?2|beyaz ?tv|halk ?tv|sözcü ?tv|tele ?1|cnn ?türk|habertürk|haber ?türk|ntv|a ?haber|a ?spor|a ?para|ülke ?tv|tgrt ?haber|bein ?sports( ?\\d)?|s ?sport( ?\\d)?|tivibu ?spor|dmax|tlc|minika|cartoon ?network|disney ?channel|trt ?1 ?hd)$")

    /**
     * Uygulama adı söylenmeyen içerik istekleri "Uygulamalarım"daki seçime gider:
     * "Breaking Bad dizisini aç" → film uygulaması, "TRT 1'i aç" → canlı TV, "orneksite.com'a gir" → tarayıcı,
     * "alışverişte kulaklık ara" → alışveriş. Uygulama AgentEngine'de seçilir (@film, @tv, @browser, @shop).
     */
    private fun myAppsCall(c: String, raw: String): ToolCall? {
        // Film / dizi / belgesel
        Regex("^(?:bana )?(.+?) (dizisini|filmini|dizisi|filmi|belgeselini|belgeseli|animesini|programını) (aç|açar mısın|açsana|izle|izleyelim|izlet|başlat|göster|bul)$").find(c)?.let { m ->
            val q = m.groupValues[1].replace(Regex("'(nın|nin|nun|nün|ın|in|un|ün)$"), "").replace(Regex("^(şu|o|bu|bir)\\s+"), "").trim()
            if (q.isNotBlank() && q !in setOf("bir", "şu", "o", "bu", "güzel bir", "korku", "komedi", "aksiyon")) return ToolCall("app_task", mapOf("app" to "@film", "kind" to "play", "query" to q, "goal" to c))
            // "bir film aç", "şu filmi aç": film uygulamasını aç
            return ToolCall("app_task", mapOf("app" to "@film", "kind" to "open", "goal" to c))
        }
        Regex("^(?:bana )?(.+?)(?:'(?:yı|yi|yu|yü|nı|ni|nu|nü|ı|i|u|ü))? izle(?:yelim|mek istiyorum)?$").find(c)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.split(' ').size <= 6 && !isAppName(q) && q !in setOf("film", "dizi", "bir film", "bir dizi", "video", "maç", "bir şey", "birşey", "youtube", "tv", "televizyon"))
                return ToolCall("app_task", mapOf("app" to "@film", "kind" to "play", "query" to q, "goal" to c))
        }
        // Canlı TV kanalı
        Regex("^(.+?)(?: kanalını| kanalı)? ?(?:'?(?:yı|yi|yu|yü|ı|i|u|ü|ni|nı))? (aç|açar mısın|açsana|izle|izlet|göster)$").find(c)?.let { m ->
            val raw1 = m.groupValues[1].trim().replace(Regex("'(yı|yi|yu|yü|ı|i|u|ü|ni|nı)$"), "")
            val isChannelWord = c.contains(" kanalını ") || c.contains(" kanalı ")
            if (isChannelWord || CHANNELS.matches(raw1)) return ToolCall("app_task", mapOf("app" to "@tv", "kind" to "play", "query" to raw1, "goal" to c))
        }
        // Web sitesi (uygulama adı olmadan)
        (Regex("([a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|io|app|dev|tv|info|gov|edu|co)(?:\\.[a-z]{2})?)", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)
            ?: Regex("^([a-z0-9-]+) (com|net|org)(?: (tr))?(?:'[a-zçğıöşü]+)? ").find("$c ")?.let { listOf(it.groupValues[1], it.groupValues[2], it.groupValues[3]).filter { p -> p.isNotBlank() }.joinToString(".") })?.let { host ->
            if (Regex("(gir|git|aç|açar mısın|sitesine|sitesini|adresine)").containsMatchIn(c) && !has(c, "özetle"))
                return ToolCall("app_task", mapOf("app" to "@browser", "kind" to "url", "url" to "https://${host.lowercase()}", "goal" to c))
        }
        // Alışveriş
        Regex("^(?:alışverişte|alışveriş uygulamasında|alışveriş sitesinde|internetten) (.+?) (ara|bul|bak|göster)$").find(c)?.let { m ->
            return ToolCall("app_task", mapOf("app" to "@shop", "kind" to "search", "query" to m.groupValues[1].trim(), "goal" to c))
        }
        return null
    }

    /** YouTube Studio: "son 48 saatte kaç izlenme", "bugün kaç dolar kazandım", "bugün kaç abone geldi", "kanalım nasıl" */
    private fun studioCall(c: String): ToolCall? {
        if (has(c, "abone ol", "abone olayım")) return null
        val studio = has(c, "studio", "stüdyo", "stüdio")
        val channel = has(c, "kanalım", "kanalımın", "kanalımda", "kanalıma", "kanalımı", "youtube kanal")
        val money = has(c, "kaç dolar", "ne kadar kazandım", "kazancım", "kazancımı", "gelirim", "gelirimi", "kaç para kazandım", "kaç lira kazandım", "kaç tl kazandım", "kazandım mı", "para kazandım")
        val subs = has(c, "abone")
        val views = has(c, "izlenme", "görüntüleme", "izlendi", "48 saat")
        if (!studio && !channel && !money && !(subs && has(c, "kaç", "geldi", "oldu", "kazandım", "arttı", "yeni"))) return null
        if (!studio && !channel && !money && !subs) return null
        val what = when {
            money -> "revenue"
            subs && has(c, "bugün", "geldi", "kazandım", "yeni", "arttı", "bu gün") -> "subs_today"
            subs -> "subs"
            has(c, "48 saat") || (views && !has(c, "son video", "videom")) -> "views48"
            has(c, "son video", "videom", "yorum", "oynatma süresi", "izlenme süresi", "en çok") -> "ask"
            else -> if (has(c, "nasıl", "durum", "özet", "rapor", "analiz")) "summary" else "ask"
        }
        return ToolCall("youtube_studio", mapOf("what" to what, "question" to c))
    }

    private fun smsCall(c: String): ToolCall? {
        if (!has(c, "sms", "kısa mesaj")) return null
        val m1 = Regex("^(.+?)'?(?:y[ae]|n[ae]|[ae]) (.+?) (?:diye )?(?:sms|kısa mesaj)(?: olarak)? (?:at|gönder|yolla|yaz)$").find(c)
        if (m1 != null) return ToolCall("sms_send", mapOf("contact" to cleanName(m1.groupValues[1]), "message" to m1.groupValues[2].replaceFirstChar { it.uppercase() }))
        val m2 = Regex("^(.+?)'?(?:y[ae]|n[ae]|[ae]) (?:bir )?(?:sms|kısa mesaj) (?:at|gönder|yolla|yaz)(?: ve)?[,:]? ?(.*)$").find(c)
        if (m2 != null) return ToolCall("sms_send", mapOf("contact" to cleanName(m2.groupValues[1]), "message" to m2.groupValues[2].removePrefix("de ").removePrefix("yaz ").ifBlank { null }?.replaceFirstChar { it.uppercase() }))
        val m3 = Regex("^(?:sms|kısa mesaj) (?:at|gönder) (.+?)'?(?:y[ae]|n[ae]|[ae]) (.+)$").find(c)
        if (m3 != null) return ToolCall("sms_send", mapOf("contact" to cleanName(m3.groupValues[1]), "message" to m3.groupValues[2].replaceFirstChar { it.uppercase() }))
        return null
    }

    private fun modeCall(c: String): ToolCall? {
        val off = has(c, "kapat", "kapa", "devre dışı", "çıkar", "çık", "iptal")
        fun m(mode: String, on: Boolean = !off) = ToolCall("phone_mode", mapOf("mode" to mode, "on" to on))
        return when {
            Regex("(gece|karanlık|koyu|siyah|dark) ?(mod|tema|görünüm)").containsMatchIn(c) || has(c, "dark mode") -> m("dark")
            Regex("(aydınlık|açık|beyaz|gündüz) ?(mod|tema)").containsMatchIn(c) && !has(c, "mod açık mı") -> m("dark", false)
            has(c, "okuma mod", "göz koruma", "mavi ışık", "gece ışığı") -> m("night_light")
            has(c, "rahatsız etmeyin", "rahatsız etme mod") -> m("dnd")
            has(c, "titreşime al", "titreşim mod", "titreşimde olsun", "titreşime geç") -> m("vibrate", true)
            has(c, "sessiz mod", "sessize al", "telefonu sessize", "sessize geç") && !has(c, "medya", "müzik") -> m("silent", !off)
            has(c, "sesli mod", "normal mod", "zil modu", "sessizden çıkar", "sessiz modu kapat") -> m("normal", true)
            else -> Regex("^(.+?) mod(?:u|unu|una|da)? ?(aç|kapat|aktif et|etkinleştir|başlat)").find(c)?.let {
                if (has(it.groupValues[1], "uçak")) null else ToolCall("phone_mode", mapOf("mode" to "unknown", "name" to it.groupValues[1] + " modu"))
            }
        }
    }

    private fun isVolume(c: String): Boolean {
        if (has(c, "sesli oku", "ses kaydı", "sesli mesaj", "sesini duy", "ses tonu", "parlaklı", "ekran ışığı", "ekranı karart")) return false
        return Regex("(?<![\\p{L}\\d])(ses|sesi|sesini|sesin|sesler|sesleri|volume|sessize|sesli|sesiz)(?![\\p{L}\\d])").containsMatchIn(c) ||
            has(c, "duyulsun", "duyulmasın", "sustur", "titreşim") || KIS.containsMatchIn(c)
    }

    private fun volumeCall(c: String, stream: String): ToolCall {
        val p = percent(c)
        val action = when {
            has(c, "sessize al", "sesi kapat", "sesini kapat", "sustur", "tamamen kapat", "sessiz mod", "titreşime al", "sesi tamamen") -> "mute"
            has(c, "sesi geri aç", "sessizden çıkar", "sessizi kapat", "sessiz modu kapat") -> "unmute"
            p != null -> "set"
            has(c, "sonuna kadar", "en yükse", "maksimum", "full", "fulle") -> "max"
            has(c, "en aza", "en düşü", "minimum") -> "min"
            KIS.containsMatchIn(c) || has(c, "azalt", "düşür", "daha az", "alçalt", "duyulmasın", "çok yüksek", "biraz in") -> "down"
            has(c, "aç", "artır", "yükselt", "daha çok", "daha yüksek", "fazla", "duyulsun") -> "up"
            has(c, "kaç", "ne kadar", "seviye", "durum") -> "status"
            else -> "up"
        }
        return ToolCall("volume", mapOf("action" to action, "level" to p, "stream" to stream))
    }

    private fun settingsPage(c: String): String? = when {
        has(c, "zaman aşımı", "kapanma süresi", "ekran ne zaman kapan") -> "timeout"
        has(c, "döndürme", "otomatik döndür", "ekran yönü") -> "rotation"
        has(c, "konum ayar", "konumu aç", "gps aç", "konum servis") -> "location"
        has(c, "ses ayar") -> "sound"
        has(c, "bildirim ayar") -> "notifications"
        has(c, "rahatsız etme") -> "dnd"
        has(c, "hotspot", "erişim noktası", "internet paylaşımı") -> "hotspot"
        has(c, "nfc") -> "nfc"
        has(c, "ekran ayar", "görüntü ayar") -> "display"
        has(c, "uygulama ayar", "uygulamaları yönet") -> "apps"
        has(c, "varsayılan uygulama", "varsayılan asistan") -> "default_apps"
        has(c, "erişilebilirlik") -> "accessibility"
        Regex("^(ayarları|ayarlar|telefon ayarlarını|sistem ayarlarını) ?(aç|göster)?$").matches(c) -> "main"
        else -> null
    }

    /** "WhatsApp'tan gelen son mesajı Türkçeye çevir", "bunu İngilizceye çevir" */
    fun translateChain(raw: String): List<ToolCall>? {
        val c = stripPrefix(TurkishText.normalize(raw))
        if (!has(c, "çevir", "tercüme", "ne demek", "ne diyor", "anlamı ne")) return null
        val target = langs.entries.firstOrNull { (k, _) -> c.contains(k) }?.value ?: "tr"
        val refMsg = has(c, "mesaj", "whatsapp", "vatsap")
        val refPrev = Regex("^(bunu|onu|bunları|onları|bu mesajı|son cevabı|söylediğini|yazdığını|bunun|onun)(?![\\p{L}])").containsMatchIn(c)
        return when {
            refMsg -> {
                val from = Regex("^(.+?)'?(?:dan|den|tan|ten|nden|ndan) (?:gelen )?(?:son )?mesaj").find(c)?.groupValues?.get(1)
                    ?.takeIf { !has(it, "whatsapp", "vatsap") }
                listOf(
                    ToolCall("whatsapp_read", mapOf("contact" to from?.let { cleanName(it) }, "count" to 1)),
                    ToolCall("translate", mapOf("text" to "__previous_result__", "target" to target)),
                )
            }
            refPrev -> listOf(ToolCall("translate", mapOf("text" to "__last_data__", "target" to target)))
            else -> null
        }
    }

    private val langs = mapOf(
        "ingilizce" to "en", "rusça" to "ru", "almanca" to "de", "fransızca" to "fr", "arapça" to "ar",
        "türkçe" to "tr", "ispanyolca" to "es", "italyanca" to "it", "japonca" to "ja", "çince" to "zh",
        "korece" to "ko", "farsça" to "fa", "yunanca" to "el", "ukraynaca" to "uk", "azerice" to "az", "portekizce" to "pt"
    )

    private fun translate(c: String): ToolCall? {
        val langAlt = langs.keys.joinToString("|")
        Regex("^(.+?) ($langAlt)(?:'?(?:ye|ya|e|a)|ye|ya)? (?:çevir|tercüme et|nasıl denir|nasıl söylenir)").find(c)?.let {
            return ToolCall("translate", mapOf("text" to it.groupValues[1].removeSuffix(" cümlesini").removeSuffix(" kelimesini").removeSuffix(" sözünü"), "target" to langs[it.groupValues[2]]))
        }
        // "merhaba nasıl denir ingilizce"
        Regex("^(.+?) (?:nasıl denir|nasıl söylenir|ne demek) ($langAlt)(?:'?(?:de|da|te|ta|ce|ca))?$").find(c)?.let {
            return ToolCall("translate", mapOf("text" to it.groupValues[1], "target" to langs[it.groupValues[2]]))
        }
        Regex("^($langAlt)(?:'?(?:de|da|te|ta)|de|da) (.+?) (?:ne demek|nasıl denir|nasıl söylenir|demek)").find(c)?.let {
            return ToolCall("translate", mapOf("text" to it.groupValues[2], "target" to langs[it.groupValues[1]]))
        }
        Regex("^(.+?) (?:ne demek|anlamı ne)$").find(c)?.let {
            if (it.groupValues[1].split(' ').size <= 3 && it.groupValues[1].all { ch -> ch in 'a'..'z' || ch == ' ' }) return ToolCall("translate", mapOf("text" to it.groupValues[1], "target" to "tr"))
        }
        return null
    }

    private val currencies = linkedMapOf(
        "dolar" to "USD", "dolardan" to "USD", "usd" to "USD", "euro" to "EUR", "avro" to "EUR", "yuro" to "EUR", "eur" to "EUR",
        "sterlin" to "GBP", "pound" to "GBP", "ruble" to "RUB", "rubleyi" to "RUB", "yen" to "JPY", "frank" to "CHF",
        "lira" to "TRY", "tl" to "TRY", "türk lirası" to "TRY", "manat" to "AZN", "yuan" to "CNY", "riyal" to "SAR", "dinar" to "KWD"
    )

    private fun currency(c: String): ToolCall? {
        val found = ArrayList<String>()
        val tokens = c.split(' ')
        for (t in tokens) {
            val stem = TurkishText.stripApostrophe(t)
            val code = currencies[stem] ?: currencies.entries.firstOrNull { (k, _) -> k.length >= 4 && stem.startsWith(k) }?.value
            if (code != null && found.lastOrNull() != code) found.add(code)
        }
        if (has(c, "türk lirası")) found.add("TRY")
        if (found.isEmpty() && !has(c, "döviz", "kurları", "kurlar", "kuru ", "kurunu", "kur ne")) return null
        if (found.isEmpty()) return ToolCall("currency", mapOf("amount" to 1.0, "from" to "USD,EUR,GBP", "to" to "TRY"))
        if (!has(c, "kaç", "ne kadar", "kur", "değer", "çevir", "eder", "döviz", "fiyat", "oldu")) return null
        val amount = Regex("(\\d+(?:[.,]\\d+)?)").find(c)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
            ?: tokens.indices.firstNotNullOfOrNull { i -> TurkishNumbers.parseAt(tokens, i)?.takeIf { tokens[i] != "bir" }?.first } ?: 1.0
        val from = found.first()
        val to = found.getOrNull(1) ?: if (from == "TRY") "USD" else "TRY"
        return ToolCall("currency", mapOf("amount" to amount, "from" to from, "to" to to))
    }

    private fun appRx(names: String) = Regex("(?:^| )(?:$names)(?:'?(?:dan|tan|den|ten|da|ta|le|la))?(?: (?:üzerinden|aracılığıyla|ile|yoluyla|olarak))?(?= |$)")
    private val TG = appRx("telegram|telgram|telegıram|tele gram|tel ekran")
    /** Mesaj gönderilebilen diğer uygulamalar (ses tanımanın sık yaptığı yazımlarla) */
    private val MSG_APPS = listOf(
        "sms" to appRx("sms|kısa mesaj|es em es"),
        "instagram" to appRx("instagram|instegram|ınstagram|insta|instagramdan"),
        "tiktok" to appRx("tiktok|tik tok|tiktak|tik tak"),
        "messenger" to appRx("messenger|mesencır|mesenger|facebook messenger"),
        "signal" to appRx("signal"),
        "viber" to appRx("viber|vayber"),
        "discord" to appRx("discord|diskord"),
        "snapchat" to appRx("snapchat|snap"),
    )

    private fun sendMessage(raw: String): ToolCall? {
        // "Telegram'dan" (ses tanıma bazen "tel ekrandan" yazıyor) → Telegram'dan gönder
        val viaTg = TG.containsMatchIn(raw)
        val other = if (viaTg) null else MSG_APPS.firstOrNull { it.second.containsMatchIn(raw) }
        val c = when {
            viaTg -> TG.replace(raw, " ")
            other != null -> other.second.replace(raw, " ")
            else -> raw
        }.replace(Regex("\\s+"), " ").trim()
        val call0 = sendMessageMulti(c) ?: return null
        // Kullanıcı WhatsApp'ı açıkça söylediyse "Uygulamalarım"daki mesaj seçimi kullanılmaz
        val call = if (call0.tool == "whatsapp_send" && Regex("(whatsapp|vatsap|watsap)").containsMatchIn(raw)) call0.copy(args = call0.args + ("_explicit" to true)) else call0
        if (call.tool != "whatsapp_send") return call
        return when {
            viaTg -> call.copy(tool = "telegram_send")
            other?.first == "sms" -> call.copy(tool = "sms_send", args = call.args - "group")
            other != null -> call.copy(tool = "app_message", args = call.args - "group" + ("app" to other.first))
            else -> call
        }
    }

    private fun sendMessageMulti(c: String): ToolCall? {
        // WhatsApp grubu: "üçsilahşor grubuna … yaz", "aile grubuna mesaj at"
        val cw = c.replace(Regex("(whatsapp|vatsap|watsap)('?(tan|dan|den|ten|ta|da|ın|in|ı|i))?( (üzerinden|aracılığıyla|ile|yoluyla))?"), " ").replace(Regex("\\s+"), " ").trim()
        Regex("^([\\p{L}\\d]+(?: [\\p{L}\\d]+)?) grub(?:u|un)a (.+)$").find(cw)?.let { g ->
            val one = sendMessageSingle("grupx'a ${g.groupValues[2]}")
            if (one != null) return one.copy(args = one.args + ("contact" to "${g.groupValues[1]} grubu") + ("group" to true))
        }
        // Birden çok alıcı: "ercan'a ve bekir'e günaydın yaz", "bekir ile ercan'a merhaba yaz" → tek komut, sonra kişi başına çoğaltılır
        Regex("^((?:[\\p{L}\\d]+(?: \\d+)?(?:'?(?:y[ae]|n[ae]|[ae]))?,? (?:ve|hem de|ile|hem) )+)([\\p{L}\\d]+(?: \\d+)?)('?(?:y[ae]|n[ae]|[ae]) .+)$").find(c)?.let { mm ->
            val firsts = mm.groupValues[1].split(Regex(",? (?:ve|hem de|ile|hem) ")).map { it.trim().replace(Regex("'?(y[ae]|n[ae]|[ae])$"), "") }.filter { it.isNotBlank() }
            val last = mm.groupValues[2]
            val one = sendMessageSingle(last + mm.groupValues[3])
            if (one != null) return one.copy(args = one.args + ("contact" to (firsts + cleanName(last)).joinToString(" ve ")))
        }
        return sendMessageSingle(c)
    }

    private fun sendMessageSingle(c: String): ToolCall? {
        val viaWa = has(c, "whatsapp", "vatsap", "watsap")
        var cc = c.replace(Regex("(whatsapp|vatsap|watsap)('?(tan|dan|den|ten|ta|da|tan|dan|ın|in|ı|i))?( (üzerinden|aracılığıyla|ile|yoluyla))?"), " ").replace(Regex("\\s+"), " ").trim()
        // Fiil çekimlerini sadeleştir: yazalım/yazar mısın/yazsana → yaz, gönderelim → gönder, atalım → at
        cc = cc.replace(Regex("(yazalım|yazar mısın|yazabilir misin|yazsana|yazıver|yazın|yazarsın|yazmanı istiyorum)$"), "yaz")
            .replace(Regex("(gönderelim|gönderir misin|gönderebilir misin|göndersene|gönderiver|gönderin)$"), "gönder")
            .replace(Regex("(atalım|atar mısın|atabilir misin|atsana|atıver)$"), "at")
        // "Selin için güzel bir mesaj yaz" → "selin'e güzel bir mesaj yaz"
        Regex("^([\\p{L}\\d]+(?: [\\p{L}\\d]+)?) için (.+ (?:yaz|gönder|at|yolla))$").find(cc)?.let { m0 ->
            val name = m0.groupValues[1]
            if (name.split(' ').size <= 2 && name !in setOf("bunun", "onun", "benim", "senin")) cc = "$name'a ${m0.groupValues[2]}"
        }
        // "Ercan'a yazsana yarın görüşelim" (fiil ortada)
        Regex("^([\\p{L}\\d]+(?: [\\p{L}\\d]+)?)'(?:y[ae]|n[ae]|[ae]) (?:yazsana|yaz|yazar mısın|yazabilir misin|söyle|de ki) (.{3,})$").find(cc)?.let { m1 ->
            val body = m1.groupValues[2].trim().removeSuffix(" diye")
            if (!Regex(" (yaz|gönder)$").containsMatchIn(body)) return ToolCall("whatsapp_send", mapOf("contact" to contactName(m1.groupValues[1]), "message" to body.replaceFirstChar { it.uppercase() }))
        }
        // "Bekir 2 kişisine mesaj yaz burada kar yağıyor", "Ahmet'e mesaj at: geliyorum"
        (Regex("^(.+?)(?: kişisine|'?(?:y[ae]|n[ae]|[ae])) (?:bir )?mesaj (?:yaz|at|gönder|yolla)(?:ar mısın|sana|ın)?:? (.+)$").find(cc)
            ?: if (viaWa || has(c, "kişisine")) Regex("^(.+?)(?: kişisine|'?(?:y[ae]|n[ae]|[ae])) (?:yaz|gönder|yolla)(?:ar mısın|sana|ın)?:? (.+)$").find(cc) else null)?.let { mm ->
            val to = mm.groupValues[1].trim()
            var body = mm.groupValues[2].trim().removePrefix("şunu ").removePrefix("şöyle ").removePrefix("de ki ").removePrefix("ki ")
                .replace(Regex("\\s+(diye )?(yaz|de|gönder|yolla|at|söyle)$"), "").removeSuffix(" diye")
            if (to.split(' ').size <= 3 && body.isNotBlank() && to !in setOf("bana", "sana", "ona", "kendime")) {
                return ToolCall("whatsapp_send", mapOf("contact" to contactName(to), "message" to body.replaceFirstChar { it.uppercase() }))
            }
        }
        // Mesajsız: "Bekir 2 kişisine WhatsApp'tan yaz", "Ahmet'e mesaj at" → "Ne yazayım?" diye sorulur
        if (viaWa || has(c, "mesaj", "kişisine")) {
            Regex("^(.+?)(?: kişisine|'?(?:y[ae]|n[ae]|[ae]))(?: bir)?(?: mesaj)? (?:yaz|at|gönder|yolla)(?:ar mısın|ın|sana)?$").find(cc)?.let { mm ->
                val to = mm.groupValues[1].trim()
                // "ercan'a merhaba yaz": kişi adının içinde ek ('a) varsa arkasında mesaj vardır → aşağıdaki kalıp
                if (!to.contains('\'') && to.split(' ').size <= 3 && to !in setOf("bana", "sana", "ona", "kendime", "buna", "şuna"))
                    return ToolCall("whatsapp_send", mapOf("contact" to contactName(to)))
            }
        }
        val m = Regex("^(.+?)'?(?:y[ae]|n[ae]|[ae]) (.+?) (?:diye )?(?:yaz|yazar mısın|yazsana|de|söyle|ilet|mesaj at|mesajı gönder|mesaj gönder|gönder)$").find(cc)
            ?: return null
        val to = m.groupValues[1].trim()
        if (to in setOf("bana", "ban", "sana", "kendime", "ona", "buna", "şuna") || to.split(' ').size > 3) return null
        val rawMsg = m.groupValues[2].trim().removePrefix("şunu ").removePrefix("şöyle ").removeSuffix(" diye")
        // "güzel bir günaydın mesajı" bir talimattır (ROZA yazacak) → "mesajı" ekini silme
        val isInstruction = Regex("(^|\\s)(bir|güzel|kısa|uzun|tatlı|romantik|komik|resmi|samimi|hoş|anlamlı)\\s.*mesaj(ı|ını)?$").containsMatchIn(rawMsg) ||
            Regex("(günaydın|iyi geceler|doğum günü|bayram|yılbaşı|özür|teşekkür|tebrik|kutlama|geçmiş olsun|sevgililer günü)\\s+mesaj(ı|ını)$").containsMatchIn(rawMsg)
        var msg = if (isInstruction) rawMsg else rawMsg.removeSuffix(" mesajını").removeSuffix(" mesajı")
        if (msg.isBlank()) return null
        // "eve geç geleceğimi" -> "eve geç geleceğim"
        msg = msg.replace(Regex("(ceğim|cağım|diğim|dığım|tiğim|tığım|duğum|düğüm|tuğum|tüğüm)[iıuü]$"), "$1")
        if (!viaWa && !has(c, "mesaj", "yaz", "söyle", "ilet", "de")) return null
        return ToolCall("whatsapp_send", mapOf("contact" to contactName(to), "message" to msg.replaceFirstChar { it.uppercase() }))
    }

    /** "bekir iki" → "bekir 2" (rehberde "Bekir 2" gibi kayıtlar için) */
    private fun contactName(s: String): String {
        val nums = mapOf("iki" to "2", "üç" to "3", "dört" to "4", "beş" to "5", "altı" to "6", "yedi" to "7", "sekiz" to "8", "dokuz" to "9", "on" to "10")
        val w = cleanName(s).split(' ').toMutableList()
        if (w.size >= 2) nums[w.last().lowercase()]?.let { w[w.size - 1] = it }
        return w.joinToString(" ")
    }

    private fun cleanName(s: String): String = TurkishText.stripName(s.trim().removePrefix("rehberdeki ").removePrefix("kişisi ").trim())

    private fun cleanSongQuery(q: String): String = q
        .replace(Regex("(?<![\\p{L}\\d])(şarkısını|şarkısı|şarkıyı|şarkı|müziğini|müziği|müzik|klibini|klip|videosunu|videosu|parçasını|parça|dan|den|herhangi|rastgele|rasgele|karışık|bir)(?![\\p{L}\\d])"), " ")
        .replace(Regex("'(dan|den|tan|ten|ın|in|un|ün|nın|nin)"), "")
        .replace(Regex("\\s+"), " ").trim()
        .ifBlank { "" }

    private fun smallTalk(c: String): String? = when {
        // "Sen kimsin", "seni kim yaptı": kendini tanıt
        has(c, "kimsin", "sen nesin", "kendini tanıt", "kim yaptı", "kim geliştirdi", "kim tarafından", "kim yarattı", "seni kim yazdı") ->
            "Ben ROZA. Rasto tarafından geliştirilmiş bir sesli asistanım. Arama yapmak, mesaj göndermek, müzik ve dizi açmak, alarm kurmak ve sorularını cevaplamak gibi işlerinde sana yardım ederim."
        has(c, "hangi model", "hangi yapay zeka", "hangi yapay zekâ", "modelin ne", "model adın", "hangi dil modeli", "gemma mısın", "chatgpt misin", "hangi yapay zekayı kullanıyorsun") ->
            "Ben ROZA, Rasto tarafından geliştirilmiş bir yapay zekâ asistanıyım. Telefonunda çalışan bir yapay zekâ kullanıyorum."
        has(c, "adın ne", "ismin ne", "adını söyle", "senin adın", "senin ismin", "adın neydi") ->
            "Adım ROZA. Rasto tarafından geliştirilmiş bir asistanım."
        // Selamlaşma
        Regex("^(roza )?(merhaba|merhabalar|selam|selamlar|selamün aleyküm|selamın aleyküm|sa|hey|günaydın|iyi akşamlar|iyi geceler|alo)( roza)?$").matches(c) -> when {
            c.contains("günaydın") -> "Günaydın! Ben bir asistanım; sohbet etmekten çok işlerini kolaylaştırmak için yaratıldım. Bugün ne yapmamı istersin?"
            c.contains("iyi geceler") -> "İyi geceler. Bir şeye ihtiyacın olursa seslenmen yeterli."
            c.contains("aleyküm") -> "Aleyküm selam! Ben bir asistanım; sohbet etmekten çok işlerini kolaylaştırmak için yaratıldım. Ne yapmamı istersin?"
            else -> "Merhaba! Ben bir asistanım; sohbet etmekten çok işlerini kolaylaştırmak için yaratıldım. Ne yapmamı istersin?"
        }
        // Hal hatır
        !has(c, "nasılsın", "iyi misin", "naber") && has(c, "napıyorsun", "ne yapıyorsun", "neler yapıyorsun") ->
            "Seni bekliyorum. Ben bir asistanım; sohbet etmekten çok işlerini kolaylaştırmak için yaratıldım. Ne yapmamı istersin?"
        has(c, "nasılsın", "nasılsınız", "iyi misin", "naber", "ne haber", "nasıl gidiyor", "keyfin nasıl", "ne var ne yok", "napıyorsun", "ne yapıyorsun") ->
            "İyiyim, sorduğun için teşekkür ederim. Ama ben bir asistanım; sohbet etmekten çok işlerini kolaylaştırmak için yaratıldım. Senin için ne yapabilirim?"
        has(c, "teşekkür", "sağ ol", "sağol", "eyvallah", "eline sağlık", "çok iyisin") -> "Rica ederim, her zaman."
        has(c, "neler yapabilirsin", "ne yapabilirsin", "yeteneklerin") ->
            "Feneri, sesi ve parlaklığı ayarlayabilirim; kişilerini arayabilir, WhatsApp mesajlarını okuyup yanıt hazırlayabilirim; YouTube'da müzik açar, alarm ve hatırlatıcı kurar, hava durumu, haber, döviz ve internet araştırması yaparım."
        else -> null
    }
}

package com.rasto.assistant.ai.local

import com.rasto.assistant.ai.model.ToolCall
import com.rasto.assistant.core.text.TurkishNumbers

/**
 * Cihaz operatörü niyetleri: galeri/müzik/dosya bulma, dosya paylaşma (WhatsApp/Telegram), kamera.
 * Tek cümleden birden çok adım üretebilir: "son fotoğrafı bul ve Angelica'ya WhatsApp'tan gönder"
 *   → [media_find(photo, latest), share_file(whatsapp, angelica)]
 */
object DeviceIntents {

    private fun has(c: String, vararg w: String) = w.any { c.contains(it) }
    private fun words(c: String) = c.split(' ').filter { it.isNotBlank() }

    /** "10 saniye sonra", "on saniye sonra", "5 sn sonra" → saniye */
    fun delaySeconds(c: String): Int? {
        Regex("(\\d{1,3}) ?(saniye|sn|san)\\b").find(c)?.let { return it.groupValues[1].toInt() }
        val t = words(c)
        val i = t.indexOfFirst { it.startsWith("saniye") }
        if (i > 0) {
            for (s in (i - 1) downTo maxOf(0, i - 3)) TurkishNumbers.parseAt(t, s)?.let { (v, used) -> if (s + used == i) return v.toInt() }
        }
        Regex("(\\d{1,2}) ?(dakika|dk)").find(c)?.let { return it.groupValues[1].toInt() * 60 }
        return null
    }

    private fun mediaKind(c: String): String? = when {
        has(c, "ekran görüntü", "screenshot") -> "screenshot"
        has(c, "fotoğraf", "foto", "resim", "selfie", "görsel", "resmi") -> "photo"
        has(c, "video") -> "video"
        has(c, "şarkı", "müzik", "müziğ", "mp3", "parça") -> "music"
        has(c, "ses kaydı", "ses dosya", "sesli mesaj", "ses kayd", "kayıt dosya") -> "audio"
        has(c, "pdf") -> "pdf"
        has(c, "belge", "doküman", "dosya") -> "document"
        else -> null
    }

    private fun source(c: String): String? = when {
        Regex("(whatsapp|vatsap|watsap)'?(tan|dan|taki|daki|ta|da) (bana )?(gelen|aldığım|gönderilen|atılan)|(whatsapp|vatsap)(taki|'taki| klasör)").containsMatchIn(c) -> "whatsapp"
        Regex("telegram'?(dan|tan|daki|taki|da) (bana )?(gelen|aldığım|gönderilen|atılan)|telegram(daki|'daki| klasör)").containsMatchIn(c) -> "telegram"
        has(c, "indirilen", "indirdiğim", "indirilmiş") -> "download"
        has(c, "çektiğim", "çekilen", "kamerayla") -> "camera"
        has(c, "ekran görüntü") -> "screenshot"
        else -> null
    }

    private fun date(c: String): String? = when {
        has(c, "bugün") -> "today"
        has(c, "dün") -> "yesterday"
        has(c, "bu hafta") -> "this_week"
        has(c, "geçen hafta") -> "last_week"
        has(c, "bu ay") -> "this_month"
        else -> null
    }

    private val appRx = Regex("(whatsapp|vatsap|watsap|telegram)'?(tan|dan|ten|den|ile|üzerinden)?")
    private val sendVerb = Regex("(gönder|yolla|paylaş|ilet|at)(ir misin|sana|ın|)$")

    fun parse(c: String): List<ToolCall>? {
        // "TikTok'taki son videomun durumu" sosyal medya istatistiğidir, galeri araması değil
        if (Regex("(instagram|instegram|insta|tiktok|tik tok|tiktak|studio|stüdyo|kanalım)").containsMatchIn(c) && !Regex("(gönder|paylaş|yolla|ilet)").containsMatchIn(c)) return null
        camera(c)?.let { return listOf(it) }

        val kind = mediaKind(c) ?: return null
        // "YouTube'u aç ve müzik çal" galeri işi değil
        if (has(c, "youtube")) return null
        if (kind == "music" && has(c, "çal", "oynat", "dinle", "aç") && !has(c, "telefonum", "telefondaki", "indirdiğim", "cihaz", "dosya")) return null
        // "fotoğraf çek" kamera işidir, "çektiğim fotoğraf" galeri
        if (Regex("(^| )çek($| )").containsMatchIn(c)) return null
        val wantsSend = sendVerb.containsMatchIn(c) || has(c, " gönder", " yolla", " paylaş")
        val wantsShow = has(c, "göster", " aç", "görüntüle")
        val wantsList = has(c, "listele", "neler var", "hangi", "kaç tane", "say")
        val wantsInfo = has(c, "bilgi", "ne zaman", "boyut", "kaç mb", "detay")
        val wantsFind = has(c, "bul", "ara", "son ", "en son", "galeri", "telefonumdaki", "telefondaki", "dosya") || wantsSend || wantsShow || wantsList || wantsInfo
        if (!wantsFind) return null
        // Dosya bulma/paylaşma komutu değil de mesaj yazma isteği olabilir: "fotoğrafını çok beğendim yaz"
        if (Regex(" (yaz|de|söyle)$").containsMatchIn(c) && !wantsSend) return null

        val query = Regex("(.+?) (adlı|isimli|diye geçen)").find(c)?.groupValues?.get(1)?.split(' ')?.takeLast(3)?.joinToString(" ")
            ?: if (kind == "music") Regex("(?:telefonumdaki |telefondaki )?(.+?) (?:şarkısını|şarkılarını|müziğini|albümünü|parçasını)").find(c)?.groupValues?.get(1)
                ?.takeIf { it !in setOf("son", "bütün", "tüm", "en son") && !it.startsWith("telefon") } else null
        val count = when {
            wantsList || Regex("(fotoğraf|resim|video|şarkı|dosya|kayıt)(lar|ler)").containsMatchIn(c) -> 10
            Regex("(son|en son) (\\d+)").find(c) != null -> Regex("(son|en son) (\\d+)").find(c)!!.groupValues[2].toInt()
            else -> 1
        }
        val action = when { wantsShow && !wantsSend -> "show"; wantsInfo && !wantsSend -> "info"; else -> "find" }
        val find = ToolCall("media_find", buildMap {
            put("kind", kind); put("action", action); put("count", count)
            source(c)?.let { put("source", it) }; date(c)?.let { put("date", it) }; query?.let { put("query", it) }
        })
        if (!wantsSend) return listOf(find)

        // Paylaşım hedefi
        val app = appRx.findAll(c).map { it.groupValues[1] }.lastOrNull { true }
            ?.let { if (it == "telegram") "telegram" else "whatsapp" }
        // Kaynak olarak geçen uygulama ("telegram'dan gelen ...") hedef değildir
        val target = if (app != null && Regex("(whatsapp|vatsap|watsap|telegram)'?(tan|dan|ten|den)? (gelen|aldığım|gönderilen|atılan)").containsMatchIn(c) &&
            appRx.findAll(c).count() < 2) null else app
        val contact = Regex("(?:^| )([\\p{L}\\d]+(?: [\\p{L}\\d]+)?)'?(?:y[ae]|n[ae]|[ae]) (?:(?:whatsapp|vatsap|watsap|telegram)'?(?:tan|dan|ten|den|ile|üzerinden)? )?(?:gönder|yolla|paylaş|ilet|at)")
            .find(c)?.groupValues?.get(1)?.split(' ')?.last()
            ?.takeIf { it !in setOf("bana", "sana", "buna", "ona", "şuna", "galeri", "telefon") }
        return listOf(find, ToolCall("share_file", buildMap {
            put("app", target ?: if (contact != null) "whatsapp" else "any"); contact?.let { put("contact", it) }
        }))
    }

    fun camera(c: String): ToolCall? {
        val front = has(c, "selfie", "ön kamera", "özçekim", "ön kameradan")
        val delay = delaySeconds(c)
        if (Regex("(video|kayd)(yu|ı|ını)? (kaydını |kaydı )?(durdur|bitir|kapat|sonlandır)|kaydı (durdur|bitir)").containsMatchIn(c))
            return ToolCall("camera", mapOf("action" to "video_stop"))
        if (has(c, "video") && Regex("(kaydına başla|kaydı başlat|kayda başla|video çek|video kaydet|video al|kaydet)").containsMatchIn(c) && !has(c, "gönder", "paylaş", "göster", "bul")) {
            val dur = Regex("(\\d{1,3}) ?(saniyelik|sn'lik|dakikalık)").find(c)?.let { it.groupValues[1].toInt() * if (it.groupValues[2].startsWith("dakika")) 60 else 1 }
            return ToolCall("camera", buildMap {
                put("action", "video_start"); put("facing", if (front) "front" else "back")
                if (delay != null && dur == null) put("delay", delay); dur?.let { put("duration", it) }
            })
        }
        if (Regex("(selfie|fotoğraf|foto|resim|özçekim)(ımı|imi|ı|i|mı|mi)? çek").containsMatchIn(c) || Regex("^(bir )?(selfie|fotoğraf) (çek|al)").containsMatchIn(c)) {
            if (has(c, "çektiğim", "çekilen")) return null
            return ToolCall("camera", buildMap {
                put("action", "photo"); put("facing", if (front) "front" else "back"); delay?.let { put("delay", it) }
            })
        }
        if (Regex("(ön |arka )?kamera(yı|y[ıi]| uygulamasını| uygulaması)? (aç|başlat|çalıştır)").containsMatchIn(c))
            return ToolCall("camera", mapOf("action" to "open", "facing" to if (has(c, "ön")) "front" else "back"))
        return null
    }
}

package com.rasto.assistant.control

/**
 * "Netflix'te Breaking Bad'in 3. sezon 5. bölümünü aç" → AppGoal(netflix, PLAY, "breaking bad", 3, 5)
 * "Trendyol'da kablosuz kulaklık ara" → AppGoal(trendyol, SEARCH, "kablosuz kulaklık")
 * "Chrome'da rastkafiye.com sitesine gir" → AppGoal(chrome, URL, url=https://rastkafiye.com)
 * Uygulama adı, cihazda yüklü uygulamalardan ya da bilinen uygulama listesinden doğrulanır.
 * Saf Kotlin (girdi: normalize edilmiş küçük harfli Türkçe cümle).
 */
object GoalParser {
    /** Ses tanımanın yazdığı biçimler → kanonik ad (InstalledApps.find bu adla arar) */
    val KNOWN = linkedMapOf(
        "netflix" to "netflix", "blutv" to "blutv", "blu tv" to "blutv", "blue tv" to "blutv", "bluetv" to "blutv", "inatbox" to "inatbox", "inat box" to "inatbox", "inat tv" to "inatbox", "rec tv" to "rec tv", "rectv" to "rec tv", "spotify" to "spotify",
        "youtube music" to "youtube music", "yt music" to "youtube music", "disney" to "disney+", "disney plus" to "disney+", "prime video" to "prime video",
        "amazon prime" to "prime video", "exxen" to "exxen", "tabii" to "tabii", "gain" to "gain", "tod" to "tod", "puhutv" to "puhutv", "puhu tv" to "puhutv",
        "mubi" to "mubi", "hbo max" to "max", "max" to "max", "deezer" to "deezer", "fizy" to "fizy", "apple music" to "apple music", "soundcloud" to "soundcloud",
        "trendyol" to "trendyol", "hepsiburada" to "hepsiburada", "amazon" to "amazon", "n11" to "n11", "temu" to "temu", "aliexpress" to "aliexpress",
        "sahibinden" to "sahibinden", "letgo" to "letgo", "dolap" to "dolap", "getir" to "getir", "yemeksepeti" to "yemeksepeti", "trendyol yemek" to "trendyol go",
        "chrome" to "chrome", "google chrome" to "chrome", "tarayıcı" to "chrome", "opera" to "opera", "firefox" to "firefox", "brave" to "brave",
        "instagram" to "instagram", "insta" to "instagram", "tiktok" to "tiktok", "tik tok" to "tiktok", "facebook" to "facebook", "twitter" to "x", "pinterest" to "pinterest",
        "reddit" to "reddit", "linkedin" to "linkedin", "snapchat" to "snapchat", "twitch" to "twitch", "kick" to "kick",
        "galeri" to "galeri", "fotoğraflar" to "google fotoğraflar", "google fotoğraflar" to "google fotoğraflar", "dosyalar" to "dosyalar", "dosya yöneticisi" to "dosya yöneticisi",
        "gmail" to "gmail", "outlook" to "outlook", "haritalar" to "haritalar", "google haritalar" to "haritalar", "yandex navigasyon" to "yandex navigasyon", "waze" to "waze",
        "play store" to "play store", "google play" to "play store", "ayarlar" to "ayarlar", "takvim" to "takvim", "notlar" to "notlar", "hesap makinesi" to "hesap makinesi",
    )

    private val LOC = "(?:'?(?:n?da|n?de|n?ta|n?te|dan|den|tan|ten|ndan|nden)|'?(?:ya|ye|a|e))"
    private val PLAY_V = Regex("(?:^| )(aç|açar mısın|açsana|oynat|oynatır mısın|izle|izlet|izleyelim|başlat|dinle|dinlet|çal|çalsana|devam ettir)$")
    private val SEARCH_V = Regex("(?:^| )(ara|arat|araştır|bul|bulsana|bulmaya çalış|göster|listele|getir|bak)$")
    private val URL_V = Regex("(?:^| )(gir|git|aç)$")
    private val ORD = mapOf("birinci" to 1, "ilk" to 1, "ikinci" to 2, "üçüncü" to 3, "dördüncü" to 4, "beşinci" to 5, "altıncı" to 6, "yedinci" to 7,
        "sekizinci" to 8, "dokuzuncu" to 9, "onuncu" to 10, "on birinci" to 11, "on ikinci" to 12, "son" to -1)
    private val NUMW = mapOf("bir" to 1, "iki" to 2, "üç" to 3, "dört" to 4, "beş" to 5, "altı" to 6, "yedi" to 7, "sekiz" to 8, "dokuz" to 9, "on" to 10)

    private fun num(s: String): Int? = s.toIntOrNull() ?: ORD[s] ?: NUMW[s]

    private fun ordinalBefore(c: String, word: String): Int? {
        Regex("(\\d{1,2})\\s*\\.?\\s*$word").find(c)?.let { return it.groupValues[1].toInt() }
        Regex("$word\\s*(\\d{1,2})").find(c)?.let { return it.groupValues[1].toInt() }
        for ((w, n) in ORD + NUMW.mapKeys { it.key }) if (n > 0 && Regex("(^| )$w $word").containsMatchIn(c)) return n
        return null
    }

    /**
     * @param isApp cihazda bu adla uygulama var mı
     * @return null → uygulama içi görev değil
     */
    private val FOLDED = KNOWN.mapKeys { com.rasto.assistant.core.text.TurkishText.asciiFold(it.key) }
    private fun known(name: String): String? = KNOWN[name] ?: FOLDED[com.rasto.assistant.core.text.TurkishText.asciiFold(name)]
    /** Yalnızca bulunma/ayrılma eki: "Netflix'te", "Spotify'dan". ("Instagram'ı aç" uygulama açmadır, görev değil) */
    private val SUFFIX = Regex("^(.+?)'?(ndan|nden|dan|den|tan|ten|nda|nde|da|de|ta|te)$")
    /** Uygulama sanılmaması gereken gündelik kelimeler ("telefonda ara", "ekranda aç") */
    private val NOT_APP = setOf("telefon", "ekran", "internet", "google", "ev", "iş", "okul", "araba", "oda", "bura", "ora", "şura", "dışarı", "hava",
        "bugün", "yarın", "sonra", "önce", "akşam", "sabah", "gece", "rehber", "kişiler", "mesaj", "mesajlar", "arka plan", "ön plan", "liste", "not", "takvim gün")

    /** İlk 1-3 kelimeden uygulama adını ve ekini ayırır: "youtube music'te" → ("youtube music", kalan) */
    private fun splitApp(words: List<String>, isApp: (String) -> Boolean): Pair<String, List<String>>? {
        for (k in 1..minOf(3, words.size - 1)) {
            val head = words.take(k)
            val last = head.last()
            val bases = ArrayList<String>()
            SUFFIX.find(last)?.let { bases += it.groupValues[1].removeSuffix("'") }
            // "Spotify'ı açıp son dinlediğim şarkıyı bul"
            if (words.getOrNull(k) in setOf("açıp", "açarak", "girip", "girerek"))
                Regex("^(.+?)'?(yı|yi|yu|yü|ı|i|u|ü)$").find(last)?.let { bases += it.groupValues[1].removeSuffix("'") }
            for (b in bases) {
                val name = (head.dropLast(1) + b).joinToString(" ").removeSuffix(" uygulaması").removeSuffix(" uygulamasın")
                val app = known(name) ?: name.takeIf { k <= 3 && it.length >= 3 && it !in NOT_APP && isApp(it) }
                if (app != null) return app to words.drop(k)
            }
        }
        return null
    }

    fun parse(c: String, isApp: (String) -> Boolean): AppGoal? {
        val t = c.trim().trimEnd('.', '?', '!')
        val words = t.split(' ').filter { it.isNotBlank() }.dropWhile { it in setOf("bana", "lütfen", "hemen", "şimdi") }
        if (words.size < 2) return null
        val (app, restWords) = splitApp(words, isApp) ?: return null
        var rest = restWords.dropWhile { it in setOf("açıp", "açarak", "girip", "girerek", "gidip", "açıp,", "sonra") }.joinToString(" ")
        // Mesaj gönderme başka araçta
        if (Regex(" (yaz|yazar mısın|gönder|yolla|ilet|at|mesaj at)$").containsMatchIn(" $rest")) return null
        // Web adresi ("rastkafiye.com" normalize edilince "rastkafiye com" olur)
        // "show tv" bir kanal adıdır, adres değil: boşluklu yazımda yalnızca com/net/org ya da ardından "sitesi/adresi" gelirse
        Regex("([a-z0-9-]+(?:\\.[a-z0-9-]+)*)(?:\\.|\\s)(com|net|org|io|app|dev|tv|info|gov|edu|co)(?:(?:\\.|\\s)(tr|uk|de))?(?=\\s|$|/)").findAll(rest).firstOrNull { m ->
            val after = rest.substring(m.range.last + 1).trim()
            m.value.contains('.') || m.groupValues[2] in setOf("com", "net", "org") || Regex("^(sitesi|sitesine|adresi|adresine|sayfasına|sayfası)").containsMatchIn(after)
        }?.let { u ->
            val host = listOf(u.groupValues[1], u.groupValues[2], u.groupValues[3]).filter { it.isNotBlank() }.joinToString(".")
            return AppGoal(app, AppGoal.Kind.URL, url = "https://$host", raw = c)
        }
        val kind = when {
            PLAY_V.containsMatchIn(rest) -> AppGoal.Kind.PLAY
            SEARCH_V.containsMatchIn(rest) -> AppGoal.Kind.SEARCH
            else -> return null
        }
        val season = ordinalBefore(rest, "sezon")
        val episode = ordinalBefore(rest, "bölüm")
        rest = rest.replace(PLAY_V, "").replace(SEARCH_V, "").trim()
            .replace(Regex("(\\d{1,2}\\s*\\.?|birinci|ikinci|üçüncü|dördüncü|beşinci|altıncı|yedinci|sekizinci|dokuzuncu|onuncu|ilk|son)?\\s*(sezonunun|sezonun|sezon|bölümünü|bölümü|bölüm)(?![\\p{L}])\\s*(\\d{1,2})?"), " ")
            .replace(Regex("(?<![\\p{L}\\d])(bana|bir|şu|şunu|hemen|lütfen|uygulamasında|üzerinden|içinde|bölümünü|dizisinin|dizisini|dizisinde|dizisi|filminin|filmini|filmi|programını|programının|kanalını|kanalı|kanalında|filmini aç|şarkıyı|videosunu|videoyu|albümünü|profilini|sayfasını)(?![\\p{L}\\d])"), " ")
            .replace(Regex("'(in|ın|un|ün|nin|nın|nun|nün|i|ı|u|ü|yi|yı|yu|yü|ni|nı)(?=\\s|$)"), "")
            .replace(Regex("\\s+"), " ").trim()
        val query = rest.takeIf { it.isNotBlank() && it !in setOf("film", "dizi", "müzik", "şarkı", "video", "bir film", "bir dizi") }
        val k = if (query == null && kind == AppGoal.Kind.PLAY) AppGoal.Kind.OPEN else kind
        return AppGoal(app, k, query = query, season = season?.takeIf { it > 0 }, episode = episode?.takeIf { it > 0 }, raw = c)
    }
}

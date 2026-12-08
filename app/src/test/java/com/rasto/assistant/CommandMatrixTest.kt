package com.rasto.assistant

import com.rasto.assistant.ai.local.LocalIntentEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gerçek konuşma dilinden yüzlerce komut: her biri doğru araca gitmeli. Her sürümde otomatik çalışır. */
class CommandMatrixTest {
    private val engine = LocalIntentEngine { it in setOf("youtube", "whatsapp", "telegram", "instagram", "kamera", "ayarlar", "spotify", "chrome", "haritalar") }

    private fun check(cases: List<Pair<String, String>>) {
        val bad = cases.mapNotNull { (t, exp) ->
            val got = engine.parse(t).calls.firstOrNull()?.tool
            if (got != exp) "\"$t\" -> $got (beklenen $exp)" else null
        }
        assertEquals("Hatalı komutlar:\n" + bad.joinToString("\n"), 0, bad.size)
    }

    @Test fun temel() = check(listOf(
  "selin'e güzel bir günaydın mesajı yazalım" to "whatsapp_send",
  "Selin için güzel Rusça bir günaydın mesajı yaz" to "whatsapp_send",
  "Ercan'a mesaj yazar mısın nasılsın diye" to "whatsapp_send",
  "annemi ara" to "phone_call", "babamı arar mısın" to "phone_call", "Ahmet'i ara" to "phone_call",
  "Mehmet'e geliyorum diye mesaj at" to "whatsapp_send",
  "WhatsApp'tan Ayşe'ye yolda olduğumu söyle" to "whatsapp_send",
  "Ayşe'ye SMS at geliyorum" to "sms_send",
  "son WhatsApp mesajımı oku" to "whatsapp_read", "Ayla'dan mesaj var mı" to "whatsapp_read",
  "bildirimlerimi oku" to "notifications", "bildirimleri özetle" to "notifications",
  "feneri aç" to "flashlight", "feneri kapat" to "flashlight", "ışığı yak" to "flashlight",
  "sesi kıs" to "volume", "sesi yüzde 50 yap" to "volume", "telefonu sessize al" to "phone_mode",
  "parlaklığı artır" to "brightness", "wifi'yi aç" to "wifi", "bluetooth'u kapat" to "bluetooth",
  "pil kaç" to "battery_info", "saat kaç" to "time_date", "bugün günlerden ne" to "time_date",
  "yarın sabah 7'de alarm kur" to "alarm", "beni 20 dakika sonra uyandır" to "alarm",
  "10 dakikalık zamanlayıcı kur" to "timer", "yarım saat sonra çamaşırı hatırlat" to "reminder",
  "bugün hava nasıl" to "weather", "yarın İzmir'de yağmur yağacak mı" to "weather",
  "dolar kaç TL" to "currency", "günün haberleri" to "news",
  "Tarkan Şımarık aç" to "youtube", "Sezen Aksu'dan bir şarkı çal" to "youtube", "müziği durdur" to "media_control", "sonraki şarkı" to "media_control",
  "instagram'ı aç" to "open_app", "spotify aç" to "open_app",
  "Kadıköy'e yol tarifi" to "navigation", "en yakın eczane" to "navigation",
  "süt almayı yapılacaklara ekle" to "todo", "yapılacaklarım neler" to "todo",
  "bugün neler var" to "agenda", "yarın saat 3'te toplantı ekle" to "calendar_add",
  "galerimdeki son fotoğrafı göster" to "media_find", "son çektiğim videoyu bul" to "media_find",
  "telefonumdaki şarkıları listele" to "media_find", "son ekran görüntüsünü göster" to "media_find",
  "son fotoğrafı WhatsApp'tan Ayla'ya gönder" to "media_find", "son çektiğim fotoğrafı telegram'dan Ercan'a gönder" to "media_find",
  "10 saniye sonra selfie çek" to "camera", "fotoğraf çek" to "camera", "kamerayı aç" to "camera", "ön kamerayı aç" to "camera",
  "beş saniye sonra video kaydına başla" to "camera", "video kaydını durdur" to "camera", "bir selfie çeksene" to "camera",
  "önceki uygulamaya dön" to "screen_action", "ekran görüntüsü al" to "screen_action", "ana ekrana dön" to "screen_action",
  "en sevdiğim renk mavi bunu hatırla" to "memory", "en sevdiğim rengi hatırlıyor musun" to "memory",
  "merhaba nasıl denir ingilizce" to "translate", "100 dolar kaç euro" to "currency", "12 çarpı 7 kaç eder" to "calculator",
  "son aradığım kişi kim" to "call_log", "Ahmet'in numarası ne" to "contact_lookup",
  "dünyanın en büyük okyanusu hangisi" to "web_search",
))

    @Test fun gunlukKonusma() = check(listOf(
  "roza annemi bir arasana" to "phone_call", "babamı ara lütfen" to "phone_call", "Bekir 2'yi ara" to "phone_call",
  "Ayşe'ye eve geç geleceğimi söyle" to "whatsapp_send", "anneme whatsapptan iyi geceler yaz" to "whatsapp_send",
  "Ercan'a yazsana yarın görüşelim" to "whatsapp_send", "Mehmet'e bir mesaj gönder" to "whatsapp_send",
  "anneme doğum günü mesajı yaz" to "whatsapp_send", "Ercan'a özür dileyen bir mesaj at" to "whatsapp_send",
  "kim yazmış" to "whatsapp_read", "whatsapptan bana ne gelmiş" to "whatsapp_read", "Ercan ne yazmış" to "whatsapp_read",
  "ışığı kapat" to "flashlight", "el fenerini yak" to "flashlight",
  "sesi biraz aç" to "volume", "sesi sonuna kadar aç" to "volume", "sessiz moda al" to "phone_mode", "titreşime al" to "phone_mode",
  "ekranı biraz karart" to "brightness", "internetimi aç" to "mobile_data",
  "tamamen ekranın ışığını aç full aç" to "brightness", "Ekran ışığını tamamen ekranı şeyini aç" to "brightness", "ekranın ışığını kıs" to "brightness",
  "sabah sekize alarm kur" to "alarm", "yarın 6 buçukta uyandır beni" to "alarm", "sıradaki alarmım ne zaman" to "agenda",
  "5 dakika say" to "timer", "15 dakika sonra ilacımı hatırlat" to "reminder", "akşam 8'de çöpü çıkarmayı hatırlat" to "reminder",
  "dışarısı soğuk mu" to "weather", "hava yağmurlu mu" to "weather", "Ankara'da hava kaç derece" to "weather",
  "euro ne kadar" to "currency", "altın kaç lira" to "currency",
  "Kallavi şarkısını aç" to "youtube", "biraz müzik aç" to "youtube", "Duman çal" to "youtube", "son şarkıyı tekrar aç" to "youtube",
  "şarkıyı durdur" to "media_control", "müziği devam ettir" to "media_control", "bir sonraki şarkıya geç" to "media_control",
  "youtube'u aç" to "open_app", "kamera uygulamasını aç" to "camera", "ayarları aç" to "open_settings",
  "eve nasıl giderim" to "navigation", "yakındaki benzinlik" to "navigation",
  "ekmek almayı unutma diye not al" to "notes", "notlarımı oku" to "notes",
  "bugün planım ne" to "agenda", "yarın akşam 7'de doktor randevusu ekle" to "calendar_add",
  "galeriden son resmi bul" to "media_find", "bugün çektiğim fotoğrafları göster" to "media_find", "son indirdiğim pdf'i bul" to "media_find",
  "whatsapp'tan gelen son fotoğrafı göster" to "media_find", "son videoyu Ercan'a at" to "media_find",
  "selfie çek" to "camera", "3 saniye sonra fotoğraf çek" to "camera", "ön kamerayla 10 saniye sonra fotoğraf çek" to "camera", "15 saniyelik video çek" to "camera",
  "geri dön" to "screen_action", "son uygulamalar" to "screen_action", "telefonu kilitle" to "screen_action",
  "bunu hatırla annemin doğum günü 5 mayıs" to "memory", "neyi hatırlıyorsun" to "memory",
  "teşekkür ederim ingilizce nasıl denir" to "translate", "bunu rusçaya çevir" to "translate",
"50 kilometre kaç mil" to "unit_convert",
  "kimler aradı" to "call_log", "cevapsız arama var mı" to "call_log",
  "Türkiye'nin nüfusu kaç" to "web_search", "einstein kimdir" to "web_search",
))

    @Test fun kirilRehber() {
        val list = listOf(
            com.rasto.assistant.tools.ContactMatcher.Candidate("1", "Мария", "+79001112233"),
            com.rasto.assistant.tools.ContactMatcher.Candidate("2", "Ercan Yılmaz", "05321112233"),
            com.rasto.assistant.tools.ContactMatcher.Candidate("4", "Melek", "0533"),
        )
        for (q in listOf("mariya", "mariya'ya", "Mariya", "marya"))
            assertEquals(q, "Мария", com.rasto.assistant.tools.ContactMatcher.resolve(q, list).first?.name)
        assertEquals("mariya", com.rasto.assistant.core.text.TurkishText.asciiFold("Мария").lowercase())
    }

    @Test fun argumanlar() {
        val a = engine.parse("Ercan'a yazsana yarın görüşelim").calls[0]
        assertEquals("ercan", a.args["contact"]); assertEquals("Yarın görüşelim", a.args["message"])
        assertEquals(300, engine.parse("5 dakika say").calls[0].args["seconds"])
        assertEquals("Adım ROZA. Rasto tarafından geliştirilmiş bir asistanım.", engine.parse("Senin adın ne?").calls[0].args["text"])
        // Sohbet: kısa cevap + "ben bir asistanım"; kimsin → Rasto tarafından geliştirildim
        for (q in listOf("Nasılsın", "iyi misin", "Naber", "nasıl gidiyor", "Selam", "merhaba Roza", "Ne yapıyorsun?", "Selamün aleyküm")) {
            val r = engine.parse(q).calls[0]
            assertEquals(q, "say", r.tool)
            assertTrue(q, (r.args["text"] as String).contains("işlerini kolaylaştırmak için yaratıldım"))
        }
        for (q in listOf("Sen kimsin?", "kendini tanıt", "Seni kim yaptı?"))
            assertTrue(q, (engine.parse(q).calls[0].args["text"] as String).contains("Rasto tarafından geliştirilmiş"))
        // Telegram ("tel ekrandan" diye duyulsa da) ve birden çok alıcı
        assertEquals("telegram_send", engine.parse("tel ekrandan Bekir'e mesaj yazar mısın").calls[0].tool)
        assertEquals("telegram_send", engine.parse("Bekir'e mesaj yaz Telegram").calls[0].tool)
        assertEquals(listOf("bekir"), engine.parse("Bekir'e mesaj yaz Telegram").calls.map { it.args["contact"] })
        assertEquals(listOf("bekir", "ercan"), engine.parse("WhatsApp'tan Bekir ve Ercan'a mesaj gönderelim").calls.map { it.args["contact"] })
        assertEquals(listOf("bekir", "ercan"), engine.parse("Bekir ile Ercan'a merhaba gönder").calls.map { it.args["contact"] })
        assertEquals("open_app", engine.parse("telegramı aç").calls[0].tool)
        // Diğer uygulamalar ve SMS
        val ig = engine.parse("Instagram'dan Ercan'a merhaba yaz").calls[0]
        assertEquals("app_message", ig.tool); assertEquals("instagram", ig.args["app"]); assertEquals("Merhaba", ig.args["message"])
        assertEquals("tiktok", engine.parse("TikTok'tan Ayşe'ye selam gönder").calls[0].args["app"])
        assertEquals("messenger", engine.parse("Messenger'dan Ali'ye naber yaz").calls[0].args["app"])
        assertEquals("sms_send", engine.parse("Bekir'e SMS ile yarın geliyorum yaz").calls[0].tool)
        assertEquals(listOf("ercan", "ayşe"), engine.parse("Ercan ve Ayşe'ye instagramdan selam yaz").calls.map { it.args["contact"] })
        assertEquals("open_app", engine.parse("instagramı aç").calls[0].tool)
        // Sosyal medya istatistikleri
        assertEquals(mapOf("app" to "instagram", "what" to "likes"), engine.parse("Instagram'daki beğenileri analiz et").calls[0].args)
        assertEquals(mapOf("app" to "tiktok", "what" to "last_post"), engine.parse("TikTok'taki son videomun durumu nedir?").calls[0].args)
        assertEquals("profile", engine.parse("Instagram'da kaç takipçim var").calls[0].args["what"])
        assertEquals(listOf("instagram", "tiktok"), engine.parse("Instagram'daki beğenileri analiz et tiktoktaki son videomun durumu nedir?").calls.map { it.args["app"] })
        val sr = com.rasto.assistant.access.SocialReader
        assertEquals(12500L, sr.parseCount("12,5 B")); assertEquals(1234L, sr.parseCount("1.234")); assertEquals(1200000L, sr.parseCount("1,2 Mn"))
        assertEquals(124L, sr.extract(listOf("ahmet ve diğer 123 kişi beğendi"))["likes"])
        assertEquals(mapOf("posts" to 12L, "followers" to 1234L, "following" to 321L), sr.extract(listOf("12", "gönderi", "1.234", "takipçi", "321", "takip")))
        assertEquals(null, sr.extract(listOf("View all 7 comments"))["views"])
        // YouTube Studio
        assertEquals("views48", engine.parse("YouTube studioda son 48 saatlik izlenme kaç").calls[0].args["what"])
        assertEquals("revenue", engine.parse("bugün kaç dolar kazandım").calls[0].args["what"])
        assertEquals("subs_today", engine.parse("bugün kaç abone geldi").calls[0].args["what"])
        assertEquals("youtube", engine.parse("youtube'da tarkan şarkısı aç").calls[0].tool)
        // Uygulama içi görevler
        assertEquals("app_task", engine.parse("Trendyol'da kablosuz kulaklık ara").calls[0].tool)
        // Uygulamalarım: uygulama adı söylenmeyen istekler
        assertEquals("@film", engine.parse("Breaking Bad dizisini aç").calls[0].args["app"])
        assertEquals("kurtlar vadisi", engine.parse("Kurtlar Vadisi'ni izle").calls[0].args["query"])
        assertEquals("@tv", engine.parse("TRT 1'i aç").calls[0].args["app"])
        assertEquals("@tv", engine.parse("Show TV kanalını aç").calls[0].args["app"])
        assertEquals("https://orneksite.com", engine.parse("orneksite.com'a gir").calls[0].args["url"])
        assertEquals("@shop", engine.parse("alışverişte kablosuz kulaklık ara").calls[0].args["app"])
        val wa = engine.parse("WhatsApp'tan Ercan'a merhaba yaz").calls[0]
        assertEquals(listOf("ercan", "Merhaba", true), listOf(wa.args["contact"], wa.args["message"], wa.args["_explicit"]))
        assertEquals(listOf("app_task", "brightness"), engine.parse("Netflix'te bir film aç, sonra ekran parlaklığını yüzde 30'a indir").calls.map { it.tool })
        val st = com.rasto.assistant.tools.StudioParser.parse(listOf("Mevcut abone sayısı", "1.234", "+56 son 28 gün içinde", "Son 28 gün", "Görüntüleme", "12,5 B", "Gerçek zamanlı", "Son 48 saat", "3.456", "Görüntüleme"))
        assertEquals(3456L, st.views48h); assertEquals(1234L, st.subscribers); assertEquals("+56", st.subsChange); assertEquals(12500L, st.views28)
        assertEquals("US$12,34", com.rasto.assistant.tools.StudioParser.parse(listOf("Gelir", "Son 28 gün", "Tahmini gelir", "US$12,34")).revenue)
        // WhatsApp grubu ve mesajın içindeki nokta
        val g = engine.parse("WhatsApp'tan üçsilahşor grubuna biz öyle şeylerle ilgilenmiyoruz. Canım yazar mısın?").calls
        assertEquals(1, g.size); assertEquals("üçsilahşor grubu", g[0].args["contact"]); assertEquals(true, g[0].args["group"])
        assertEquals("Biz öyle şeylerle ilgilenmiyoruz canım", g[0].args["message"])
        assertEquals("aile grubu", engine.parse("aile grubuna akşam yemeğe geliyorum yaz").calls[0].args["contact"])
        assertEquals(listOf("whatsapp_send", "flashlight"), engine.parse("Ercan'a merhaba yaz. Sonra feneri aç.").calls.map { it.tool })
        assertEquals("nasılsın iyi misin", com.rasto.assistant.ai.AgentEngine.stripDictationTail("nasılsın iyi misin yazalım ikisine de"))
        assertEquals("yarın görüşürüz", com.rasto.assistant.ai.AgentEngine.stripDictationTail("yarın görüşürüz ikisine de gönder"))
        assertEquals("flashlight", engine.parse("hey roza feneri aç").calls[0].tool)
        assertEquals("max", engine.parse("tamamen ekranın ışığını aç full aç").calls[0].args["action"])
        assertEquals("min", engine.parse("ekranı tamamen karart").calls[0].args["action"])
        val multi = engine.parse("Ercan'a ve Bekir'e günaydın yaz").calls
        assertEquals(listOf("ercan", "bekir"), multi.map { it.args["contact"] })
        assertEquals(listOf("Günaydın", "Günaydın"), multi.map { it.args["message"] })
        assertEquals(2, engine.parse("Ercan'a hem de Bekir'e merhaba yaz").calls.size)
        assertEquals("ercan", engine.parse("Ercan ne yazmış").calls[0].args["contact"])
        assertEquals("selin", engine.parse("Selin için güzel Rusça bir günaydın mesajı yaz").calls[0].args["contact"])
        assertEquals("off", engine.parse("ışığı kapat").calls[0].args["state"])
    }
}

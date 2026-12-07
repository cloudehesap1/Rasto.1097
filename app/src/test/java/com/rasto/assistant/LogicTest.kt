package com.rasto.assistant

import com.rasto.assistant.ai.local.LocalIntentEngine
import com.rasto.assistant.ai.local.TimeParser
import com.rasto.assistant.core.text.TurkishText
import com.rasto.assistant.tools.ContactMatcher
import com.rasto.assistant.tools.calc.Calculator
import com.rasto.assistant.tools.calc.UnitConverter
import com.rasto.assistant.wake.WakeMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class LogicTest {
    private val apps = setOf("whatsapp", "instagram", "youtube", "ayarlar")
    private val engine = LocalIntentEngine { apps.contains(it) }

    private fun tools(t: String) = engine.parse(t).calls.map { it.tool }

    @Test fun flashlightSynonyms() {
        for (t in listOf("Feneri aç", "El fenerini çalıştır", "Işığı yak", "Telefonun ışığını aç")) {
            val p = engine.parse(t)
            assertEquals(t, listOf("flashlight"), p.calls.map { it.tool })
            assertEquals("on", p.calls[0].args["state"])
        }
        assertEquals("off", engine.parse("feneri kapat").calls[0].args["state"])
    }

    @Test fun volumeSynonyms() {
        assertEquals("down", engine.parse("Sesini kıs").calls[0].args["action"])
        assertEquals("down", engine.parse("Biraz daha az duyulsun").calls[0].args["action"])
        val p = engine.parse("Ses seviyesini yüzde 30 yap").calls[0]
        assertEquals("set", p.args["action"]); assertEquals(30, p.args["level"])
    }

    @Test fun multiStep() {
        val p = engine.parse("Roza, birazdan dışarı çıkacağım. Annemi ara, sonra da bana yarım saat sonrasına alarm kur.")
        assertEquals(listOf("phone_call", "alarm"), p.calls.map { it.tool })
        assertEquals(30, p.calls[1].args["in_minutes"])
        val q = engine.parse("anneme eve geç geleceğimi söyle, sonra da YouTube'dan müzik aç")
        assertEquals(listOf("whatsapp_send", "youtube"), q.calls.map { it.tool })
        assertEquals("Eve geç geleceğim", q.calls[0].args["message"])
    }

    @Test fun whatsapp() {
        val s = engine.parse("Angelica'ya seni özledim yaz").calls[0]
        assertEquals("whatsapp_send", s.tool); assertEquals("angelica", s.args["contact"]); assertEquals("Seni özledim", s.args["message"])
        assertEquals("angelica", engine.parse("Angelica'dan mesaj var mı?").calls[0].args["contact"])
        assertEquals(listOf("whatsapp_read"), tools("son WhatsApp mesajımı oku"))
    }

    @Test fun misc() {
        assertEquals(listOf("open_app"), tools("instagram'ı aç"))
        assertEquals(listOf("youtube"), tools("Tarkan aç"))
        assertEquals(listOf("contact_lookup"), tools("Ahmet'in numarası ne?"))
        assertEquals(listOf("call_log"), tools("son aradığım kişiyi göster"))
        assertEquals(listOf("currency"), tools("100 dolar kaç TL"))
        assertEquals(listOf("weather"), tools("yarın Ankara'da hava nasıl"))
        assertEquals(listOf("news"), tools("bugün dünyada neler oldu"))
        assertEquals(listOf("bluetooth"), tools("Roza, Bluetooth'u aç."))
        assertEquals(listOf("calculator"), tools("150'nin yüzde 20'si kaç"))
        val y = engine.parse("roza kallavi şarkısını aç").calls
        assertEquals(listOf("youtube"), y.map { it.tool }); assertEquals("kallavi", y[0].args["query"])
        assertEquals(listOf("youtube"), tools("Tarkan'ın Kuzu Kuzu şarkısını çal"))
        assertEquals(listOf("volume"), tools("şarkının sesini kıs"))
        assertEquals(listOf("youtube"), tools("kısa bir şarkı aç"))
        assertEquals("dark", engine.parse("gece modunu aç").calls[0].args["mode"])
        assertEquals(false, engine.parse("karanlık modu kapat").calls[0].args["on"])
        assertEquals(listOf("whatsapp_read", "translate"), tools("WhatsApp'tan gelen son mesajı Türkçe'ye çevir"))
        assertEquals("__last_data__", engine.parse("bunu Türkçeye çevir").calls[0].args["text"])
        assertEquals(listOf("web_search"), tools("Jamaika'nın başkenti neresi"))
        assertEquals(listOf("todo"), tools("süt almayı yapılacaklara ekle"))
        assertEquals("add", engine.parse("süt almayı yapılacaklara ekle").calls[0].args["action"])
        assertEquals(listOf("agenda"), tools("yarın neler var"))
        assertEquals("next_alarm", engine.parse("sıradaki alarm ne zaman").calls[0].args["day"])
        assertEquals(listOf("sms_send"), tools("Ahmet'e merhaba diye sms at"))
        assertEquals(listOf("notifications"), tools("bildirimlerimi oku"))
        assertEquals("previous_app", engine.parse("önceki uygulamaya geç").calls[0].args["action"])
        assertEquals("recall", engine.parse("benim en sevdiğim müzik türünü hatırlıyor musun").calls[0].args["action"])
        assertEquals("tomorrow", engine.parse("bir de yarın için alarm kur").calls[0].args["day"])
        assertEquals("__last_song__", engine.parse("son dinlediğim şarkıyı aç").calls[0].args["query"])
        assertEquals(listOf("youtube"), tools("YouTube'u aç, sonra son dinlediğim şarkıyı bul ve oynat"))
        assertEquals(listOf("calendar_add"), tools("yarın saat 3'te toplantı ekle"))
        assertEquals(listOf("whatsapp_draft"), tools("Angelica'ya cevap yaz"))
        val k = engine.parse("Kadir iki kişisine WhatsApp'tan mesaj yaz burada da kar yağıyor bu mesajı Roza tarafından yazılmıştır").calls[0]
        assertEquals("whatsapp_send", k.tool); assertEquals("kadir 2", k.args["contact"])
        assertEquals("Burada da kar yağıyor bu mesajı roza tarafından yazılmıştır", k.args["message"])
        assertEquals("kadir 2", engine.parse("WhatsApp'tan Kadir 2 kişisine mesaj yaz yoldayım").calls[0].args["contact"])
        val nb = engine.parse("Kadir iki kişisine WhatsApp'tan yaz").calls[0]
        assertEquals("whatsapp_send", nb.tool); assertEquals("kadir 2", nb.args["contact"]); assertEquals(null, nb.args["message"])
        assertEquals(listOf("whatsapp_send"), tools("Ahmet'e mesaj at"))
        assertEquals(emptyList<String>(), tools("çöpü dışarı at"))
        val gm = engine.parse("WhatsApp'tan Hakan'a güzel bir günaydın mesajı yaz").calls[0]
        assertEquals("whatsapp_send", gm.tool); org.junit.Assert.assertTrue(com.rasto.assistant.ai.MessageComposer.isComposeRequest(gm.args["message"] as String))
        assertEquals("Geliyorum", engine.parse("Ahmet'e geliyorum mesajını gönder").calls[0].args["message"])
        // Cihaz operatörü
        assertEquals(listOf("media_find", "share_file"), tools("Roza, galerimdeki en son fotoğrafı bul ve WhatsApp'tan Angelica'ya gönder"))
        assertEquals("telegram", engine.parse("Telefonumdaki müziği Telegram'dan Angelica'ya gönder").calls[1].args["app"])
        assertEquals("telegram", engine.parse("Telegram'dan bana gelen son ses dosyasını bul").calls[0].args["source"])
        val sf = engine.parse("10 saniye sonra selfie çek").calls[0]
        assertEquals("camera", sf.tool); assertEquals("front", sf.args["facing"]); assertEquals(10, sf.args["delay"])
        assertEquals("video_stop", engine.parse("video kaydını durdur").calls[0].args["action"])
        assertEquals(listOf("media_find", "share_file", "youtube"), tools("galerideki son fotoğrafımı Angelica'ya gönder, ardından YouTube'u aç ve müzik çal"))
        assertEquals(listOf("whatsapp_send"), tools("Hakan'a fotoğrafını çok beğendim yaz"))
        val rm = com.rasto.assistant.ai.AgentEngine.Companion
        org.junit.Assert.assertTrue(rm.routineMatches("günaydın", "Günaydın") && rm.routineMatches("roza günaydın", "Günaydın") && rm.routineMatches("iyi geceler roza", "iyi geceler"))
        org.junit.Assert.assertTrue(rm.routineMatches("işe gidiyorum", "işe gidiyorum") && rm.routineMatches("ben işe gidiyorum", "işe gidiyorum"))
        org.junit.Assert.assertFalse(rm.routineMatches("hakan'a güzel bir günaydın mesajı yaz", "günaydın"))
        org.junit.Assert.assertFalse(rm.routineMatches("whatsapp'tan hakan'a güzel bir günaydın mesajı yaz", "günaydın"))
        org.junit.Assert.assertFalse(rm.routineMatches("anneme iyi geceler de", "iyi geceler"))
        val mc = com.rasto.assistant.ai.MessageComposer
        for (t in listOf("halini hatırını soracak güzel bir mesaj yaz", "Halini hatırını soracak güzel bir mesaj", "doğum günü mesajı yaz", "kısa ve tatlı bir mesaj", "sen yaz", "nasıl olduğunu soran bir mesaj"))
            org.junit.Assert.assertTrue("compose: $t", mc.isComposeRequest(t))
        for (t in listOf("Burada da kar yağıyor", "Hakan nasılsın iyi misin", "sana bir şey soracağım", "Geliyorum", "Eve geç geleceğim"))
            org.junit.Assert.assertFalse("literal: $t", mc.isComposeRequest(t))
        val tm = mc.javaClass.getDeclaredMethod("template", String::class.java, String::class.java, String::class.java).apply { isAccessible = true }
        val long = "Merhaba Hakan, nasılsın? Uzun zamandır konuşamadık, iyisindir umarım. Neler yapıyorsun, işler nasıl gidiyor?"
        val shorter = tm.invoke(mc, "Hakan", "halini hatırını sor. daha kısa", long) as String
        org.junit.Assert.assertTrue("kısa: $shorter", shorter.length < long.length)
        val me = com.rasto.assistant.ai.MessageEditor
        val base = "Merhaba Ali, yarın maça gidelim mi? Saat 8'de buluşuruz."
        assertEquals("Selam Ali, yarın maça gidelim mi? Saat 8'de buluşuruz.", me.edit(base, "merhaba yerine selam yaz", "Ali"))
        assertEquals("$base Görüşürüz", me.edit(base, "sonuna görüşürüz ekle", "Ali"))
        assertEquals("Merhaba Ali, yarın maça gidelim mi?", me.edit(base, "daha kısa yap", "Ali"))
        org.junit.Assert.assertTrue(me.edit(base, "emoji ekle", "Ali")!!.endsWith("😊"))
        assertEquals("Merhaba Ali, maça gidelim mi? Saat 8'de buluşuruz.", me.edit(base, "yarın kısmını çıkar", "Ali"))
        org.junit.Assert.assertTrue(me.isStructural("hayır, merhaba yerine selam yaz") && me.isStructural("sonuna görüşürüz ekle"))
        assertEquals("Anneciğim", mc.addressOf("annem")); assertEquals("Hakan", mc.addressOf("hakan"))
        val hk = engine.parse("Hakan'a WhatsApp üzerinden mesaj yaz Hakan nasılsın iyi misin yaz").calls[0]
        assertEquals("hakan", hk.args["contact"]); assertEquals("Hakan nasılsın iyi misin", hk.args["message"])
        val lg = engine.parse("Kadir iki kişisine WhatsApp'tan yaz eğer bu mesaj sana geldiyse anla ki proje işe yarıyordur").calls[0]
        assertEquals("kadir 2", lg.args["contact"]); assertEquals("Eğer bu mesaj sana geldiyse anla ki proje işe yarıyordur", lg.args["message"])
        assertEquals("vibrate", engine.parse("telefonu titreşime al").calls[0].args["mode"])
    }

    @Test fun time() {
        val now = LocalDateTime.of(2026, 12, 7, 22, 15)
        assertEquals(LocalDateTime.of(2026, 12, 8, 8, 0), TimeParser.parse("yarın sabah sekize", now)!!.resolve(now))
        assertEquals(LocalDateTime.of(2026, 12, 8, 19, 30), TimeParser.parse("akşam 7 buçukta", now)!!.resolve(now))
        assertEquals(30, TimeParser.parse("yarım saat sonrasına", now)!!.inMinutes)
    }

    @Test fun wake() {
        val w = WakeMatcher()
        assertEquals("feneri aç", w.find("roza feneri aç")!!.trailing)
        // Gerçek Vosk modelinin "Roza" için yazdıkları (tools/wake-eval ölçümü)
        for (t in listOf("rosa", "rozet", "hey rosa", "rosa saat kaç", "rozet müziği aç", "rozet annemi ara", "rozet hava nasıl", "ro za sesi kıs"))
            assertNotNull(t, w.find(t))
        assertEquals("saat kaç", w.find("rozet saat kaç")!!.trailing)
        assertEquals("annemi ara", w.find("hey rosa annemi ara")!!.trailing)
        // Belirsiz gerçek kelimeler: yalnızca tek başına
        assertNotNull(w.find("rıza")); assertNotNull(w.find("razı"))
        // Gündelik konuşma uyandırmaz
        for (t in listOf("rozet taktım", "bu rozeti al", "okulda rozet dağıttılar", "rozet mi taktın", "razı oldum", "rıza gösterdi",
                "Rıza abi geldi", "roman okuyorum", "rota oluştur", "Roma'ya gittim", "koza", "boza içtim", "rahat ol", "rast o",
                "rasto", "bugün hava çok güzel", "ona rosa dedim", "rastladım onu", "pasta yedim", "radyo"))
            assertNull(t, w.find(t))
        val hassas = WakeMatcher(sensitivity = 2)
        assertNull(hassas.find("radyoyu aç")); assertNull(hassas.find("rahat ol")); assertNull(hassas.find("roma çok güzel"))
        assertNotNull(hassas.find("roza")); assertNotNull(hassas.find("rozaa"))
        // Öğrenilmiş biçim
        assertNotNull(WakeMatcher(listOf("lo za")).find("loza feneri aç"))
    }

    @Test fun calc() {
        assertEquals("24", Calculator.format(Calculator.evaluate(Calculator.toExpression("on iki artı üç çarpı dört"))))
        assertEquals("3", Calculator.format(Calculator.evaluate(Calculator.toExpression("dokuzun karekökü"))))
        val (v, f, t) = UnitConverter.parse("5 km kaç mil")!!
        assertTrue(kotlin.math.abs(UnitConverter.convert(v, f, t)!!.output - 3.107) < 0.01)
    }

    @Test fun contacts() {
        val list = listOf(
            ContactMatcher.Candidate("1", "Annem", "0532"),
            ContactMatcher.Candidate("2", "Ahmet Yılmaz", "0533"),
            ContactMatcher.Candidate("3", "Ahmet Kaya", "0534"),
            ContactMatcher.Candidate("4", "Ayşe Demir", "0535"),
        )
        assertEquals("Annem", ContactMatcher.resolve("annemi", list).first?.name)
        assertEquals("Ayşe Demir", ContactMatcher.resolve("ayşe'yi", list).first?.name)
        val (one, many) = ContactMatcher.resolve("ahmet", list)
        assertNull(one); assertEquals(2, many.size)
        assertEquals(true, TurkishText.yesNo("evet gönder"))
    }
}

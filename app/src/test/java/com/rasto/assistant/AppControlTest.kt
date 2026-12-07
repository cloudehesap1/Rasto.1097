package com.rasto.assistant

import com.rasto.assistant.control.AppGoal
import com.rasto.assistant.control.GoalParser
import com.rasto.assistant.control.HeuristicPlanner
import com.rasto.assistant.control.RiskPolicy
import com.rasto.assistant.control.ScreenSnapshot
import com.rasto.assistant.control.UiAction
import com.rasto.assistant.control.UiElement
import com.rasto.assistant.core.text.TurkishText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Universal App Control: doğal dil → görev, ve uygulamadan bağımsız planlayıcının sahte ekranlarda kararları. */
class AppControlTest {
    private val isApp = { n: String -> n in setOf("rec tv", "blutv", "sahibinden") }
    private fun goal(t: String) = GoalParser.parse(TurkishText.normalize(t), isApp)
    private fun el(id: Int, t: String, click: Boolean = true, edit: Boolean = false, top: Int = 500, vid: String = "", sel: Boolean = false, pwd: Boolean = false) =
        UiElement(id, if (edit) UiElement.Role.EDIT else UiElement.Role.BUTTON, t, "", vid, "", click, edit, false, sel, pwd, 0, top, 1000, top + 100)
    private fun screen(vararg e: UiElement) = ScreenSnapshot("x", e.toList())

    @Test fun hedefCozumleme() {
        val n = goal("Netflix'te Breaking Bad'in 3. sezon 5. bölümünü aç")!!
        assertEquals(listOf("netflix", "breaking bad", 3, 5), listOf(n.app, n.query, n.season, n.episode)); assertEquals(AppGoal.Kind.PLAY, n.kind)
        val r = goal("REC TV'de Kurtlar Vadisi'nin üçüncü sezon ikinci bölümünü aç")!!
        assertEquals(listOf("rec tv", "kurtlar vadisi", 3, 2), listOf(r.app, r.query, r.season, r.episode))
        assertEquals(AppGoal.Kind.SEARCH, goal("Trendyol'da kablosuz kulaklık ara")!!.kind)
        assertEquals("kablosuz kulaklık", goal("Trendyol'da kablosuz kulaklık ara")!!.query)
        assertEquals("https://rastkafiye.com", goal("Chrome'da rastkafiye.com sitesine gir")!!.url)
        assertEquals("ahmet", goal("Instagram'da Ahmet'in profilini bul")!!.query)
        assertEquals("youtube music", goal("YouTube Music'te Tarkan çal")!!.app)
        assertEquals("spotify", goal("Spotify'ı açıp son dinlediğim şarkıyı bul")!!.app)
        // Görev olmayanlar
        assertNull(goal("Instagram'dan Hakan'a merhaba yaz")); assertNull(goal("instagram'ı aç")); assertNull(goal("telefonda Ahmet'i ara")); assertNull(goal("bugün hava nasıl"))
    }

    @Test fun dizi_sezon_bolum() {
        val p = HeuristicPlanner(goal("Netflix'te Breaking Bad'in 3. sezon 5. bölümünü aç")!!)
        assertEquals(UiAction.Click(2, "arama"), p.next(screen(el(1, "Ana Sayfa", top = 2200), el(2, "Ara", top = 100, vid = "n:id/search"))))
        val s = screen(el(10, "Dizi, film, oyun ara", edit = true, top = 100))
        assertEquals(UiAction.Type(10, "breaking bad"), p.next(s)); assertEquals(UiAction.Submit(10), p.next(s))
        val r = p.next(screen(el(10, "breaking bad", edit = true, top = 100), el(20, "Breaking Bad", top = 400), el(21, "El Camino", top = 600)))
        assertEquals(20, (r as UiAction.Click).id)
        assertEquals(31, (p.next(screen(el(30, "Oynat"), el(31, "1. Sezon", top = 900))) as UiAction.Click).id)
        assertEquals(42, (p.next(screen(el(40, "1. Sezon"), el(41, "2. Sezon"), el(42, "3. Sezon"))) as UiAction.Click).id)
        assertTrue(p.next(screen(el(50, "3. Sezon", sel = true), el(51, "1. Bölüm"))) is UiAction.Wait)
        assertTrue(p.next(screen(el(50, "3. Sezon", sel = true), el(51, "1. Bölüm"))) is UiAction.Scroll)
        assertEquals(54, (p.next(screen(el(53, "4. Bölüm"), el(54, "5. Bölüm Masum"))) as UiAction.Click).id)
        assertTrue(p.next(screen(el(60, "Duraklat"))) is UiAction.Done)
    }

    @Test fun alisveris_arama_ve_kavram() {
        val t = HeuristicPlanner(goal("Trendyol'da kablosuz kulaklık ara")!!)
        val s = screen(el(1, "Marka, ürün veya kategori ara", edit = true, top = 80))
        assertEquals(UiAction.Type(1, "kablosuz kulaklık"), t.next(s)); assertEquals(UiAction.Submit(1), t.next(s))
        assertTrue(t.next(screen(el(5, "Kablosuz Kulaklık Bluetooth 5.3")) ) is UiAction.Done)
        // "en popüler diziler": arama yerine ekrandaki "Popüler" bölümüne gider
        val b = HeuristicPlanner(goal("BluTV'de en popüler dizileri göster")!!)
        assertEquals(7, (b.next(screen(el(6, "Yeni Eklenenler"), el(7, "Popüler Diziler"))) as UiAction.Click).id)
        // "son dinlediğim": "Son çalınanlar" bölümü
        val sp = HeuristicPlanner(goal("Spotify'da en son dinlediğim albümü oynat")!!)
        assertEquals(9, (sp.next(screen(el(8, "Ana sayfa"), el(9, "Son çalınanlar"))) as UiAction.Click).id)
    }

    /** Gerçek cihaz bulgusu (REC TV): arama büyüteci yazısız; ROZA "Diziler"e takılıyordu */
    @Test fun yazisiz_arama_simgesi() {
        val g = GoalParser.parse(TurkishText.normalize("güreş TV'de Doğu dizisinin 3 sezonunun 2 bölümünü aç")) { it == "güreş tv" }!!
        assertEquals(listOf("doğu", 3, 2), listOf(g.query, g.season, g.episode))
        val p = HeuristicPlanner(g)
        fun ic(id: Int, l: Int, r: Int, t: String = "") = UiElement(id, UiElement.Role.BUTTON, t, "", "", "", true, false, false, false, false, l, 60, r, 160)
        val home = ScreenSnapshot("rec", listOf(ic(1, 40, 150), ic(2, 460, 560), ic(3, 580, 910, "Premium ol"), ic(4, 930, 1020), ic(5, 1040, 1140), el(6, "Diziler", top = 2300)), 2560)
        assertEquals(5, (p.next(home) as UiAction.Click).id)          // en sağdaki yazısız simge (paylaş çıktı)
        assertEquals(UiAction.Back, p.next(screen(el(9, "Bağlantıyı kopyala"))))
        assertEquals(4, (p.next(home) as UiAction.Click).id)          // sıradaki: büyüteç
        assertEquals(UiAction.Type(10, "doğu"), p.next(screen(el(10, "Ara", edit = true, top = 100))))
        assertEquals(UiAction.Submit(10), p.next(screen(el(10, "doğu", edit = true, top = 100))))
        // Sonuç: "Doğu" dizisi (oyuncu "Doğu Demirkol" değil)
        assertEquals(21, (p.next(screen(el(10, "doğu", edit = true, top = 100), el(20, "Doğu Demirkol", top = 900), el(21, "Doğu", top = 400))) as UiAction.Click).id)
        // REC TV dizi sayfası (gerçek ekran görüntüsünden): "1.Sezon · Sezon Seçin" açılır listesi
        val detail = screen(el(30, "Paylaş"), el(31, "Ailesi ve çevresi, Doğu'yu 7 yıldır okuduğu mühendislik bölümünü bitirip", click = false),
            el(32, "1.Sezon · Sezon Seçin", top = 1500), el(33, "Bölüm 1", top = 1700), el(34, "Bölüm 2", top = 1980))
        assertEquals(32, (p.next(detail) as UiAction.Click).id)
        assertEquals(42, (p.next(screen(el(40, "1.Sezon"), el(41, "2.Sezon"), el(42, "3.Sezon"))) as UiAction.Click).id)
        assertTrue(p.next(detail) is UiAction.Wait)   // bölüm listesi yenilensin
        assertEquals(53, (p.next(screen(el(51, "3.Sezon · Sezon Seçin", top = 1500), el(52, "Bölüm 1", top = 1700), el(53, "Bölüm 2", top = 1980))) as UiAction.Click).id)
    }

    /** Gerçek cihaz bulgusu (REC TV, "Prens"): üstteki mini oynatıcı sezon seçici sanıldı, ROZA aşağı kayıp durdu */
    @Test fun mini_oynatici_sezon_secici_degil() {
        val p = HeuristicPlanner(goal("REC TV'de Prens dizisinin 2. sezon 2. bölümünü aç")!!)
        val field = el(10, "prens", edit = true, top = 100)
        p.next(screen(el(9, "Ara", edit = true, top = 100))); p.next(screen(field))   // yaz, gönder
        val mini = el(5, "Prens - 1. Sezon Bölüm 1 00:05 / 38:07", top = 200)
        // Sonuç listesinde mini oynatıcı değil dizinin kendisi seçilir
        assertEquals(21, (p.next(screen(field, mini, el(21, "Prens", top = 500))) as UiAction.Click).id)
        val detail = screen(mini, el(32, "1.Sezon · Sezon Seçin", top = 1500), el(33, "Bölüm 1", top = 1700), el(34, "Bölüm 2", top = 1980))
        assertEquals(32, (p.next(detail) as UiAction.Click).id)                       // seçiciyi aç, aşağı kayma
        assertEquals(42, (p.next(screen(mini, el(41, "1.Sezon"), el(42, "2.Sezon"))) as UiAction.Click).id)
        assertTrue(p.next(detail) is UiAction.Wait)
        assertEquals(54, (p.next(screen(mini, el(52, "2.Sezon · Sezon Seçin", top = 1500), el(53, "Bölüm 1", top = 1700), el(54, "Bölüm 2", top = 1980))) as UiAction.Click).id)
    }

    /** Gerçek cihaz bulgusu (REC TV, Black Mirror): sezonlar "1.S Dublaj", "6.S Altyazı"; "8.7 · 7 sezon" puan/sezon sayısıdır */
    @Test fun kisa_sezon_yazimi() {
        val p = HeuristicPlanner(goal("REC TV'de Black Mirror'ın 3. sezon 2. bölümünü aç")!!)
        val field = el(10, "black mirror", edit = true, top = 100)
        p.next(screen(el(9, "Ara", edit = true, top = 100))); p.next(screen(field))
        assertEquals(21, (p.next(screen(field, el(21, "Black Mirror", top = 500))) as UiAction.Click).id)
        val detail = screen(el(30, "8.7 · 7 Sezon", top = 1100), el(32, "1.S Dublaj · Sezon Seçin", top = 2140), el(33, "Bölüm 1", top = 2380))
        assertEquals(32, (p.next(detail) as UiAction.Click).id)
        val list = screen(el(40, "1.S Dublaj"), el(41, "1.S Altyazı"), el(42, "2.S Dublaj"), el(43, "3.S Dublaj"), el(44, "3.S Altyazı"))
        assertEquals(43, (p.next(list) as UiAction.Click).id)
    }

    /** Kullanıcı isteği: 6/7/8. sezon listede görünmüyorsa yalnızca listeyi yavaşça kaydır; sonra bölüm için yavaşça in */
    @Test fun uzun_sezon_listesi() {
        val p = HeuristicPlanner(goal("REC TV'de Black Mirror'ın 7. sezon 4. bölümünü aç")!!)
        val field = el(10, "black mirror", edit = true, top = 100)
        p.next(screen(el(9, "Ara", edit = true, top = 100))); p.next(screen(field))
        p.next(screen(field, el(21, "Black Mirror", top = 500)))
        val selector = el(32, "1.S Dublaj · Sezon Seçin", top = 2140)
        assertEquals(32, (p.next(screen(selector)) as UiAction.Click).id)
        val sheet = UiElement(50, UiElement.Role.LIST, "", "", "", "", false, false, true, false, false, 0, 1200, 1080, 2300)
        val page1 = screen(selector, sheet, el(40, "1.S Dublaj", top = 1300), el(41, "2.S Dublaj", top = 1500), el(42, "3.S Dublaj", top = 1700))
        val sc = p.next(page1) as UiAction.Scroll
        assertTrue(sc.forward); assertEquals(listOf(0, 1200, 1080, 2300), sc.region)   // sayfa değil liste kaydırılır
        assertEquals(47, (p.next(screen(selector, sheet, el(46, "6.S Altyazı", top = 1300), el(47, "7.S Dublaj", top = 1500))) as UiAction.Click).id)
        assertTrue(p.next(screen(selector)) is UiAction.Wait)
        val noEp = p.next(screen(el(60, "7.S Dublaj · Sezon Seçin", top = 2140)))
        assertTrue(noEp is UiAction.Scroll && noEp.region == null)                         // bölümler için sayfayı kaydır
        assertEquals(64, (p.next(screen(el(63, "Bölüm 3", top = 1600), el(64, "Bölüm 4", top = 1900))) as UiAction.Click).id)
    }

    /** Kullanıcı kararı: yalnızca dizinin/filmin/kanalın sayfası açılır */
    @Test fun yalnizca_sayfayi_ac() {
        val g = goal("Netflix'te Dark'ı aç")!!
        val p = HeuristicPlanner(g)
        // "Kim izliyor?" profil ekranı
        assertEquals(2, (p.next(screen(el(1, "Kim izliyor?", click = false, top = 200), el(2, "Ahmet", top = 600), el(3, "Çocuk", top = 600), el(4, "Profil Ekle", top = 900))) as UiAction.Click).id)
        p.next(screen(el(9, "Ara", top = 100, vid = "x:id/search")))
        val f = el(10, "dark", edit = true, top = 100)
        p.next(screen(f)); p.next(screen(f))
        assertEquals(21, (p.next(screen(f, el(21, "Dark", top = 400))) as UiAction.Click).id)
        assertTrue(p.next(screen(el(30, "Dark"), el(31, "Oynat"))) is UiAction.Done)   // oynatmaya basmaz
        assertTrue(p.titleVisible(screen(el(30, "Dark"), el(31, "Oynat"))))
        // Reklamı geç
        assertEquals(7, (HeuristicPlanner(g).next(screen(el(7, "Reklamı geç"))) as UiAction.Click).id)
        assertEquals("trt 1", goal("REC TV'de TRT 1'i aç")!!.query)
        assertEquals("blutv", goal("Blue TV'de Gibi'yi aç")!!.app)
        assertEquals("show tv", goal("REC TV'de Show TV kanalını aç")!!.query)
    }

    @Test fun giris_ekrani_ve_hassas_islemler() {
        val p = HeuristicPlanner(goal("Netflix'te Dark aç")!!)
        assertTrue(p.next(screen(el(1, "E-posta", edit = true), el(2, "Şifre", edit = true, pwd = true), el(3, "Oturum Aç"))) is UiAction.Fail)
        for (r in listOf("Satın Al", "Şimdi öde", "Gönder", "Sil", "Abone ol", "Siparişi onayla")) assertTrue(r, RiskPolicy.isRisky(r))
        for (r in listOf("Episode 5", "Gönderiler", "Sepete ekle", "Oynat", "Ara", "5. Bölüm")) assertFalse(r, RiskPolicy.isRisky(r))
        assertTrue(RiskPolicy.isBankingApp("com.ziraat.ziraatmobil")); assertFalse(RiskPolicy.isBankingApp("com.netflix.mediaclient"))
    }
}

package com.rasto.assistant.tools

import com.rasto.assistant.access.SocialReader
import com.rasto.assistant.core.ActivityLauncher
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** YouTube Studio ekran metinlerinden sayı çıkarma (saf, test edilebilir). */
object StudioParser {
    data class Stats(
        val views48h: Long? = null,
        val subscribers: Long? = null,
        val subsChange: String? = null,
        val views28: Long? = null,
        val watchHours: String? = null,
        val revenue: String? = null,
        val revenuePeriod: String? = null,
        val period: String? = null,
    )

    private val NUMRX = Regex("^[+\\-−]?\\d[\\d.,]*\\s*(bin|bn|b|k|mn|m|milyon)?$", RegexOption.IGNORE_CASE)
    private val MONEY = Regex("((?:US\\$|\\$|₺|€|TL)\\s?\\d[\\d.,]*|\\d[\\d.,]*\\s?(?:US\\$|\\$|₺|€|TL))")

    private fun isNum(t: String) = NUMRX.matches(t.trim())

    /** i. metinden sonraki birkaç metin içinde ilk sayıyı bulur (etiketli ya da yalın). */
    private fun numberAfter(t: List<String>, i: Int, span: Int = 6, label: Regex? = null): Long? {
        for (j in i until minOf(t.size, i + span + 1)) {
            val s = t[j].trim()
            if (label != null) Regex("(\\d[\\d.,]*\\s*(?:bin|bn|b|k|mn|m|milyon)?)\\s*${label.pattern}", RegexOption.IGNORE_CASE).find(s)
                ?.let { return SocialReader.parseCount(it.groupValues[1]) }
            if (j > i && isNum(s) && !s.startsWith("+") && !s.startsWith("-") && !s.startsWith("−")) return SocialReader.parseCount(s)
        }
        return null
    }

    fun parse(t: List<String>): Stats {
        val low = t.map { it.lowercase() }
        var st = Stats()
        // Son 48 saat görüntüleme
        low.indexOfFirst { Regex("48 ?(saat|hours)").containsMatchIn(it) }.takeIf { it >= 0 }?.let { i ->
            st = st.copy(views48h = numberAfter(t, i, 6, Regex("(görüntüleme|views)")))
        }
        // Abone sayısı
        low.indexOfFirst { Regex("(mevcut abone|abone sayısı|current subscribers|^aboneler$|^abone$|^subscribers$)").containsMatchIn(it.trim()) }
            .takeIf { it >= 0 }?.let { i ->
                val v = Regex("(?:abone sayısı|current subscribers)\\s*[:]?\\s*(\\d[\\d.,]*\\s*(?:bin|b|k|mn|m)?)", RegexOption.IGNORE_CASE).find(t[i])?.groupValues?.get(1)?.let { SocialReader.parseCount(it) }
                st = st.copy(subscribers = v ?: numberAfter(t, i, 3) ?: t.getOrNull(i - 1)?.takeIf { isNum(it) }?.let { SocialReader.parseCount(it) })
                // Son 28 günde değişim: "+12"
                (i..minOf(t.size - 1, i + 4)).map { t[it].trim() }.firstOrNull { Regex("^[+\\-−]\\d[\\d.,]*").containsMatchIn(it) }
                    ?.let { st = st.copy(subsChange = Regex("^[+\\-−]\\d[\\d.,]*").find(it)!!.value) }
            }
        // Dönem ve 28 günlük görüntüleme / oynatma süresi
        low.firstOrNull { Regex("(son \\d+ gün|last \\d+ days|bu ay|geçen ay|this month|last month)").containsMatchIn(it) }
            ?.let { st = st.copy(period = Regex("(son \\d+ gün|last \\d+ days|bu ay|geçen ay|this month|last month)").find(it)!!.value) }
        low.indices.firstOrNull { i -> Regex("^(görüntüleme|views)$").matches(low[i].trim()) && low.subList(maxOf(0, i - 3), i).none { Regex("48 ?(saat|hours)").containsMatchIn(it) } }
            ?.let { i -> st = st.copy(views28 = numberAfter(t, i, 2) ?: t.getOrNull(i - 1)?.takeIf { isNum(it) }?.let { SocialReader.parseCount(it) }) }
        low.indexOfFirst { Regex("(oynatma süresi|izlenme süresi|watch time)").containsMatchIn(it) }.takeIf { it >= 0 }?.let { i ->
            (i until minOf(t.size, i + 3)).map { t[it].trim() }.firstOrNull { Regex("\\d").containsMatchIn(it) && it.length < 20 }
                ?.let { st = st.copy(watchHours = it) }
        }
        // Tahmini gelir
        val ri = low.indexOfFirst { Regex("(tahmini gelir|estimated revenue|^gelir$|^revenue$)").containsMatchIn(it.trim()) }
        if (ri >= 0) {
            (ri until minOf(t.size, ri + 6)).firstNotNullOfOrNull { j -> MONEY.find(t[j])?.value }?.let { st = st.copy(revenue = it.trim(), revenuePeriod = st.period) }
        }
        return st
    }
}

/**
 * YouTube Studio: uygulamayı açar, kontrol panelini ve Analiz/Gelir sekmelerini okur.
 * Yalnızca okur. Studio'nun göstermediği bir sayıyı (ör. bugünkü kazanç) uydurmaz.
 * "Bugün kaç abone geldi" için abone sayısını her okumada telefona kaydeder ve önceki okumayla karşılaştırır.
 */
class YouTubeStudioTool : Tool() {
    override val name = "youtube_studio"
    override val description = "YouTube Studio'dan kanal bilgisi okur: son 48 saat görüntüleme, abone sayısı, bugün gelen abone, tahmini gelir ya da serbest soru"
    override val params = listOf(
        Param("what", ParamType.STRING, "ne", false, listOf("views48", "subs", "subs_today", "revenue", "summary", "ask")),
        Param("question", ParamType.STRING, "kullanıcının sorusu"),
    )
    private val PKG = "com.google.android.apps.youtube.creator"

    private fun fmt(n: Long) = SocialReader.fmt(n)

    /** Abone okumalarını sakla; bugünkü artışı hesapla. */
    private fun subsToday(ctx: ToolContext, now: Long): String? {
        val p = ctx.app.getSharedPreferences("rasto_studio", android.content.Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val list = (p.getString("subs", "") ?: "").split(';').mapNotNull { e ->
            val (ts, v) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            (ts.toLongOrNull() ?: return@mapNotNull null) to (v.toLongOrNull() ?: return@mapNotNull null)
        }
        val today = LocalDate.now(zone)
        fun date(ts: Long) = java.time.Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        // Taban: dünün son okuması, yoksa bugünün ilk okuması
        val base = list.lastOrNull { date(it.first).isBefore(today) } ?: list.firstOrNull { date(it.first) == today }
        val updated = (list + (System.currentTimeMillis() to now)).takeLast(60)
        p.edit().putString("subs", updated.joinToString(";") { "${it.first}:${it.second}" }).apply()
        if (base == null) return null
        val diff = now - base.second
        val at = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(base.first), zone)
        val whenTxt = (if (at.toLocalDate() == today) "bugün " else if (at.toLocalDate() == today.minusDays(1)) "dün " else "${at.toLocalDate().format(DateTimeFormatter.ofPattern("d MMMM", java.util.Locale("tr")))} ") +
            at.format(DateTimeFormatter.ofPattern("HH:mm"))
        val sign = if (diff > 0) "+$diff" else "$diff"
        return "$whenTxt'teki okumamdan bu yana abone değişimi: $sign"
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val what = args.str("what") ?: "summary"
        val pm = ctx.app.packageManager
        if (try { pm.getPackageInfo(PKG, 0); false } catch (_: Exception) { true })
            return ToolResult.fail("YouTube Studio uygulaması yüklü değil; Play Store'dan yükleyip kanal hesabınla giriş yapman gerekiyor.")
        if (com.rasto.assistant.access.RastoAccessibilityService.instance == null)
            return ToolResult.fail("YouTube Studio'yu ekrandan okuyabilmem için erişilebilirlik izni açık olmalı (Ayarlar > Tanılama).")
        if (ctx.app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true)
            return ToolResult.fail("Ekran kilitliyken YouTube Studio'yu okuyamam; kilidi açıp tekrar sor.")
        val launch = pm.getLaunchIntentForPackage(PKG) ?: return ToolResult.fail("YouTube Studio açılamadı.")
        val o = ActivityLauncher.launch(ctx.app, launch, "YouTube Studio")
        if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "YouTube Studio'yu açtım.")
        delay(3500)
        // Kontrol paneli
        SocialReader.clickLabel(PKG, listOf("Kontrol paneli", "Dashboard"), tries = 3)
        val texts = ArrayList(SocialReader.collect(PKG, 3))
        var st = StudioParser.parse(texts)
        // Gerçek zamanlı ve gelir Analiz sekmesinde
        val needAnalytics = what in setOf("views48", "revenue", "ask", "summary") && (st.views48h == null || what == "revenue")
        if (needAnalytics && SocialReader.clickLabel(PKG, listOf("Analiz", "Analytics", "Analizler"), tries = 5)) {
            if (what == "revenue") SocialReader.clickLabel(PKG, listOf("Gelir", "Revenue", "Kazanç"), tries = 5)
            val more = SocialReader.collect(PKG, 4)
            texts.addAll(more)
            val st2 = StudioParser.parse(more)
            st = st.copy(
                views48h = st.views48h ?: st2.views48h, subscribers = st.subscribers ?: st2.subscribers,
                revenue = st2.revenue ?: st.revenue, revenuePeriod = st2.revenuePeriod ?: st2.period ?: st.revenuePeriod,
                views28 = st.views28 ?: st2.views28, watchHours = st.watchHours ?: st2.watchHours,
            )
        }
        if (texts.isEmpty()) return ToolResult.fail("YouTube Studio'yu açtım ama ekrandaki bilgileri okuyamadım.")
        val todayNote = st.subscribers?.let { subsToday(ctx, it) }

        // Serbest soru: telefondaki yapay zekâ yalnızca okunan metinlerden cevaplar
        if (what == "ask") {
            val q = args.str("question") ?: ""
            val llm = if (ctx.c.onDevice.readyModels().any { it.id == "gemma4-e2b" }) ctx.c.onDevice.client("gemma4-e2b") else null
            if (llm != null && q.isNotBlank()) {
                val ans = try {
                    kotlinx.coroutines.withTimeoutOrNull(40_000) {
                        llm.complete(
                            "Sen ROZA'sın. Aşağıda YouTube Studio ekranından okunan metinler var. Kullanıcının sorusunu YALNIZCA bu metinlerdeki sayılara dayanarak, 1-2 kısa Türkçe cümleyle cevapla. Metinlerde yoksa 'Studio ekranında bu bilgiyi göremedim' de; asla sayı uydurma.",
                            listOf("user" to "Ekran metinleri:\n${texts.take(220).joinToString("\n")}\n\nSoru: $q")
                        )
                    }
                } catch (_: Exception) { null }
                if (!ans.isNullOrBlank()) return ToolResult.ok(ans.trim(), info = true)
            }
        }

        fun revenueText(): String = when {
            st.revenue != null -> "Tahmini gelir ${st.revenuePeriod?.let { "($it) " } ?: ""}${st.revenue}. YouTube geliri yaklaşık 2 gün gecikmeli gösterdiği için bugünün kazancını Studio'da bile göremiyorum."
            else -> "YouTube Studio'da gelir bilgisini göremedim (kanal para kazanmıyor olabilir ya da gelir sekmesi farklı görünüyor). Ayrıca YouTube bugünün kazancını gecikmeli gösterir."
        }
        val parts = ArrayList<String>()
        when (what) {
            "views48" -> parts += st.views48h?.let { "Son 48 saatte ${fmt(it)} görüntüleme." } ?: "Son 48 saatlik görüntülemeyi Studio ekranında göremedim."
            "subs" -> parts += st.subscribers?.let { "Kanalında ${fmt(it)} abone var" + (st.subsChange?.let { c -> " (son 28 günde $c)" } ?: "") + "." } ?: "Abone sayısını Studio ekranında göremedim."
            "subs_today" -> {
                if (st.subscribers == null) parts += "Abone sayısını Studio ekranında göremedim."
                else {
                    parts += "Şu an ${fmt(st.subscribers)} abonen var."
                    parts += todayNote?.let { "$it." } ?: "YouTube Studio günlük abone artışını doğrudan göstermiyor. Bugünkü sayıyı kaydettim; bundan sonra sorduğunda bir önceki okumayla karşılaştırıp kaç abone geldiğini söyleyebilirim."
                    st.subsChange?.let { parts += "Son 28 günde $it." }
                }
            }
            "revenue" -> parts += revenueText()
            else -> {
                st.subscribers?.let { parts += "${fmt(it)} abone" + (st.subsChange?.let { c -> " (son 28 günde $c)" } ?: "") }
                st.views48h?.let { parts += "son 48 saatte ${fmt(it)} görüntüleme" }
                st.views28?.let { parts += "${st.period ?: "son 28 gün"} içinde ${fmt(it)} görüntüleme" }
                st.watchHours?.let { parts += "oynatma süresi $it" }
                st.revenue?.let { parts += "tahmini gelir ${st.revenue}" }
                if (parts.isEmpty()) return ToolResult.fail("YouTube Studio'yu açtım ama sayıları ekrandan okuyamadım; ekran görüntüsü atarsan okumayı düzeltirim.")
                return ToolResult.ok("Kanalın: " + parts.joinToString(", ") + ".", info = true)
            }
        }
        return ToolResult.ok(parts.joinToString(" "), info = true)
    }
}

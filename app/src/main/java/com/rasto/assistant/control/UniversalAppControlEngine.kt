package com.rasto.assistant.control

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import com.rasto.assistant.AppContainer
import com.rasto.assistant.access.AccessibilityActionEngine
import com.rasto.assistant.access.AppScreenAnalyzer
import com.rasto.assistant.access.RastoAccessibilityService
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.tools.InstalledApps
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** AppDiscoveryEngine: doğal dildeki uygulama adını cihazdaki pakete çevirir. */
object AppDiscoveryEngine {
    private val PACKAGES = mapOf(
        "netflix" to listOf("com.netflix.mediaclient"), "blutv" to listOf("com.blutv.android", "com.dmc.blutv"), "spotify" to listOf("com.spotify.music"),
        "youtube music" to listOf("com.google.android.apps.youtube.music"), "disney+" to listOf("com.disney.disneyplus"), "prime video" to listOf("com.amazon.avod.thirdpartyclient"),
        "exxen" to listOf("com.exxen.android"), "trendyol" to listOf("trendyol.com"), "hepsiburada" to listOf("com.pozitron.hepsiburada"), "amazon" to listOf("com.amazon.mShop.android.shopping"),
        "chrome" to listOf("com.android.chrome"), "instagram" to listOf("com.instagram.android"), "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "facebook" to listOf("com.facebook.katana"), "x" to listOf("com.twitter.android"), "galeri" to listOf("com.miui.gallery", "com.google.android.apps.photos", "com.sec.android.gallery3d"),
        "google fotoğraflar" to listOf("com.google.android.apps.photos"), "haritalar" to listOf("com.google.android.apps.maps"), "gmail" to listOf("com.google.android.gm"),
        "play store" to listOf("com.android.vending"), "ayarlar" to listOf("com.android.settings"),
    )
    data class Found(val label: String, val pkg: String)
    fun find(ctx: Context, name: String): Found? {
        val pm = ctx.packageManager
        if (name.startsWith("pkg:")) {
            val p = name.removePrefix("pkg:")
            return try { Found(pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString(), p) } catch (_: Exception) { null }
        }
        PACKAGES[name]?.firstOrNull { p -> try { pm.getPackageInfo(p, 0); true } catch (_: Exception) { false } }?.let { p ->
            return Found(try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { name }, p)
        }
        return InstalledApps.find(ctx, name)?.let { Found(it.label, it.pkg) }
    }
}

/**
 * AppCapabilityRegistry + AppInteractionHistory: uygulama başına öğrenilenler (telefonda, yerel).
 * Koordinat değil anlam saklanır: arama için dokunulan etiket, son sonuç, uygulama sürümü.
 * Sürüm değişince öğrenilen yol yine denenir ama ekranda o etiket yoksa yok sayılır (körü körüne güvenilmez).
 */
class AppMemory(ctx: Context) {
    private val p = ctx.getSharedPreferences("rasto_app_control", Context.MODE_PRIVATE)
    private fun obj(pkg: String) = try { JSONObject(p.getString(pkg, "{}")!!) } catch (_: Exception) { JSONObject() }
    fun searchLabel(pkg: String): String? = obj(pkg).optString("search", "").ifBlank { null }
    fun record(pkg: String, version: Long, ok: Boolean, searchLabel: String?, note: String) {
        val o = obj(pkg)
        o.put("version", version); o.put("last", note.take(200)); o.put("lastAt", System.currentTimeMillis())
        o.put(if (ok) "ok" else "fail", o.optInt(if (ok) "ok" else "fail") + 1)
        if (ok && searchLabel != null) o.put("search", searchLabel)
        p.edit().putString(pkg, o.toString()).apply()
    }
    fun a11yBlocked(pkg: String, blocked: Boolean) { val o = obj(pkg); o.put("blocked", blocked); p.edit().putString(pkg, o.toString()).apply() }
}

/** AppStateVerifier: ekran değişti mi, medya gerçekten çalıyor mu? */
object AppStateVerifier {
    suspend fun waitForChange(an: AppScreenAnalyzer, before: String, ms: Long, pkg: String? = null): ScreenSnapshot? {
        var waited = 0L
        while (waited < ms) {
            delay(300); waited += 300
            val s = an.capture(pkg) ?: continue
            if (s.signature != before) { delay(400); return an.capture(pkg) ?: s }
        }
        return null
    }

    /** Bildirim erişimi açıksa MediaSession üzerinden: bu uygulama şu an oynatıyor mu? null = bilinmiyor */
    fun isPlaying(ctx: Context, pkg: String): Boolean? = try {
        val msm = ctx.getSystemService(MediaSessionManager::class.java)
        val cn = ComponentName(ctx, com.rasto.assistant.service.RastoNotificationListener::class.java)
        val sessions = msm.getActiveSessions(cn).filter { it.packageName == pkg }
        if (sessions.isEmpty()) null else sessions.any { it.playbackState?.state == PlaybackState.STATE_PLAYING }
    } catch (_: Exception) { null }
}

/**
 * UniversalAppControlEngine: AppTaskPlanner (kurallar + Gemma) → AppTaskExecutor (adım döngüsü) →
 * AppStateVerifier (her adımda ekran değişimi, sonunda gerçek durum) → AppErrorRecoveryEngine (etkisiz adım,
 * yanlış ekran, geri dönme). Hassas düğmelerde (satın al, öde, gönder, sil…) durur ve kullanıcı onayı ister.
 */
class UniversalAppControlEngine(private val ctx: Context, private val c: AppContainer) {

    data class Outcome(val ok: Boolean, val speech: String, val approvalLabel: String? = null)

    /** Onay bekleyen görev (tek seferde bir tane) */
    private class Pending(val goal: AppGoal, val pkg: String, val appLabel: String, val planner: HeuristicPlanner, val label: String, val log: MutableList<String>, val llmCalls: Int)
    companion object { @Volatile private var pending: Pending? = null }

    private val an = AppScreenAnalyzer()
    /** Okunacak uygulama paketi (pencere seçimi için) */
    private var capPkg: String? = null

    /** Tanılama için son görevin özeti (Ayarlar > Tanılama'da görünür) */
    private fun saveDebug(goal: AppGoal, log: List<String>, result: String, snap: ScreenSnapshot?) {
        try {
            ctx.getSharedPreferences("rasto_app_control_debug", Context.MODE_PRIVATE).edit().putString("last", buildString {
                appendLine("Görev: ${goal.raw} → ${goal.app}/${goal.kind} sorgu=${goal.query} sezon=${goal.season} bölüm=${goal.episode}")
                appendLine("Sonuç: $result")
                appendLine("Adımlar: ${log.joinToString(", ").ifBlank { "yok" }}")
                appendLine("Pencereler: ${an.lastWindows}")
                appendLine("Son ekran (${snap?.pkg ?: "okunamadı"}, ${snap?.elements?.size ?: 0} öğe):")
                appendLine(snap?.describe(40) ?: "-")
            }.take(6000)).apply()
        } catch (_: Exception) { }
    }
    private val memory = AppMemory(ctx)

    private suspend fun foreground(pkg: String, ms: Long): Boolean {
        var w = 0L
        while (w < ms) { if (RastoAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString() == pkg) return true; delay(300); w += 300 }
        return false
    }

    suspend fun run(goal: AppGoal): Outcome {
        if (RastoAccessibilityService.instance == null)
            return Outcome(false, "Uygulamaları senin yerine kullanabilmem için erişilebilirlik izni açık olmalı (Ayarlar > Tanılama).")
        if (ctx.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true)
            return Outcome(false, "Ekran kilitliyken uygulamaları kullanamam; kilidi açıp tekrar söyle.")
        val app = AppDiscoveryEngine.find(ctx, goal.app) ?: return Outcome(false, "Telefonunda \"${goal.app}\" adlı bir uygulama bulamadım.")
        // Web adresi: doğrudan tarayıcıda aç
        if (goal.kind == AppGoal.Kind.URL && goal.url != null) {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(goal.url)).setPackage(app.pkg)
            val o = ActivityLauncher.launch(ctx, i, app.label)
            return if (o == ActivityLauncher.Outcome.OPENED && foreground(app.pkg, 5000)) Outcome(true, "${app.label}'da ${goal.url.removePrefix("https://")} açıldı.")
            else Outcome(false, "${app.label}'da adresi açamadım (${o.name.lowercase()}).")
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return Outcome(false, "${app.label} açılamıyor.")
        val o = ActivityLauncher.launch(ctx, launch, app.label)
        if (o != ActivityLauncher.Outcome.OPENED || !foreground(app.pkg, 8000))
            return Outcome(false, if (o == ActivityLauncher.Outcome.BLOCKED) "Telefon ${app.label}'ı arka plandan açmamı engelledi (Ayarlar > Tanılama)." else "${app.label}'ı açtım ama ekrana geldiğini göremedim.")
        delay(1800)
        if (goal.kind == AppGoal.Kind.OPEN) return Outcome(true, "${app.label} açıldı.")
        val planner = HeuristicPlanner(goal, memory.searchLabel(app.pkg))
        capPkg = app.pkg
        return loop(goal, app.pkg, app.label, planner, ArrayList(), 0)
    }

    /** Kullanıcı riskli düğmeye "evet" dedi: kaldığı yerden devam */
    suspend fun resume(approved: Boolean): Outcome {
        val p = pending ?: return Outcome(false, "Onay bekleyen bir uygulama işlemi yok.")
        pending = null
        capPkg = p.pkg
        if (!approved) return Outcome(true, "Tamam, \"${p.label}\" düğmesine basmadım.")
        val snap = an.capture(capPkg) ?: return Outcome(false, "Ekranı okuyamadım.")
        val el = snap.elements.firstOrNull { it.clickable && it.label == p.label } ?: snap.elements.firstOrNull { it.label == p.label }
            ?: return Outcome(false, "\"${p.label}\" düğmesi artık ekranda değil; işlemi yapmadım.")
        val node = an.nodes[el.id] ?: return Outcome(false, "Düğmeye ulaşamadım.")
        AccessibilityActionEngine.click(node)
        p.log += "onaylı: ${p.label}"
        val changed = AppStateVerifier.waitForChange(an, snap.signature, 4000, capPkg)
        if (changed == null) return Outcome(false, "\"${p.label}\" düğmesine bastım ama ekranda bir değişiklik olmadı; işlemin gerçekleştiğini doğrulayamadım.")
        return loop(p.goal, p.pkg, p.appLabel, p.planner, p.log, p.llmCalls)
    }

    private suspend fun loop(goal: AppGoal, pkg: String, label: String, planner: HeuristicPlanner, log: MutableList<String>, llmStart: Int): Outcome {
        var llmCalls = llmStart
        var noEffect = 0
        var recoveries = 0
        var empty = 0
        var relaunched = false
        var backedOut = false
        val version = try {
            val pi = ctx.packageManager.getPackageInfo(pkg, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
        } catch (_: Exception) { 0L }
        var lastSnap: ScreenSnapshot? = null
        fun finish(ok: Boolean, msg: String): Outcome {
            memory.record(pkg, version, ok, if (ok) planner.usedSearchLabel else null, msg)
            saveDebug(goal, log, msg, lastSnap ?: an.capture(capPkg))
            return Outcome(ok, msg)
        }
        for (step in 0 until 24) {
            val snap = an.capture(capPkg)
            if (snap == null || snap.elements.size < 2) {
                empty++
                // Açılış ekranı / tam ekran reklam / video oynatıcı: önce bekle, sonra ekrana dokun (kontroller görünsün), sonra geri
                when (empty) {
                    in 1..5 -> { delay(1200); continue }
                    6 -> { log += "ekrana dokun"; val b = android.content.res.Resources.getSystem().displayMetrics; AccessibilityActionEngine.tap(b.widthPixels / 2f, b.heightPixels / 2f); delay(1500); continue }
                    7, 8 -> { log += "geri (boş ekran)"; AccessibilityActionEngine.back(); delay(1800); continue }
                }
                memory.a11yBlocked(pkg, true)
                return finish(false, "$label ekranını okuyamıyorum (ekranda okunabilir düğme yok: reklam, video ya da uygulama erişilebilirlik okumasını kapatmış olabilir). Yaptığım adımlar: ${log.joinToString(", ").ifBlank { "yok" }}. Ayrıntı Ayarlar > Tanılama'da.")
            }
            lastSnap = snap
            empty = 0
            if (snap.pkg == pkg) backedOut = false
            if (snap.pkg != pkg) {
                // Başka uygulamaya/paylaşım ya da izin penceresine düştük: önce geri, olmazsa yeniden aç
                if (!backedOut) { backedOut = true; planner.cancelProbe(); log += "geri (yanlış pencere)"; AccessibilityActionEngine.back(); delay(1200); continue }
                if (!relaunched) {
                    relaunched = true; log += "uygulamaya geri dön"
                    ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ActivityLauncher.launch(ctx, it, label) }
                    foreground(pkg, 5000); continue
                }
                return finish(false, "$label ekranından çıkıldı (${snap.pkg}); işlemi tamamlayamadım. Yaptığım adımlar: ${log.joinToString(", ")}.")
            }
            var action: UiAction? = null
            var byLlm = false
            // Seçim gereken anlarda (hangi sonuç, hangi sezon, hangi bölüm) kararı Gemma verir; kurallar yedektir
            if (gemmaReady() && planner.isChoicePhase() && llmCalls < 14 && !planner.waitingForList()) {
                action = llmNext(goal, label, snap, log, planner, planner.phaseHint()); llmCalls++
                if (action != null) byLlm = true
            }
            if (action == null) action = planner.next(snap)
            if (action == null && llmCalls < 14) { action = llmNext(goal, label, snap, log, planner, planner.phaseHint()); llmCalls++; byLlm = true }
            // Aynı düğmeye üst üste basıp duruyorsak (ör. "Diziler") o öğe işe yaramıyor: bir daha seçme
            if (action is UiAction.Click) {
                val el = snap.elements.firstOrNull { it.id == action.id }
                if (el != null && log.takeLast(3).count { it == "dokun: ${planner.stable(el).take(40)}" } >= 2) {
                    planner.markNoEffect(el); action = null
                    if (llmCalls < 8) { action = llmNext(goal, label, snap, log, planner); llmCalls++; byLlm = true }
                    if (action is UiAction.Click && snap.elements.firstOrNull { it.id == action.id }?.let { planner.isFailed(it) } == true) action = null
                }
            }
            if (action == null) {
                // AppErrorRecoveryEngine: bir geri dön, yeniden dene; olmazsa dürüstçe bırak
                if (recoveries < 2) { recoveries++; log += "geri"; AccessibilityActionEngine.back(); delay(1200); continue }
                val why = if (llmCalls == 0 && c.onDevice.readyModels().none { it.id == "gemma4-e2b" }) " Bu ekranı kurallarla çözemedim; telefondaki yapay zekâ (Gemma) indirilirse daha karmaşık ekranları da deneyebilirim." else ""
                return finish(false, "$label'da \"${goal.query ?: goal.raw}\" için doğru yolu bulamadım.$why Yaptığım adımlar: ${log.joinToString(", ").ifBlank { "yok" }}.")
            }
            if (byLlm) {
                planner.afterLlmAction(action)
                (action as? UiAction.Click)?.let { a -> snap.elements.firstOrNull { it.id == a.id }?.let { planner.afterLlmClick(it) } }
            }
            when (val a: UiAction = action) {
                is UiAction.Done -> {
                    val playing = if (goal.kind == AppGoal.Kind.PLAY) AppStateVerifier.isPlaying(ctx, pkg) ?: planner.looksPlaying(snap) else null
                    val what = listOfNotNull(goal.query, goal.season?.let { "$it. sezon" }, goal.episode?.let { "$it. bölüm" }).joinToString(", ")
                    return when {
                        goal.kind == AppGoal.Kind.PLAY && goal.season == null && goal.episode == null -> {
                            val title = goal.query?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { ch -> ch.uppercase(java.util.Locale("tr")) } } ?: "İçerik"
                            val shown = AppStateVerifier.waitForChange(an, snap.signature, 1500, capPkg) ?: snap
                            if (planner.titleVisible(shown) || planner.titleVisible(snap)) finish(true, "$label'da $title açıldı. Gerisini sen seçebilirsin.")
                            else finish(true, "$label'da $title için sonuca dokundum ama açılan sayfada başlığı göremedim; ekrana bir bakar mısın?")
                        }
                        goal.kind == AppGoal.Kind.PLAY && playing == true -> finish(true, "$label'da ${what.ifBlank { "içerik" }} oynatılıyor.")
                        goal.kind == AppGoal.Kind.PLAY -> finish(true, "$label'da ${what.ifBlank { "içeriği" }} açtım ama oynatıldığını doğrulayamadım; ekrana bir bakar mısın?")
                        goal.kind == AppGoal.Kind.SEARCH -> finish(true, "$label'da \"${goal.query}\" sonuçları açıldı.")
                        else -> finish(true, "$label'da istediğin bölümü açtım.")
                    }
                }
                is UiAction.Fail -> return finish(false, a.reason + if (log.isNotEmpty()) " (Yaptığım adımlar: ${log.joinToString(", ")}.)" else "")
                is UiAction.Wait -> { delay(a.ms); continue }
                is UiAction.Back -> { log += "geri"; AccessibilityActionEngine.back(); delay(1200); continue }
                is UiAction.Scroll -> {
                    log += (if (a.forward) "aşağı kaydır" else "yukarı kaydır") + if (a.region != null) " (liste)" else ""
                    // Önce yavaş, kısa parmak kaydırması; ekran değişmezse erişilebilirlik kaydırması
                    AccessibilityActionEngine.swipe(a.forward, a.region)
                    if (AppStateVerifier.waitForChange(an, snap.signature, 2000, capPkg) == null) {
                        AccessibilityActionEngine.scroll(a.forward)
                        if (AppStateVerifier.waitForChange(an, snap.signature, 2000, capPkg) == null) noEffect++
                    }
                }
                is UiAction.Confirm -> { /* planlayıcı üretmez; tıklama denetiminde oluşur */ }
                is UiAction.Click -> {
                    val el = snap.elements.firstOrNull { it.id == a.id } ?: continue
                    // Hassas işlem: dur ve sor
                    if (RiskPolicy.isRisky(el.label) || (RiskPolicy.isBankingApp(pkg) && !Regex("(ara|geri|kapat|iptal|vazgeç|menü|ana sayfa)").containsMatchIn(el.norm))) {
                        pending = Pending(goal, pkg, label, planner, el.label, log, llmCalls)
                        return Outcome(false, "$label'da \"${el.label}\" düğmesine basmam gerekiyor. Bu hassas bir işlem; basayım mı?", approvalLabel = el.label)
                    }
                    val node = an.nodes[a.id] ?: continue
                    log += "dokun: ${planner.stable(el).take(40)}"
                    AccessibilityActionEngine.click(node)
                    if (AppStateVerifier.waitForChange(an, snap.signature, 3500, capPkg) == null) {
                        // Erişilebilirlik tıklaması etkisizse öğenin ortasına dokun
                        AccessibilityActionEngine.tap(((el.left + el.right) / 2).toFloat(), ((el.top + el.bottom) / 2).toFloat())
                        if (AppStateVerifier.waitForChange(an, snap.signature, 2500, capPkg) == null) { planner.markNoEffect(el); noEffect++ }
                    } else noEffect = 0
                }
                is UiAction.Type -> {
                    val node = an.nodes[a.id] ?: continue
                    log += "yaz: ${a.text}"
                    if (!AccessibilityActionEngine.setText(node, a.text)) {
                        planner.markNoEffect(snap.elements.first { it.id == a.id }); noEffect++
                    }
                    delay(900)
                }
                is UiAction.Submit -> {
                    val node = an.nodes[a.id]
                    log += "ara"
                    val ok = node != null && AccessibilityActionEngine.submit(node)
                    if (!ok) {
                        // Klavyede "ara" yoksa ekrandaki ara düğmesi
                        snap.elements.firstOrNull { it.clickable && !it.editable && Regex("^(ara|search|git|go)$").matches(it.norm) }
                            ?.let { b -> an.nodes[b.id]?.let { AccessibilityActionEngine.click(it) } }
                    }
                    AppStateVerifier.waitForChange(an, snap.signature, 3500, capPkg)
                }
            }
            if (noEffect >= 3) {
                if (recoveries >= 2) return finish(false, "$label'da adımlarım ekranda etki etmedi; uygulama otomasyona izin vermiyor olabilir. Yaptığım adımlar: ${log.joinToString(", ")}.")
                recoveries++; noEffect = 0; log += "geri (kurtarma)"
                AccessibilityActionEngine.back(); delay(1200)
            }
        }
        return finish(false, "$label'da çok fazla adım oldu ve görevi bitiremedim. Yaptığım adımlar: ${log.takeLast(10).joinToString(", ")}.")
    }

    /** Kurallar takıldığında Gemma 4 E2B'ye ekranı ve görevi verip tek bir adım ister; cevap doğrulanır. */
    private fun gemmaReady() = c.onDevice.readyModels().any { it.id == "gemma4-e2b" }

    private suspend fun llmNext(goal: AppGoal, label: String, snap: ScreenSnapshot, log: List<String>, planner: HeuristicPlanner, hint: String = ""): UiAction? {
        if (!gemmaReady()) return null
        val llm = c.onDevice.client("gemma4-e2b") ?: return null
        val target = listOfNotNull(goal.query?.let { "içerik: $it" }, goal.season?.let { "sezon: $it" }, goal.episode?.let { "bölüm: $it" }).joinToString(", ")
        val stepLine = if (hint.isNotBlank()) "ŞU ANKİ ADIM: $hint" else ""
        val sys = """Sen ROZA'nın uygulama kullanma birimisin. Android'de "$label" uygulaması açık. Görev: "${goal.raw}" ($target).
Amaç yalnızca istenen dizinin, filmin ya da kanalın SAYFASINI açmak; sezon/bölüm seçme, oynatma.
Kanal (TRT 1, Show TV gibi) aramada çıkmazsa "TV", "Canlı" ya da "Kanallar" sekmesinde olabilir.
Ekrandaki yazıları kelimesi kelimesine değil ANLAMINA göre yorumla: "1.S" = 1. sezon, "S2 E5" = 2. sezon 5. bölüm, "8.7" puan, "7 sezon" toplam sezon sayısıdır, "00:05 / 38:07" bir oynatıcıdır, "Premium ol" ve "Şimdi al" reklamdır.
$stepLine
Ekrandaki öğeler [numara] tür "etiket" biçiminde verilir. Görevi ilerletecek TEK bir adım seç ve yalnızca JSON yaz:
{"action":"click|type|submit|scroll|back|wait|done|fail","id":numara,"text":"yazılacak metin","reason":"kısa"}
Kurallar: Yalnızca listedeki numaraları kullan. Aynı düğmeye tekrar tekrar basma; son adımlarda denenen şey işe yaramadıysa başka yol seç.
Bir şey aramak için genelde üst çubuktaki yazısız simge (büyüteç) arama düğmesidir. Satın alma, ödeme, gönderme, silme gibi işlemleri seçme. Giriş/şifre ekranındaysan fail yaz.
Görev tamamlandıysa done, yapılamıyorsa fail yaz."""
        val user = "Son adımlar: ${log.takeLast(6).joinToString(" → ").ifBlank { "yok" }}\nEkran (yukarıdan aşağı):\n${snap.describe(80) { planner.isFailed(it) }}"
        val raw = try { withTimeoutOrNull(35_000) { llm.complete(sys, listOf("user" to user)) } } catch (_: Exception) { null } ?: return null
        val js = Regex("\\{[^{}]*\\}").find(raw)?.value ?: return null
        val o = try { JSONObject(js) } catch (_: Exception) { return null }
        val id = o.optInt("id", -1)
        val valid = snap.elements.any { it.id == id && !planner.isFailed(it) }
        return when (o.optString("action")) {
            "click" -> if (valid && snap.elements.first { it.id == id }.let { it.clickable || it.text.isNotBlank() }) UiAction.Click(id, "gemma: ${o.optString("reason")}") else null
            "type" -> if (valid && o.optString("text").isNotBlank()) UiAction.Type(id, o.optString("text")) else null
            "submit" -> if (valid) UiAction.Submit(id) else null
            // Seçim adımlarında kaydırmayı kurallar yapar (açık listeyi mi sayfayı mı, hangi yöne, küçük adımla)
            "scroll" -> if (planner.isChoicePhase()) null else UiAction.Scroll(true)
            "back" -> UiAction.Back
            "wait" -> UiAction.Wait(1500)
            "done" -> UiAction.Done(o.optString("reason"))
            "fail" -> UiAction.Fail("$label'da görevi yapamadım: ${o.optString("reason").ifBlank { "uygun yol bulunamadı" }}.")
            else -> null
        }
    }
}

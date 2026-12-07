package com.rasto.assistant.tools

import com.rasto.assistant.access.SocialReader
import com.rasto.assistant.core.ActivityLauncher
import kotlinx.coroutines.delay

/**
 * Instagram / TikTok istatistikleri: uygulamayı açar, profil sekmesine geçer, ekranda GÖRÜNEN sayıları okur.
 * Yalnızca okur; beğenme, yorum, paylaşım yapmaz. Okuyamadığı sayıyı uydurmaz.
 * Resmi API kullanılmaz (anahtar gerekmez); karşılığında sonuç uygulamanın o anki ekran düzenine bağlıdır.
 */
class SocialStatsTool : Tool() {
    override val name = "social_stats"
    override val description = "Instagram veya TikTok'ta profil sayıları, son gönderinin/videonun durumu ya da son gönderilerin beğeni analizi (ekrandan okur)"
    override val params = listOf(
        Param("app", ParamType.STRING, "uygulama", true, listOf("instagram", "tiktok")),
        Param("what", ParamType.STRING, "ne", false, listOf("profile", "last_post", "likes")),
        Param("count", ParamType.INT, "analiz edilecek gönderi sayısı"),
    )

    private val apps = mapOf(
        "instagram" to ("Instagram" to listOf("com.instagram.android", "com.instagram.lite")),
        "tiktok" to ("TikTok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go")),
    )

    private fun line(c: Map<String, Long>): String {
        val parts = ArrayList<String>()
        c["views"]?.let { parts += "${SocialReader.fmt(it)} görüntülenme" }
        c["likes"]?.let { parts += "${SocialReader.fmt(it)} beğeni" }
        c["comments"]?.let { parts += "${SocialReader.fmt(it)} yorum" }
        c["shares"]?.let { parts += "${SocialReader.fmt(it)} paylaşım" }
        c["saves"]?.let { parts += "${SocialReader.fmt(it)} kaydetme" }
        return parts.joinToString(", ")
    }

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val key = args.str("app") ?: return ToolResult.ask("Instagram mı, TikTok mu?", "app", listOf("instagram", "tiktok"))
        val (label, pkgs) = apps[key] ?: return ToolResult.fail("Şimdilik yalnızca Instagram ve TikTok'u okuyabiliyorum.")
        val what = args.str("what") ?: "profile"
        val pm = ctx.app.packageManager
        val pkg = pkgs.firstOrNull { p -> try { pm.getPackageInfo(p, 0); true } catch (_: Exception) { false } }
            ?: return ToolResult.fail("$label yüklü görünmüyor.")
        if (com.rasto.assistant.access.RastoAccessibilityService.instance == null)
            return ToolResult.fail("$label'daki sayıları ekrandan okuyabilmem için erişilebilirlik izni açık olmalı (Ayarlar > Tanılama).")
        if (ctx.app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true)
            return ToolResult.fail("Ekran kilitliyken $label'ı okuyamam; kilidi açıp tekrar sor.")
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return ToolResult.fail("$label açılamadı.")
        val o = ActivityLauncher.launch(ctx.app, launch, label)
        if (o != ActivityLauncher.Outcome.OPENED) return launchedResult(o, "$label'ı açtım.")
        delay(2500)
        if (!SocialReader.openProfile(pkg)) return ToolResult.fail("$label'da profil sekmesini bulamadım; uygulama ekranı beklediğimden farklı. Ekran görüntüsü atarsan düzeltirim.")
        val profile = SocialReader.extract(SocialReader.screen(pkg))

        when (what) {
            "profile" -> {
                if (profile.isEmpty()) return ToolResult.fail("$label profilini açtım ama sayıları ekrandan okuyamadım.")
                val parts = ArrayList<String>()
                profile["followers"]?.let { parts += "${SocialReader.fmt(it)} takipçi" }
                profile["following"]?.let { parts += "${SocialReader.fmt(it)} takip edilen" }
                profile["posts"]?.let { parts += "${SocialReader.fmt(it)} gönderi" }
                if (key == "tiktok") profile["likes"]?.let { parts += "toplam ${SocialReader.fmt(it)} beğeni" }
                return ToolResult.ok("$label profilinde: ${parts.joinToString(", ")}.", info = true)
            }
            "last_post" -> {
                val (opened, grid) = SocialReader.openLatestPost(pkg, key == "instagram")
                if (!opened) return ToolResult.fail("$label profilinde son gönderiyi bulamadım ya da açamadım.")
                val gridCounts = SocialReader.extract(listOf(grid))
                // Izgaradaki tek sayı TikTok'ta görüntülenmedir
                val gridViews = if (key == "tiktok") gridCounts["views"] ?: SocialReader.parseCount(grid.trim()) else null
                val post = LinkedHashMap(SocialReader.extract(SocialReader.screen(pkg)))
                if (gridViews != null && "views" !in post) post["views"] = gridViews
                if (post.isEmpty()) return ToolResult.fail("Son ${if (key == "tiktok") "videonu" else "gönderini"} açtım ama sayıları ekrandan okuyamadım ($label beğeni sayısını gizliyor olabilir).")
                val noun = if (key == "tiktok") "Son videon" else "Son gönderin"
                val missing = listOf("likes" to "beğeni", "comments" to "yorum").filter { it.first !in post }.map { it.second }
                val note = if (missing.isNotEmpty()) " ${missing.joinToString(" ve ").replaceFirstChar { it.uppercase() }} sayısını ekranda göremedim." else ""
                return ToolResult.ok("$noun: ${line(post)}.$note", info = true)
            }
            else -> { // likes: son N gönderinin beğeni analizi
                val n = (args.int("count") ?: 5).coerceIn(2, 10)
                val (opened, _) = SocialReader.openLatestPost(pkg, key == "instagram")
                if (!opened) return ToolResult.fail("$label profilinde gönderilerini açamadım.")
                val likes = ArrayList<Long>()
                var last: List<String> = emptyList()
                var tries = 0
                while (likes.size < n && tries < n * 2) {
                    tries++
                    val t = SocialReader.screen(pkg)
                    if (t != last) {
                        SocialReader.extract(t)["likes"]?.let { likes += it }
                        last = t
                    }
                    val svcRoot = com.rasto.assistant.access.RastoAccessibilityService.instance?.rootInActiveWindow
                    if (!SocialReader.scrollForward(svcRoot)) break
                    delay(1800)
                }
                if (likes.size < 2) return ToolResult.fail("Gönderilerindeki beğeni sayılarını ekrandan yeterince okuyamadım (okunabilen: ${likes.size}). $label beğeni sayılarını gizliyor olabilir.")
                val avg = likes.average().toLong()
                val newest = likes.first()
                val best = likes.max(); val worst = likes.min()
                val trend = when {
                    newest > avg * 1.2 -> "En yeni gönderin ortalamanın üstünde gidiyor."
                    newest < avg * 0.8 -> "En yeni gönderin ortalamanın altında kalmış."
                    else -> "En yeni gönderin ortalama civarında."
                }
                val list = likes.joinToString(", ") { SocialReader.fmt(it) }
                return ToolResult.ok("Son ${likes.size} gönderinin beğenileri (yeniden eskiye): $list. Ortalama ${SocialReader.fmt(avg)}, en yüksek ${SocialReader.fmt(best)}, en düşük ${SocialReader.fmt(worst)}. $trend Sayılar ekrandan okundu; kaydırma sırasında bir gönderi atlanmış ya da iki kez sayılmış olabilir.", info = true)
            }
        }
    }
}

package com.rasto.assistant.control

import android.content.Context
import com.rasto.assistant.tools.InstalledApps
import org.json.JSONObject

/**
 * "Uygulamalarım": her iş türü için kullanıcının seçtiği uygulama.
 * "Breaking Bad'i aç" → film uygulaması, "Tarkan çal" → müzik uygulaması, "Hakan'a yaz" → mesaj uygulaması…
 * Kullanıcı bir uygulamanın adını söylerse ("Netflix'te …") seçim yok sayılır, söylenen kullanılır.
 */
object MyApps {
    enum class Category(val key: String, val title: String, val hint: String, val known: List<String>) {
        FILM("film", "Film ve dizi", "\"Breaking Bad'i aç\", \"Gibi dizisini aç\"", listOf(
            "com.netflix.mediaclient", "com.blutv.android", "com.dmc.blutv", "com.exxen.android", "com.mubi", "com.disney.disneyplus",
            "com.amazon.avod.thirdpartyclient", "tv.tabii.app", "com.puhutv.android", "com.digiturk.todtv", "com.gain.android", "com.hbo.hbonow")),
        TV("tv", "Canlı TV ve kanallar", "\"TRT 1'i aç\", \"Show TV kanalını aç\"", listOf(
            "tv.trt.tabii", "com.turkcell.tvplus", "com.digiturk.todtv", "com.dsmart.go", "com.vodafone.tvplus", "com.tivibu.go")),
        MUSIC("music", "Müzik", "\"Tarkan çal\", \"bir şarkı aç\"", listOf(
            "com.spotify.music", "com.google.android.apps.youtube.music", "com.turkcell.gncplay", "deezer.android.app", "com.apple.android.music", "com.soundcloud.android")),
        VIDEO("video", "Video", "\"YouTube'da … aç\" dışında video istekleri", listOf("com.google.android.youtube", "com.zhiliaoapp.musically", "com.dailymotion.dailymotion")),
        MESSAGE("message", "Mesajlaşma", "\"Hakan'a merhaba yaz\"", listOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.facebook.orca", "org.thoughtcrime.securesms", "com.viber.voip", "com.google.android.apps.messaging")),
        BROWSER("browser", "Tarayıcı", "\"rastkafiye.com'a gir\"", listOf(
            "com.android.chrome", "com.opera.browser", "org.mozilla.firefox", "com.brave.browser", "com.mi.globalbrowser", "com.yandex.browser", "com.microsoft.emmx")),
        MAPS("maps", "Harita ve yol tarifi", "\"eve yol tarifi\"", listOf(
            "com.google.android.apps.maps", "ru.yandex.yandexnavi", "ru.yandex.yandexmaps", "com.waze", "com.here.app.maps")),
        SHOP("shop", "Alışveriş", "\"alışverişte kulaklık ara\"", listOf(
            "trendyol.com", "com.pozitron.hepsiburada", "com.amazon.mShop.android.shopping", "com.n11.android", "com.einnovation.temu", "com.alibaba.aliexpresshd"));
    }

    /** Özel seçimler (paket değil) */
    const val YOUTUBE_FLOW = "youtube"   // müzik: ROZA'nın mevcut YouTube akışı (arka planda çalma dahil)
    const val SMS = "sms"

    private fun map(json: String) = try { JSONObject(json.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
    fun get(json: String, c: Category): String? = map(json).optString(c.key, "").ifBlank { null }
    fun set(json: String, c: Category, value: String?): String = map(json).apply { if (value == null) remove(c.key) else put(c.key, value) }.toString()

    private fun installed(ctx: Context, pkg: String) = try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    fun label(ctx: Context, value: String): String = when (value) {
        YOUTUBE_FLOW -> "YouTube (ROZA çalar)"
        SMS -> "SMS (Mesajlar)"
        else -> try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(value, 0)).toString() } catch (_: Exception) { value }
    }

    /** Bu tür için telefonda yüklü bilinen uygulamalar (önce), sonra diğer bütün uygulamalar */
    fun candidates(ctx: Context, c: Category): Pair<List<InstalledApps.App>, List<InstalledApps.App>> {
        val all = InstalledApps.list(ctx).filter { it.pkg != ctx.packageName }.sortedBy { it.label.lowercase() }
        val known = c.known.filter { installed(ctx, it) }.mapNotNull { k -> all.firstOrNull { it.pkg == k } }
        // Adı türe uyan ama listede olmayanlar (ör. "inatbox", "REC TV")
        val hint = when (c) {
            Category.FILM, Category.TV -> Regex("(?i)(tv|film|dizi|box|play|stream|izle|cinema|sinema)")
            Category.MUSIC -> Regex("(?i)(music|müzik|muzik|fizy|sound|radio|radyo)")
            Category.BROWSER -> Regex("(?i)(browser|tarayıcı)")
            else -> null
        }
        val extra = if (hint != null) all.filter { a -> hint.containsMatchIn(a.label) && known.none { it.pkg == a.pkg } } else emptyList()
        val top = known + extra
        return top to all.filter { a -> top.none { it.pkg == a.pkg } }
    }

    /**
     * Seçili uygulama; seçilmemişse makul varsayılan (yüklü ilk bilinen uygulama). Müzikte varsayılan ROZA'nın YouTube akışı,
     * mesajda WhatsApp. Kullanıcıya söylemek için ikinci değer: seçim mi varsayılan mı.
     */
    fun resolve(ctx: Context, json: String, c: Category): Pair<String?, Boolean> {
        get(json, c)?.let { v -> if (v == YOUTUBE_FLOW || v == SMS || installed(ctx, v)) return v to true }
        val def = when (c) {
            Category.MUSIC -> YOUTUBE_FLOW
            Category.MESSAGE -> if (installed(ctx, "com.whatsapp")) "com.whatsapp" else SMS
            else -> {
                val (top, _) = candidates(ctx, c)
                // Film/dizi ve kanallarda seçim yoksa REC TV (kullanıcının tercihi), yoksa bulunan ilk uygulama
                (if (c == Category.FILM || c == Category.TV) InstalledApps.list(ctx).firstOrNull { Regex("(?i)^rec ?tv").containsMatchIn(it.label) }?.pkg else null)
                    ?: top.firstOrNull()?.pkg
            }
        }
        return def to false
    }
}

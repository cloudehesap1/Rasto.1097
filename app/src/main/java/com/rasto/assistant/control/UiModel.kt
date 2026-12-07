package com.rasto.assistant.control

import com.rasto.assistant.core.text.TurkishText

/**
 * Uygulamadan bağımsız ekran modeli. Erişilebilirlik ağacından (AppScreenAnalyzer) üretilir;
 * planlayıcı yalnızca bu modelle çalışır (koordinat ya da uygulamaya özel kimlik ezberlemez).
 * Android sınıflarına bağlı değildir → JVM'de test edilebilir.
 */
data class UiElement(
    val id: Int,
    val role: Role,
    val text: String,
    val desc: String,
    val viewId: String,
    val hint: String = "",
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val selected: Boolean = false,
    val password: Boolean = false,
    val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0,
) {
    enum class Role { BUTTON, TEXT, EDIT, IMAGE, LIST, TAB, CHECK, OTHER }
    /** İnsanın göreceği etiket */
    val label: String get() = listOf(text, desc, hint).firstOrNull { it.isNotBlank() } ?: viewId.substringAfterLast('/').replace('_', ' ')
    val norm: String get() = UiText.norm("$text $desc $hint")
    val area: Int get() = maxOf(0, right - left) * maxOf(0, bottom - top)
    val centerY: Int get() = (top + bottom) / 2
}

data class ScreenSnapshot(val pkg: String, val elements: List<UiElement>, val screenHeight: Int = 2400) {
    /** Ekran değişti mi anlamak için kaba imza */
    val signature: String get() = pkg + "|" + elements.filter { it.text.isNotBlank() || it.desc.isNotBlank() }
        .take(40).joinToString("|") { (it.text + it.desc).take(24) }
    fun describe(max: Int = 70, skip: (UiElement) -> Boolean = { false }): String = elements
        .filter { (it.clickable || it.editable || it.scrollable || it.text.isNotBlank()) && !skip(it) }
        .sortedBy { it.top }
        .take(max)
        .joinToString("\n") { e ->
            val kind = when { e.editable -> "yazı-kutusu"; e.scrollable -> "liste"; e.clickable -> "düğme"; else -> "metin" }
            val lbl = e.label.ifBlank {
                val where = if (e.top < screenHeight * 0.16) "üst çubukta" else if (e.top > screenHeight * 0.85) "alt çubukta" else "ortada"
                "yazısız simge, $where, soldan ${e.left}px"
            }
            "[${e.id}] $kind \"${lbl.take(60)}\"" + (if (e.selected) " (seçili)" else "")
        }
}

/** Ekranda yapılabilecek işlemler */
sealed class UiAction {
    data class Click(val id: Int, val why: String = "") : UiAction()
    data class Type(val id: Int, val text: String) : UiAction()
    data class Submit(val id: Int) : UiAction()
    /**
     * Kaydırma: parmakla yapılan küçük bir kaydırma (sayfanın ~1/3'ü).
     * [region] verilirse yalnızca o alan kaydırılır (ör. açılmış sezon listesi): sol, üst, sağ, alt.
     */
    data class Scroll(val forward: Boolean = true, val region: List<Int>? = null) : UiAction()
    data object Back : UiAction()
    data class Wait(val ms: Long = 1200) : UiAction()
    data class Done(val summary: String) : UiAction()
    data class Fail(val reason: String) : UiAction()
    /** Riskli tıklama: kullanıcıdan onay gerekir */
    data class Confirm(val id: Int, val label: String) : UiAction()
}

/** Kullanıcının uygulama içi görevi (doğal dilden çıkarılır) */
data class AppGoal(
    val app: String,
    val kind: Kind,
    val query: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val url: String? = null,
    val raw: String = "",
) {
    enum class Kind { OPEN, PLAY, SEARCH, SHOW, URL, FREE }
}

object UiText {
    fun norm(s: String) = TurkishText.asciiFold(TurkishText.normalize(s.replace('\n', ' '))).replace("'", "").trim()
    private val STOP = setOf("bir", "ve", "ile", "the", "a", "of", "de", "da", "en", "bu", "şu", "su")
    fun tokens(s: String) = norm(s).split(Regex("[^a-z0-9]+")).filter { it.length >= 2 && it !in STOP }
    /** Sorgu ile etiketin benzerliği (0..1): sorgu kelimelerinin kaçı etikette geçiyor */
    fun match(query: String, label: String): Double {
        val q = tokens(query); if (q.isEmpty()) return 0.0
        val l = tokens(label); if (l.isEmpty()) return 0.0
        val hit = q.count { t -> l.any { it == t || (t.length >= 4 && (it.startsWith(t) || t.startsWith(it))) } }
        val base = hit.toDouble() / q.size
        // Etiket çok uzunsa (açıklama paragrafı) biraz düşür
        return if (l.size > q.size * 4) base * 0.8 else base
    }
}

/** Hassas işlemler: bunlara basmadan önce kullanıcıdan onay alınır. */
object RiskPolicy {
    private val WORDS = listOf(
        "satın al", "satin al", "şimdi al", "simdi al", "hemen al", "sepeti onayla", "siparişi onayla", "siparisi onayla", "siparişi tamamla", "siparisi tamamla",
        "öde", "ode", "ödeme yap", "odeme yap", "ödemeyi tamamla", "odemeyi tamamla", "havale", "eft", "para gönder", "para gonder", "transfer et",
        "abone ol", "aboneliği başlat", "aboneligi baslat", "üye ol", "uye ol", "kirala", "hesabı sil", "hesabi sil", "hesabımı sil", "hesabimi sil", "sil",
        "kalıcı olarak sil", "kalici olarak sil", "çıkış yap", "cikis yap", "oturumu kapat", "gönder", "gonder", "paylaş", "paylas", "yayınla", "yayinla",
        "yorum yap", "onayla", "confirm", "buy", "buy now", "purchase", "pay", "subscribe", "delete", "send", "post", "publish", "log out", "logout", "sign out",
    )
    private val RISKY = Regex("(?<![\\p{L}\\d])(" + WORDS.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\d])")
    /** [goalText] kullanıcı bu işlemi açıkça istediyse yine onay sorulur ama metin onu da belirtir */
    fun isRisky(label: String): Boolean = RISKY.containsMatchIn(TurkishText.normalize(label)) || RISKY.containsMatchIn(UiText.norm(label))
    private val BANKING = Regex("(bank|banka|ziraat|garanti|akbank|isbank|yapikredi|enpara|papara|vakif|halkbank|qnb|deniz|teb\\b|ingbank|kuveyt|albaraka|paypal|revolut|wise)")
    fun isBankingApp(pkg: String) = BANKING.containsMatchIn(pkg.lowercase())
}

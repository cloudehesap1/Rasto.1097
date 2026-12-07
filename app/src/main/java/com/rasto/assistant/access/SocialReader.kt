package com.rasto.assistant.access

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * Sosyal medya uygulamalarının (Instagram, TikTok) EKRANDA GÖRÜNEN sayılarını okur.
 * Yalnızca okur ve gezinir (profil sekmesi, ilk gönderi, sonraki gönderi); beğenme, yorum, paylaşım YAPMAZ.
 * Kullanıcı istediğinde, onun gözü önünde çalışır. Uygulamalar ekran düzenini değiştirebilir:
 * okuyamadığı sayıyı uydurmaz, "göremedim" der.
 */
object SocialReader {

    /** Görünen metinler ve içerik açıklamaları (sırayla, tekrarsız). */
    fun texts(root: AccessibilityNodeInfo?): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60 || out.size > 600) return
            if (n.isVisibleToUser) {
                n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 400 }?.let { out.add(it) }
                n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 400 }?.let { out.add(it) }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out.toList()
    }

    private fun subtreeText(n: AccessibilityNodeInfo?): String {
        val sb = StringBuilder()
        fun walk(x: AccessibilityNodeInfo?, d: Int) {
            if (x == null || d > 12) return
            x.text?.let { sb.append(it).append(' ') }; x.contentDescription?.let { sb.append(it).append(' ') }
            for (i in 0 until x.childCount) walk(x.getChild(i), d + 1)
        }
        walk(n, 0)
        return sb.toString()
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var x: AccessibilityNodeInfo? = n
        while (x != null && !x.isClickable) x = x.parent
        return x ?: n
    }

    private fun find(root: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo, String) -> Boolean): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || hit != null || depth > 60) return
            if (n.isVisibleToUser) {
                val t = ((n.contentDescription ?: n.text)?.toString() ?: "").trim()
                if (t.isNotEmpty() && pred(n, t)) { hit = n; return }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return hit
    }

    private suspend fun rootOf(pkg: String, waitMs: Long = 6000): AccessibilityNodeInfo? {
        val svc = RastoAccessibilityService.instance ?: return null
        var waited = 0L
        while (waited < waitMs) {
            val r = svc.rootInActiveWindow
            if (r != null && r.packageName?.toString() == pkg) return r
            delay(250); waited += 250
        }
        return null
    }

    /** Alt menüdeki profil sekmesine dokunur. */
    suspend fun openProfile(pkg: String): Boolean {
        val labels = setOf("profil", "profile", "ben", "me", "profilim", "your profile", "profilin")
        repeat(16) {
            val root = rootOf(pkg, 1500) ?: return@repeat
            val n = find(root) { _, t -> t.lowercase() in labels }
            if (n != null && clickable(n).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { delay(1800); return true }
            delay(400)
        }
        return false
    }

    /** Profildeki en yeni (sabitlenmemiş) gönderiyi/videoyu açar; açmadan önce ızgaradaki metnini de döner. */
    suspend fun openLatestPost(pkg: String, instagram: Boolean): Pair<Boolean, String> {
        repeat(10) {
            val root = rootOf(pkg, 1500) ?: return@repeat
            val candidates = ArrayList<AccessibilityNodeInfo>()
            fun walk(n: AccessibilityNodeInfo?, depth: Int) {
                if (n == null || depth > 60) return
                if (n.isVisibleToUser) {
                    val t = ((n.contentDescription ?: n.text)?.toString() ?: "").lowercase()
                    val match = if (instagram) Regex("(satır 1, sütun \\d|row 1, column \\d)").containsMatchIn(t)
                    else Regex("^\\d[\\d.,]*\\s*(b|bn|k|m|mn)?$").matches(t.trim()) || Regex("(görüntüleme|izlenme|views|oynatma)").containsMatchIn(t)
                    if (match) candidates.add(n)
                }
                for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
            }
            walk(root, 0)
            // Sabitlenmiş gönderiler atlanır
            val target = candidates.map { clickable(it) }.distinct().firstOrNull { c ->
                !Regex("(sabitlen|pinned)", RegexOption.IGNORE_CASE).containsMatchIn(subtreeText(c))
            }
            if (target != null) {
                val gridText = subtreeText(target)
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { delay(2200); return true to gridText }
            }
            // Izgara aşağıdaysa biraz kaydır
            scrollForward(root)
            delay(700)
        }
        return false to ""
    }

    fun scrollForward(root: AccessibilityNodeInfo?): Boolean {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            if (n.isScrollable && n.isVisibleToUser) {
                val r = android.graphics.Rect(); n.getBoundsInScreen(r)
                val a = r.width() * r.height()
                if (a > bestArea) { bestArea = a; best = n }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return best?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
    }

    suspend fun screen(pkg: String): List<String> = texts(rootOf(pkg, 3000))

    /** Ekranda verilen etiketlerden birine (sekme, düğme) dokunur. */
    suspend fun clickLabel(pkg: String, labels: Collection<String>, tries: Int = 10): Boolean {
        val want = labels.map { it.lowercase() }.toSet()
        repeat(tries) {
            val root = rootOf(pkg, 1500)
            val n = find(root) { _, t -> t.lowercase() in want }
            if (n != null && clickable(n).performAction(AccessibilityNodeInfo.ACTION_CLICK)) { delay(2000); return true }
            delay(400)
        }
        return false
    }

    /** Ekranı birkaç kez aşağı kaydırarak görünen bütün metinleri toplar (sıra korunur). */
    suspend fun collect(pkg: String, scrolls: Int): List<String> {
        val out = LinkedHashSet<String>()
        out.addAll(screen(pkg))
        repeat(scrolls) {
            val root = rootOf(pkg, 1500) ?: return out.toList()
            if (!scrollForward(root)) return out.toList()
            delay(1200)
            out.addAll(screen(pkg))
        }
        return out.toList()
    }

    fun back() { RastoAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }

    // ---------- Sayı çıkarma (saf, test edilebilir) ----------

    /** "1.234" → 1234, "12,5 B" → 12500, "1,2 Mn" → 1200000, "3.4K" → 3400, "2M" → 2000000 */
    fun parseCount(raw: String): Long? {
        val m = Regex("(\\d[\\d.,]*)\\s*(bin|b|bn|k|mn|m|milyon)?\\b", RegexOption.IGNORE_CASE).find(raw.trim()) ?: return null
        var num = m.groupValues[1]
        val unit = m.groupValues[2].lowercase()
        val mult = when (unit) { "b", "bin", "k" -> 1_000L; "bn" -> 1_000L; "m", "mn", "milyon" -> 1_000_000L; else -> 1L }
        return if (mult == 1L) {
            num.replace(".", "").replace(",", "").toLongOrNull()
        } else {
            num = num.replace(',', '.')
            if (num.count { it == '.' } > 1) num = num.replace(".", "")
            num.toDoubleOrNull()?.let { (it * mult).toLong() }
        }
    }

    private val NUM = "(\\d[\\d.,]*\\s*(?:bin|bn|b|k|mn|m|milyon)?)"
    private val KEYS = mapOf(
        "likes" to "(beğenme|beğeni|beğen|likes?|beğenen)",
        "comments" to "(yorum|comments?)",
        "views" to "(görüntüleme|izlenme|oynatma|views|plays)",
        "shares" to "(paylaşım|paylaşma|paylaş|shares?)",
        "saves" to "(kaydetme|kaydedilme|kaydedil|favori|saves?|favorites?)",
        "followers" to "(takipçi|followers?)",
        "following" to "(takip edilen|takip ediliyor|following|takip(?!çi))",
        "posts" to "(gönderi|posts?)",
    )

    /** Ekran metinlerinden etiketli sayıları çıkarır: "1.234 beğenme", "Beğen: 56", "and 12 others" … */
    fun extract(texts: List<String>): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (t in texts) {
            val s = t.lowercase()
            // "X ve diğer 123 kişi beğendi" / "Liked by X and 123 others"
            Regex("(?:diğer|and)\\s+$NUM\\s+(?:kişi|others)").find(s)?.let { m ->
                parseCount(m.groupValues[1])?.let { if ("likes" !in out) out["likes"] = it + 1 }
            }
            for ((k, kw) in KEYS) {
                if (k in out) continue
                val v = Regex("$NUM\\s*$kw").find(s)?.groupValues?.get(1)
                    ?: Regex("$kw(?:\\s+\\p{L}+)?\\s*[:,]?\\s*$NUM").find(s)?.groupValues?.getOrNull(2)
                v?.let { parseCount(it) }?.let { out[k] = it }
            }
        }
        // Sayı ile etiketi ayrı satırda olan ekranlar ("456" + "Takipçi"): yalnızca sayı-önce eşleşmesi
        for ((a, b) in texts.zipWithNext()) {
            if (!Regex("^$NUM$", RegexOption.IGNORE_CASE).matches(a.trim().lowercase())) continue
            val s = "${a.trim().lowercase()} ${b.trim().lowercase()}"
            for ((k, kw) in KEYS) {
                if (k in out) continue
                Regex("^$NUM\\s*$kw").find(s)?.groupValues?.get(1)?.let { parseCount(it) }?.let { out[k] = it }
            }
        }
        // "takip" kelimesi "takipçi"yi de içerdiği için takip edilen ile takipçi karışmasın
        if (out["following"] != null && out["following"] == out["followers"]) out.remove("following")
        return out
    }

    fun fmt(n: Long): String = when {
        n >= 1_000_000 -> String.format(java.util.Locale("tr"), "%.1f milyon", n / 1_000_000.0)
        n >= 10_000 -> String.format(java.util.Locale("tr"), "%.1f bin", n / 1_000.0)
        else -> String.format(java.util.Locale("tr"), "%,d", n)
    }
}

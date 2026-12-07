package com.rasto.assistant.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.rasto.assistant.control.ScreenSnapshot
import com.rasto.assistant.control.UiElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * AppScreenAnalyzer: o an ekrandaki uygulamanın erişilebilirlik ağacını uygulamadan bağımsız [ScreenSnapshot]'a çevirir.
 * Tıklanabilir bir kapsayıcının kendi yazısı yoksa içindeki yazılar etiket olarak kullanılır.
 */
class AppScreenAnalyzer {
    /** Son yakalamadaki öğe kimliği → gerçek düğüm */
    val nodes = HashMap<Int, AccessibilityNodeInfo>()

    private fun childText(n: AccessibilityNodeInfo, max: Int = 3): String {
        val parts = ArrayList<String>()
        fun walk(x: AccessibilityNodeInfo?, d: Int) {
            if (x == null || d > 6 || parts.size >= max) return
            (x.text ?: x.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 120 }?.let { parts += it }
            for (i in 0 until x.childCount) walk(x.getChild(i), d + 1)
        }
        for (i in 0 until n.childCount) walk(n.getChild(i), 1)
        return parts.joinToString(" · ")
    }

    private fun role(n: AccessibilityNodeInfo): UiElement.Role {
        val c = n.className?.toString() ?: ""
        return when {
            n.isEditable || c.contains("EditText") -> UiElement.Role.EDIT
            c.contains("CheckBox") || c.contains("Switch") || c.contains("ToggleButton") -> UiElement.Role.CHECK
            c.contains("Tab") -> UiElement.Role.TAB
            c.contains("RecyclerView") || c.contains("ListView") || c.contains("GridView") || c.contains("ScrollView") || c.contains("ViewPager") -> UiElement.Role.LIST
            c.contains("Button") -> UiElement.Role.BUTTON
            c.contains("Image") -> UiElement.Role.IMAGE
            c.contains("TextView") -> UiElement.Role.TEXT
            else -> UiElement.Role.OTHER
        }
    }

    /** Son yakalamada görülen pencereler (tanılama için) */
    var lastWindows: String = ""
        private set

    /**
     * @param pkg hedef uygulama: verilirse etkin pencere yerine o uygulamanın penceresi okunur
     * (ROZA'nın kendi baloncuğu ya da bir sistem penceresi öndeyse bile).
     */
    fun capture(pkg: String? = null): ScreenSnapshot? {
        val svc = RastoAccessibilityService.instance ?: return null
        val active = svc.rootInActiveWindow
        val wins = try { svc.windows } catch (_: Exception) { emptyList() }
        lastWindows = wins.joinToString(", ") { w -> "${w.root?.packageName ?: "?"}(t${w.type}${if (w.isActive) ",etkin" else ""})" }
        val activePkg = active?.packageName?.toString()
        // Öndeki pencere başka bir uygulamaysa (paylaşım ekranı, izin penceresi) onu oku ki yürütücü fark etsin;
        // yalnızca ROZA'nın kendi baloncuğu / sistem çubuğu öndeyse ya da etkin pencere boşsa hedef uygulamanın penceresine bak
        val useTarget = pkg != null && activePkg != pkg &&
            (active == null || active.childCount == 0 || activePkg == "com.rasto.assistant" || activePkg == "com.android.systemui")
        val root = (if (useTarget) wins.mapNotNull { it.root }.filter { it.packageName?.toString() == pkg }
            .maxByOrNull { r -> val b = Rect(); r.getBoundsInScreen(b); b.width() * b.height() } else null) ?: active ?: return null
        nodes.clear()
        val out = ArrayList<UiElement>()
        val screen = Rect(); root.getBoundsInScreen(screen)
        var id = 1
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 70 || out.size >= 220) return
            if (n.isVisibleToUser) {
                val own = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.trim().orEmpty() else ""
                val interactive = n.isClickable || n.isEditable || n.isScrollable || n.isCheckable
                if (interactive || own.isNotEmpty() || desc.isNotEmpty()) {
                    val r = Rect(); n.getBoundsInScreen(r)
                    if (r.width() > 2 && r.height() > 2) {
                        val label = if (n.isClickable && own.isEmpty() && desc.isEmpty()) childText(n) else own
                        val e = UiElement(
                            id = id, role = role(n), text = label.take(200), desc = desc.take(200), viewId = n.viewIdResourceName ?: "",
                            hint = hint, clickable = n.isClickable || n.isCheckable, editable = n.isEditable, scrollable = n.isScrollable,
                            selected = n.isSelected || n.isChecked, password = n.isPassword,
                            left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                        )
                        nodes[id] = n; out += e; id++
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return ScreenSnapshot(root.packageName?.toString() ?: "", out, if (screen.height() > 0) screen.height() else 2400)
    }
}

/**
 * AccessibilityActionEngine / UniversalInteractionEngine: tıklama, yazma, arama gönderme, kaydırma, geri.
 * Önce erişilebilirlik eylemi denenir; olmazsa öğenin ortasına dokunma hareketi (gesture) yapılır.
 */
object AccessibilityActionEngine {
    private fun svc() = RastoAccessibilityService.instance

    private fun clickableOf(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        var d = 0
        while (x != null && !x.isClickable && d < 8) { x = x.parent; d++ }
        return x?.takeIf { it.isClickable }
    }

    suspend fun click(n: AccessibilityNodeInfo): Boolean {
        val target = clickableOf(n)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect(); n.getBoundsInScreen(r)
        return tap(r.exactCenterX(), r.exactCenterY())
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        val s = svc() ?: return false
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return gesture(s, g)
    }

    private suspend fun gesture(s: AccessibilityService, g: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val ok = try {
            s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
        } catch (_: Exception) { false }
        if (!ok && cont.isActive) cont.resume(false)
    }

    suspend fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!n.isFocused) click(n)
        delay(250)
        val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
    }

    /** Klavyedeki "ara / git / enter" */
    fun submit(n: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            if (n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        }
        return false
    }

    suspend fun scroll(forward: Boolean): Boolean {
        val s = svc() ?: return false
        val root = s.rootInActiveWindow ?: return false
        var best: AccessibilityNodeInfo? = null; var area = 0
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 70) return
            if (n.isScrollable && n.isVisibleToUser) { val r = Rect(); n.getBoundsInScreen(r); val a = r.width() * r.height(); if (a > area) { area = a; best = n } }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0)
        val act = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (best?.performAction(act) == true) return true
        // Kaydırılabilir öğe bildirmeyen ekranlar için parmakla kaydırma
        val r = Rect(); root.getBoundsInScreen(r)
        val x = r.exactCenterX(); val y1 = r.top + r.height() * (if (forward) 0.75f else 0.3f); val y2 = r.top + r.height() * (if (forward) 0.3f else 0.75f)
        val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
        return gesture(s, GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build())
    }

    /**
     * Parmakla yavaş, kısa kaydırma: alanın yüksekliğinin ~[fraction] kadarı. Sayfa sayfa atlamaz, böylece arada kalan
     * satırlar (sezon, bölüm) gözden kaçmaz. [region] yoksa ekranın ortası kullanılır.
     */
    suspend fun swipe(forward: Boolean, region: List<Int>? = null, fraction: Float = 0.33f, durationMs: Long = 650): Boolean {
        val s = svc() ?: return false
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val l = region?.get(0) ?: 0; val t = region?.get(1) ?: (dm.heightPixels * 0.2f).toInt()
        val r = region?.get(2) ?: dm.widthPixels; val b = region?.get(3) ?: (dm.heightPixels * 0.8f).toInt()
        val x = (l + r) / 2f
        val h = (b - t).coerceAtLeast(120)
        val mid = (t + b) / 2f
        val half = h * fraction / 2f
        val (y1, y2) = if (forward) (mid + half) to (mid - half) else (mid - half) to (mid + half)
        val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
        return gesture(s, GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build())
    }

    fun back(): Boolean = svc()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) == true
}

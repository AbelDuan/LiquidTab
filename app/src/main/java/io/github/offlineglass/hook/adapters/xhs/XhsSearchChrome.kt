package io.github.offlineglass.hook.adapters.xhs

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import kotlin.math.abs

/**
 * Native search entry chrome that survives hiding the magnifier alone.
 *
 * 小红书 keeps the search hint pill next to the header's search key. In 9.50 it
 * was a `TextView` ("搜索笔记，用户和商品") sharing a thin layer with the icon; in
 * 9.55 the pill is a separate right-side capsule whose magnifier is a compound
 * drawable, so hiding the icon view never removes it. The glass top bar then has
 * two search entries: our key and the native pill.
 *
 * Binding is structural, never version based:
 * - preferred: the icon's parent is a shallow layer without tabs/menu/pager;
 *   hide that layer;
 * - fallback: scan the decor tree for live right-side text capsules in the tab
 *   band (background on the text or its immediate wrapper) and hide them.
 *
 * Only alpha is touched, so the native click target stays attached and enabled
 * for the glass key. Ambiguous layouts keep the native chrome and log once.
 */
internal class XhsSearchChrome(
    private val root: View,
    private val tabs: ViewGroup,
    private val menu: View?,
    private val icon: View,
) {
    private var reported = false
    private val location = IntArray(2)
    private val iconRect = Rect()
    private val bounds = Rect()
    private val hints = ArrayList<TextView>(2)
    private data class Band(val top: Int, val right: Int, val bottom: Int, val extent: Int, val density: Float)

    fun suppress(hide: (View, Boolean) -> Unit) {
        // 9.59 首页会把旧搜索图标层折叠成 0×0，但页内热词胶囊仍然显示。
        // 层隐藏只在图标有尺寸时做，胶囊扫描不能跟着图标一起停掉。
        if (icon.isAttachedToWindow && icon.width > 0 && icon.height > 0) {
            reportPathOnce()
            var layer = icon.parent as? ViewGroup
            var depth = 0
            while (layer != null && layer !== root && depth < 3) {
                if (isDedicatedLayer(layer)) {
                    hide(layer, false)
                    report("layer", layer)
                    break
                }
                layer = layer.parent as? ViewGroup
                depth++
            }
        }

        if (hints.any { !it.isAttachedToWindow } || hints.isEmpty()) {
            hints.clear()
            discoverHints(hints)
        }
        val searchBand = currentBand() ?: return
        var hidden = 0
        for (text in hints) {
            if (!text.isAttachedToWindow) continue
            // 小红书会复用这些 TextView：一屏滚动后，之前记下的搜索胶囊可能已经
            // 被贴上了笔记标题。落笔前按当前结构/文案复核一次，否则会淡掉一条卡片标题。
            if (!isSearchHint(text, searchBand)) continue
            if (text.alpha == 0f) continue
            hide(text, false)
            hideCaptionCapsule(text, hide)
            val box = (text.parent as? ViewGroup)?.takeIf { parent ->
                parent !== root && !parent.isClickable && parent.width <= root.width * .8f &&
                    parent.height <= text.height * 2 &&
                    (parent.background != null || text.background == null)
            }
            if (box != null) hide(box, false)
            hidden++
        }
        if (hidden > 0) report("hint", hints.firstOrNull())
    }

    /**
     * A live right-side capsule inside the tab band. Feed cards are below the
     * band and the recycler subtree is skipped, so ordinary note text never
     * qualifies. Our own glass hosts are AdapterOwnedOverlay and are skipped.
     */
    private fun discoverHints(out: MutableList<TextView>) {
        val band = currentBand() ?: return
        val pending = ArrayDeque<View>()
        pending.add(root)
        var budget = 600
        while (pending.isNotEmpty() && budget-- > 0) {
            val view = pending.removeFirst()
            if (view === tabs || view === menu || view === icon) continue
            if (view is AdapterOwnedOverlay || view is GlassHostLayout) continue
            if (view is TextView) {
                if (!isSearchHint(view, band)) continue
                out.add(view)
                continue
            }
            if (view is ViewGroup) {
                if (isRecycler(view)) continue
                for (i in 0 until view.childCount) pending.add(view.getChildAt(i))
            }
        }
    }

    private fun currentBand(): Band? {
        if (tabs.width <= 0) return null
        tabs.getLocationInWindow(location)
        val d = icon.resources.displayMetrics.density
        val top = location[1]
        return Band(
            top = top,
            right = location[0] + tabs.width,
            bottom = top + tabs.height,
            extent = maxOf(tabs.height * 2, (40f * d).toInt()),
            density = d,
        )
    }

    /**
     * 9.59 moved the native search pill out of the icon's header layer and
     * changed its text from "搜索…" to a clickable hot topic. Keep the old
     * text match, but also recognize the pill structurally by the same
     * top-band/right-of-tabs band that previously bounded hints.
     */
    private fun isSearchHint(view: View, band: Band): Boolean {
        if (view !is TextView || !view.isShown || !view.isEnabled || view.width <= 0 || view.height <= 0) return false
        if (view.width > root.width * .75f || contains(view, tabs)) return false
        view.getLocationInWindow(location)
        val left = location[0]
        val top = location[1]
        val bottom = top + view.height
        if (left < band.right - (8f * band.density).toInt()) return false
        if (bottom < band.top - band.extent || top > band.bottom + band.extent) return false
        val label = view.text?.toString()?.trim().orEmpty()
        if (label.startsWith("搜索")) return true
        // The new pill is a clickable TextTokenCustomView showing a hot term;
        // ordinary feed card titles live in recyclers and never reach here.
        return view.isClickable && view.javaClass.name.endsWith(".TextTokenCustomView")
    }

    /** 把文案所在的胶囊一起淡出：沿父链走到「不再像胶囊」的那一层为止。 */
    private fun hideCaptionCapsule(text: TextView, hide: (View, Boolean) -> Unit) {
        var capsule: View = text
        var parent = text.parent as? ViewGroup
        while (parent != null && parent !== root) {
            if (parent.width > root.width * .8f) break
            if (parent.height > text.height * 3) break
            if (contains(parent, tabs)) break
            capsule = parent
            parent = parent.parent as? ViewGroup
        }
        hide(capsule, false)
        android.util.Log.i("LiquidTabXhsTop",
            "hid search capsule=" + capsule.javaClass.simpleName + " text=" + text.text)
    }

    private fun isDedicatedLayer(layer: ViewGroup): Boolean {
        if (layer === root || contains(layer, tabs)) return false
        if (menu != null && contains(layer, menu)) return false
        if (containsPager(layer)) return false
        if (containsOwned(layer)) return false
        if (layer.width < icon.width * 2) return false
        if (layer.height !in 1..(icon.height * 2.6f).toInt()) return false
        layer.getLocationInWindow(location)
        bounds.set(location[0], location[1], location[0] + layer.width, location[1] + layer.height)
        icon.getLocationInWindow(location)
        iconRect.set(location[0], location[1], location[0] + icon.width, location[1] + icon.height)
        if (!Rect.intersects(bounds, iconRect)) return false
        // A row-wide layer that also covers the pager is the page, not search.
        if (bounds.height() > icon.height * 2 && bounds.height() > root.height / 4) return false
        return layer.anyText()
    }

    private fun ViewGroup.anyText(): Boolean {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is TextView && !child.text.isNullOrBlank() && child.isShown) return true
            if (child is ViewGroup && child !== this && child.anyText()) return true
        }
        return false
    }

    private fun contains(ancestor: View, target: View): Boolean {
        var view: View? = target
        while (view != null) {
            if (view === ancestor) return true
            view = view.parent as? View
        }
        return false
    }

    private fun containsOwned(scope: View): Boolean {
        if (scope is AdapterOwnedOverlay || scope is GlassHostLayout) return true
        if (scope is ViewGroup) for (i in 0 until scope.childCount) {
            if (containsOwned(scope.getChildAt(i))) return true
        }
        return false
    }

    private fun containsPager(scope: View): Boolean {
        if (scope.javaClass.name.contains("ViewPager")) return true
        if (scope is ViewGroup) for (i in 0 until scope.childCount) {
            if (containsPager(scope.getChildAt(i))) return true
        }
        return false
    }

    private fun isRecycler(view: View): Boolean =
        generateSequence(view.javaClass as Class<*>?) { it.superclass }.any {
            it.name == "androidx.recyclerview.widget.RecyclerView" ||
                it.name == "android.support.v7.widget.RecyclerView"
        }

    private var pathReported = false
    private fun reportPathOnce() {
        if (pathReported) return
        pathReported = true
        val chain = ArrayList<String>(6)
        var view: View? = icon
        var depth = 0
        while (view != null && view !== root && depth < 6) {
            chain.add("${view.javaClass.simpleName}[${view.width}x${view.height}]" +
                if (view.background != null) "*" else "")
            view = view.parent as? View
            depth++
        }
        val siblings = (icon.parent as? ViewGroup)?.let { parent ->
            (0 until parent.childCount).joinToString(",") { index ->
                val child = parent.getChildAt(index)
                child.javaClass.simpleName + if (child is TextView) ":" + child.text else ""
            }
        }
        android.util.Log.i("LiquidTabXhsTop",
            "search icon path=${chain.joinToString(">")} siblings=[$siblings]")
    }

    private fun report(kind: String, hidden: View?) {
        if (reported) return
        reported = true
        val text = hidden as? TextView
        android.util.Log.i("LiquidTabXhsTop",
            "search chrome hidden by $kind class=${hidden?.javaClass?.name} " +
                "text=${text?.text?.take(20)} w=${hidden?.width} h=${hidden?.height}")
    }
}

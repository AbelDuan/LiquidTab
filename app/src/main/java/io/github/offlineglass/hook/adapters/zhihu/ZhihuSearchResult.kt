package io.github.offlineglass.hook.adapters.zhihu

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import kotlin.math.abs
import kotlin.math.min

/** React owns layout, scroll range and every responder. The full-width blank
 * sibling behind the search actions and the category rail own the two plates.
 * Only the scroll body's display list is projected into the reserved rows. */
internal class SearchResult private constructor(
    private val stage: ViewGroup,
    header: ViewGroup,
    private val back: ViewGroup,
    private val query: ViewGroup,
    label: TextView,
    private val band: ViewGroup,
    private val strip: ViewGroup,
    private val tabs: HorizontalScrollView,
    private val filter: ViewGroup?,
    private val feed: ViewGroup,
    config: GlassConfig,
) : SearchBinding(header, label, config, true) {
    private val categories = ZhihuSearchGlass(band, style, project = true)
    private val rail = RectF()
    private val end = RectF()
    private val nativeClip = tabs.clipBounds
    private val clip = Rect()
    private val backX = back.translationX
    private val queryX = query.translationX
    private val queryY = query.translationY
    private val originalQueryClip = query.clipBounds
    private val queryClip = Rect()
    private val actualClip = Rect()
    private val lens = RectF()
    private val cap = FloatArray(2)
    private val center = FloatArray(2)
    private var anchor: View? = null
    private var queryChildren = -1
    val filters = ZhihuSearchFilters(tabs, feed)
    private val viewport = SearchViewport()
    private val filterTitle = filter?.label()
    private val titleX = filterTitle?.translationX ?: 0f
    private val ornaments = LinkedHashMap<View, Float>()
    private var scroll: ScrollView? = null
    private var retry = 0L
    private var probes = 0

    override fun valid() = header.isAttachedToWindow && header.parent === stage &&
        back.parent === stage && query.parent === stage && label.parent === query &&
        band.parent === stage && tabs.parent === strip && (strip === band || strip.parent === band) &&
        (filter == null || filter.parent === strip) && feed.parent === stage

    override fun layout() {
        if (!header.isShown || header.height <= 0 || band.height <= 0 || tabs.width <= 0) return
        val side = dp(9)
        val radius = min(dp(22), header.height / 2 - dp(1))
        if (radius <= 0 || header.width < 6 * radius) return
        val cy = header.height * .5f
        first.set(side.toFloat(), cy - radius, (side + 2 * radius).toFloat(), cy + radius)
        val left = first.right + dp(9)
        second.set(left, first.top, (header.width - dp(13)).toFloat(), first.bottom)
        main.update(first, second)
        back.translationX = backX + first.centerX() - (back.left + back.right) * .5f
        resolveAnchor()
        alignQuery()
        transparent(query)
        if (strip !== band) transparent(strip)
        transparent(tabs)
        val separate = filter != null && filter.isShown && filter.width > 0
        val h = min(band.height - dp(2), dp(38))
        val top = (band.height - h) * .5f
        val right = if (separate) filter.left - dp(4) else band.width - dp(10)
        rail.set(dp(10).toFloat(), top, right.toFloat(), top + h)
        if (separate) {
            transparent(filter)
            end.set((filter.left + dp(4)).toFloat(), top, (band.width - dp(10)).toFloat(), top + h)
            filterTitle?.let {
                if (filter.childCount == 1)
                    it.translationX = titleX + end.centerX() - filter.left - (it.left + it.right) * .5f
            }
        } else end.setEmpty()
        categories.update(rail, end.takeUnless { it.isEmpty })
        clip.set((rail.left - tabs.left).toInt().coerceAtLeast(0), 0,
            (rail.right - tabs.left).toInt().coerceAtMost(tabs.width), tabs.height)
        if (!clip.isEmpty && tabs.clipBounds != clip) tabs.clipBounds = clip
        for (i in 0 until strip.childCount) {
            val child = strip.getChildAt(i)
            if (child === tabs || child === filter || child.isClickable || child !is ViewGroup) continue
            // Only the old opaque filter backing and its edge gradient.
            if (filter != null && child.childCount == 0 && child.left == filter.left && child.right == filter.right)
                transparent(child)
            if (child.childCount == 1 && child.right == tabs.right &&
                child.getChildAt(0).javaClass.name.startsWith("com.rnlineargradient.")) {
                ornaments.putIfAbsent(child, child.alpha)
                if (child.alpha != 0f) child.alpha = 0f
            }
        }
        probes = 0
        bindBody()
    }

    private fun resolveAnchor() {
        queryChildren = query.childCount
        anchor = null
        if (queryChildren !in 1..8) return
        var icon: View? = null
        for (i in 0 until queryChildren) {
            val child = query.getChildAt(i)
            if (child === label ||
                (child !is android.widget.ImageView && child.javaClass.name != "com.horcrux.svg.SvgView")) continue
            if (child.left >= label.right && label.width > 0) continue
            if (icon != null) {
                if (child.visibility != View.VISIBLE) continue
                if (icon.visibility == View.VISIBLE) return
            }
            icon = child
        }
        anchor = icon ?: label
    }

    private fun alignQuery() {
        val child = anchor?.takeIf { it.visibility == View.VISIBLE } ?: label
        if (anchor == null || child.visibility != View.VISIBLE) return
        if (child.width <= 0 || child.height <= 0 || query.width <= 0 || second.isEmpty) return
        main.currentBounds(1, lens)
        cap[0] = lens.left + lens.height() * .5f
        cap[1] = lens.centerY()
        header.matrix.mapPoints(cap)
        center[0] = if (child === label) label.compoundPaddingLeft + label.textSize * .5f else child.width * .5f
        center[1] = child.height * .5f
        child.matrix.mapPoints(center)
        center[0] += (child.left - query.scrollX).toFloat()
        center[1] += (child.top - query.scrollY).toFloat()
        query.matrix.mapPoints(center)
        // Both points are now in stage coordinates after adding their layout
        // origins. A repeated pass at the correct position performs no writes.
        val dx = header.left + cap[0] - query.left - center[0]
        val dy = header.top + cap[1] - query.top - center[1]
        if (abs(dx) > .01f) query.translationX += dx
        if (abs(dy) > .01f) query.translationY += dy
        val limit = (header.x + lens.right - dp(12) - query.x).toInt()
        queryClip.set(0, 0, limit.coerceIn(0, query.width), query.height)
        originalQueryClip?.let { queryClip.intersect(it) }
        if (!queryClip.isEmpty && (!query.getClipBounds(actualClip) || actualClip != queryClip))
            query.clipBounds = queryClip
    }

    fun openMenu(event: MotionEvent) = filters.open(event, scroll, style.dark)

    private fun bindBody() {
        val list = findScroll(feed)
        val body = list?.getChildAt(0) as? ViewGroup
        scroll = list
        viewport.bind(list, body)
        source(body, list)
        retry = android.os.SystemClock.uptimeMillis() + 200
        if (body == null && ++probes <= 6) header.postInvalidateDelayed(210)
    }

    override fun prepare() {
        // React can reset translations or replace the SVG without a layout.
        if (query.childCount != queryChildren || anchor?.let { it.parent !== query } == true)
            resolveAnchor()
        alignQuery()
        // React replaces rows without necessarily scheduling a window layout.
        if (scroll?.getChildAt(0) !== style.scene?.content || scroll?.isShown == false ||
            (style.scene == null && probes <= 6 && android.os.SystemClock.uptimeMillis() >= retry)) {
            bindBody()
        }
        super.prepare()
    }

    override fun bandBottom(): Int {
        band.getLocationInWindow(pos)
        return pos[1] + band.height
    }

    override fun press(x: Float, y: Float): ZhihuSearchGlass? {
        if (main.down(x, y) { if (it == 0) listOf(back) else listOf(query) }) return main
        return categories.takeIf {
            it.down(x, y) { i -> if (i == 0) listOf(tabs) else listOfNotNull(filter) }
        }
    }

    override fun invalidate() { super.invalidate(); band.invalidate() }

    override fun pause() {
        filters.close()
        viewport.bind(null, null)
        scroll = null
        super.pause()
    }

    override fun release() {
        categories.release()
        super.release()
        back.translationX = backX
        query.translationX = queryX
        query.translationY = queryY
        if (query.clipBounds == queryClip) query.clipBounds = originalQueryClip
        filterTitle?.translationX = titleX
        if (tabs.clipBounds == clip) tabs.clipBounds = nativeClip
        ornaments.forEach { (v, alpha) -> if (v.alpha == 0f) v.alpha = alpha }
        ornaments.clear()
    }

    companion object {
        private fun ViewGroup.groups(): List<ViewGroup> {
            if (childCount > 32) return emptyList()
            return (0 until childCount).mapNotNull { getChildAt(it) as? ViewGroup }.filter { it.visibility == View.VISIBLE }
        }

        private fun ViewGroup.label(): TextView? {
            if (childCount > 8) return null
            return (0 until childCount).mapNotNull { getChildAt(it) as? TextView }.singleOrNull()
        }

        private fun findScroll(feed: ViewGroup): ScrollView? {
            var budget = 64
            var found: ScrollView? = null
            var ambiguous = false
            fun visit(node: ViewGroup, depth: Int) {
                if (--budget < 0 || depth > 12 || ambiguous || !node.isShown ||
                    node.width < feed.width / 2 || node.height < feed.height / 2) return
                if (node is ScrollView) {
                    if (found != null) ambiguous = true
                    found = node
                    return
                }
                if (node.childCount > 16) return
                for (i in 0 until node.childCount) visit(node.getChildAt(i) as? ViewGroup ?: continue, depth + 1)
            }
            visit(feed, 0)
            return found?.takeUnless { ambiguous || budget < 0 }
        }

        private fun resolve(stage: ViewGroup, config: GlassConfig): SearchResult? {
            if (stage.childCount !in 5..16) return null
            val parts = stage.groups()
            val query = parts.singleOrNull { it.isClickable && it.width > stage.width / 2 &&
                it.height in 1..stage.height / 4 && it.label() != null } ?: return null
            val back = parts.singleOrNull { it.isClickable && it.right <= query.left &&
                it.childCount == 1 && it.getChildAt(0).javaClass.name == "com.horcrux.svg.SvgView" } ?: return null
            val plate = parts.singleOrNull { it.childCount == 0 && !it.isClickable && it.width == stage.width &&
                it.top <= query.top && it.bottom >= query.bottom && it.height <= query.height * 2 } ?: return null
            val band = parts.singleOrNull { !it.isClickable && it.width == stage.width &&
                abs(it.top - plate.bottom) <= 1 && it.height in 1..plate.height * 2 } ?: return null
            val strips = listOf(band) + band.groups()
            val strip = strips.singleOrNull { it.groups().any { v -> v is HorizontalScrollView } } ?: return null
            val tabs = strip.groups().filterIsInstance<HorizontalScrollView>().singleOrNull() ?: return null
            val actions = strip.groups().filter { it.isClickable && it.left >= tabs.right && it !== tabs }
            if (actions.size > 1) return null
            val filter = actions.singleOrNull()
            if (filter == null && tabs.width < strip.width * .9f) return null
            val feed = parts.singleOrNull { abs(it.top - band.bottom) <= 1 &&
                it.width == stage.width && it.height > stage.height / 3 } ?: return null
            if (stage.indexOfChild(plate) > min(stage.indexOfChild(back), stage.indexOfChild(query))) return null
            return SearchResult(stage, plate, back, query, query.label()!!, band, strip, tabs, filter, feed, config)
        }

        fun bind(owner: ViewGroup, config: GlassConfig): SearchResult? {
            var budget = 96
            var candidate: SearchResult? = null
            var ambiguous = false
            fun visit(node: ViewGroup, depth: Int, react: Boolean) {
                if (--budget < 0 || depth > 14 || ambiguous || !node.isShown ||
                    node.width < owner.width * .8f || node.height < owner.height / 2 ||
                    node is ScrollView || node is HorizontalScrollView) return
                val inside = react || node.javaClass.name == "com.facebook.react.ReactRootView"
                if (inside) resolve(node, config)?.let {
                    if (candidate != null) ambiguous = true
                    candidate = it
                    return
                }
                for (child in node.groups()) visit(child, depth + 1, inside)
            }
            visit(owner, 0, false)
            return candidate?.takeUnless { ambiguous || budget < 0 }
        }
    }
}

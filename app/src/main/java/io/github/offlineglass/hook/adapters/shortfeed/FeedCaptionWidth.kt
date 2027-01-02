package io.github.offlineglass.hook.adapters.shortfeed

import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Own only the space reserved by the native action column, never the text or its spans. */
internal class FeedCaptionWidth private constructor(private val path: List<Width>) {
    private class Width(val view: View, val target: Int, val end: Int) {
        private val parent = view.parent
        private val params = view.layoutParams
        private val margins = params as? ViewGroup.MarginLayoutParams
        private val nativeWidth = params.width
        private val nativeRight = margins?.rightMargin ?: 0
        private val relative = margins?.isMarginRelative == true && view.layoutDirection == View.LAYOUT_DIRECTION_LTR
        private val nativeEnd = margins?.marginEnd ?: 0
        private val changeEnd = relative && nativeEnd > end
        private val changeRight = !relative && nativeRight > end
        private val text = (view as? TextView)?.takeIf { it.maxWidth in view.width until target }
        private val max = text?.maxWidth
        fun attached() = view.parent === parent && view.layoutParams === params && view.isShown
        fun apply() {
            var dirty = false
            if (params.width != target) { params.width = target; dirty = true }
            if (changeEnd && margins != null && margins.marginEnd != end) { margins.marginEnd = end; dirty = true }
            if (changeRight && margins != null && margins.rightMargin != end) { margins.rightMargin = end; dirty = true }
            if (dirty) view.layoutParams = params
            if (text != null && text.maxWidth != target) text.maxWidth = target
        }
        fun restore() {
            if (view.layoutParams === params) {
                var dirty = false
                if (params.width == target) { params.width = nativeWidth; dirty = true }
                if (changeEnd && margins != null && margins.marginEnd == end) { margins.marginEnd = nativeEnd; dirty = true }
                if (changeRight && margins != null && margins.rightMargin == end) { margins.rightMargin = nativeRight; dirty = true }
                if (dirty) view.layoutParams = params
            }
            if (text != null && max != null && text.maxWidth == target) text.maxWidth = max
        }
    }

    fun valid() = path.all { it.attached() }
    fun apply() = path.forEach { it.apply() }
    fun restore() = path.forEach { it.restore() }

    companion object {
        // The series player inflates a per-build subclass of this panel.
        private fun isSeriesInfo(view: View): Boolean {
            var type: Class<*>? = view.javaClass
            while (type != null && type !== View::class.java) {
                if (type.name == "com.dragon.read.component.shortvideo.impl.infopanel.ShortSeriesInfoPanelV2")
                    return true
                type = type.superclass
            }
            return false
        }

        private fun View.isDescription() = id > 0 &&
            runCatching { resources.getResourceEntryName(id) }.getOrNull() == "desc"

        fun find(page: ViewGroup, rail: ViewGroup, family: FeedFamily): FeedCaptionWidth? {
            val w = page.width
            val d = page.resources.displayMetrics.density
            var budget = 360
            var anchor: View? = null
            var ambiguous = false
            fun visit(v: View, depth: Int, description: Boolean) {
                if (--budget < 0 || ambiguous || depth > 13 || v === rail ||
                    v.visibility != View.VISIBLE || v.height <= 0 || v.width <= 0) return
                val named = v.javaClass.simpleName
                val match = when (family) {
                    FeedFamily.HONGGUO -> v is ViewGroup && v.width >= w * .45f && isSeriesInfo(v)
                    FeedFamily.DOUYIN -> description && (named == "ScrollMentionTextView" || v.isDescription())
                    FeedFamily.TIKTOK -> v.isDescription()
                }
                if (match) {
                    if (anchor != null) ambiguous = true
                    anchor = v
                    return
                }
                if (v !is ViewGroup || v.width < w * .42f) return
                val inside = description || named == "FeedDescFrameLayout"
                for (i in 0 until v.childCount) {
                    if (budget < 0 || ambiguous) return
                    visit(v.getChildAt(i), depth + 1, inside)
                }
            }
            visit(page, 0, false)
            if (ambiguous || budget < 0) return null
            val leaf = anchor ?: return null
            val path = ArrayList<View>()
            var node = leaf
            var offset = 0
            while (node !== page) {
                path += node
                offset += node.left
                node = node.parent as? ViewGroup ?: return null
            }
            val inset = offset + leaf.paddingLeft
            if (inset !in 1..(w / 6)) return null
            // Follow only full-width wrappers of the same text column. Never stretch
            // author labels, inline badges, short text or the player itself.
            val widths = ArrayList<Width>()
            var x = 0
            for (v in path.asReversed()) {
                x += v.left
                val right = w - x - v.width
                if (x > inset || v.width < w * .45f || right < inset + 14*d || right > w * .42f) continue
                // MATCH_PARENT descendants will remeasure with their parent.
                // Leave those constraints intact unless the text itself is capped.
                val target = FeedActionGeometry.captionWidth(w, inset, x)
                if (widths.isNotEmpty() && v.layoutParams?.width == ViewGroup.LayoutParams.MATCH_PARENT &&
                    (v !is TextView || v.maxWidth !in v.width until target)) continue
                if (target > v.width && v.layoutParams != null)
                    widths += Width(v, target, if (widths.isEmpty()) inset else 0)
            }
            return if (widths.isEmpty()) null else FeedCaptionWidth(widths)
        }
    }
}

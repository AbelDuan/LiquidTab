package io.github.offlineglass.hook.adapters.mi_settings

import kotlin.math.roundToInt

/** Platform-independent policy. No dependency on adapter names, keys or OS versions. */
internal object SettingsCardLayout {
    const val MARGIN = 16
    const val PADDING = 16
    const val RADIUS = 26
    const val SINGLE_LINE = 52
    const val TWO_LINES = 68
    const val GROUP_GAP = 20

    // The native 10 x 16 vector's outermost curve is at 8.93, inset from
    // its ImageView. Other aspect ratios retain the measured drawable edge.
    fun arrowTip(left: Float, right: Float, height: Float, rtl: Boolean): Float {
        val width = right - left
        val inset = if (kotlin.math.abs(width * 1.6f - height) < 2f) width * .107f else 0f
        return if (rtl) left + inset else right - inset
    }

    fun searchMargin(defaultPx: Int) = (defaultPx * 1.2f).roundToInt()

    // The bundled GlasmioSearchToolbar centers a 48dp row within its host.
    // Use the visible row for both the glass and the MIUIX touch targets.
    fun searchHeight(density: Float) = (48f * density).roundToInt()
    fun searchInset(hostHeight: Int, rowHeight: Int) =
        (hostHeight - rowHeight).coerceAtLeast(0) / 2

    fun keyboardLift(ime: Int, gap: Int, spacing: Int) =
        if (ime > 0) (ime + spacing - gap).coerceAtLeast(0) else 0

    // Same reveal interval as GlasmioSearchToolbar. These are the actual native hit bounds.
    fun cancelReveal(p: Float) = ((p - .35f) / .45f).coerceIn(0f, 1f)

    // Round the two native slots separately, including during IME reversals.
    fun fieldWidth(width: Int, height: Int, density: Float, reveal: Float) =
        width - (height * reveal).roundToInt() - (8f * density * reveal).roundToInt()

    fun <T> searchPanel(candidates: List<T>, editorCount: Int, cancelCount: Int): T? =
        if (editorCount == 1 && cancelCount == 1) candidates.singleOrNull() else null

    // Closed form of Glasmio's critically damped search spring (stiffness 195).
    // Retain velocity when the gesture reverses, even during keyboard dismissal.
    class Spring {
        var value = 0f
            private set
        private var speed = 0f
        fun step(target: Float, seconds: Float, frequency: Float = 13.96424f): Boolean {
            if (value == target && speed == 0f) return false
            val delta = value - target
            val rate = speed + frequency * delta
            val decay = kotlin.math.exp(-frequency * seconds)
            value = target + (delta + rate * seconds) * decay
            speed = (speed - rate * frequency * seconds) * decay
            if (kotlin.math.abs(value - target) > .001f || kotlin.math.abs(speed) > .025f) return true
            snap(target)
            return false
        }
        fun snap(target: Float) { value = target; speed = 0f }
    }

    fun clearance(native: Int, gap: Int, bar: Int, extra: Int) = maxOf(native, gap + bar + extra)

    fun <T> homeBar(contentCount: Int, bars: List<T>, actionCount: (T) -> Int): T? =
        if (contentCount == 1) bars.singleOrNull()?.takeIf { actionCount(it) == 1 } else null

    data class Evidence(val title: Boolean, val icon: Boolean, val accessory: Boolean,
                        val interactive: Boolean, val search: Boolean) {
        val preference get() = title && icon && accessory && interactive && !search
    }

    enum class Edge(val first: Boolean, val last: Boolean) {
        SINGLE(true, true), FIRST(true, false), MIDDLE(false, false), LAST(false, true)
    }

    // The visible endpoints of a recycled list aren't necessarily group endpoints.
    // A native state, a header, or an actual gap takes precedence over a viewport edge.
    fun edge(native: Edge?, before: Boolean?, after: Boolean?,
             atTop: Boolean, atBottom: Boolean): Edge {
        val first = before ?: native?.first ?: atTop
        val last = after ?: native?.last ?: atBottom
        return when {
            first && last -> Edge.SINGLE
            first -> Edge.FIRST
            last -> Edge.LAST
            else -> Edge.MIDDLE
        }
    }

    fun boundary(earlier: Edge?, later: Edge?, gap: Int, tolerance: Int): Boolean =
        gap > tolerance || earlier?.last == true || later?.first == true

    fun groupSpacer(known: Boolean, before: Boolean?, after: Boolean?): Boolean =
        (before ?: known) && (after ?: known)

    fun <T> uniqueHomeList(candidates: List<Pair<T, Int>>): T? =
        candidates.singleOrNull { it.second >= 2 }?.first

    fun homeContainer(id: String, parent: String, host: String, hasHeader: Boolean): Boolean =
        id == "scroll_headers" && parent == "springbacklayout" &&
            host == "nestedheaderlayout" && hasHeader

    fun groupEdge(previous: Int?, current: Int, next: Int?): Edge =
        if (current == Int.MIN_VALUE) Edge.SINGLE
        else edge(null, previous != current, next != current, false, false)

    // MIUIX supplies half of the gap on each side. Item zero keeps its native
    // bottom margin (or banner padding), so item one supplies only the balance.
    fun gapAbove(gap: Int, index: Int, firstBottom: Int): Int =
        if (index == 1) (gap - firstBottom).coerceAtLeast(0) else gap - gap / 2

    // Honor a container's existing inset and do not compound it after a rebind.
    fun inset(margin: Int, nativeInset: Int) = (margin - nativeInset.coerceAtLeast(0)).coerceAtLeast(0)
}

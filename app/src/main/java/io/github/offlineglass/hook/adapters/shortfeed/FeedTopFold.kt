package io.github.offlineglass.hook.adapters.shortfeed

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.glasmio.GlasmioContactRow
import kotlin.math.abs
import kotlin.math.roundToInt

/** The visible feed bar owns both the clock and motion. The title only projects its geometry. */
internal class FeedTopFold(overlay: View) {
    private val slop = ViewConfiguration.get(overlay.context).scaledTouchSlop
    private var pointer = false
    private var downX = 0f
    private var downY = 0f
    var progress = 0f
        private set
    val joined get() = progress > 0f
    private var geometryWidth = 0
    private var geometryHeight = 0
    private var geometryProgress = -1f
    private var search = false
    private var fullWidth = 0
    private var sideWidth = 0f
    private var titleWidth = 0f
    private var gap = 0
    var alpha = 1f
        private set

    fun update(panel: View, fraction: Float, ink: Float, touching: Boolean) {
        // Keep an in-flight touch on its original target. No independent timer or animator.
        val next = if (pointer || touching) progress else fraction.coerceIn(0f, 1f)
        val opacity = FeedChromeDelay.topInk(ink)
        if (next == progress && alpha == opacity) return
        progress = next
        alpha = opacity
        panel.invalidate()
    }

    fun reset() {
        progress = 0f
        alpha = 1f
        pointer = false
        geometryProgress = -1f
    }

    /** Keep the expanded page mapping independent from the shrinking glass bounds. */
    fun width(panel: GlassHostLayout, expanded: Int, height: Int, spacing: Int, d: Float,
              showSearch: Boolean, measured: Float): Int {
        fullWidth = expanded
        sideWidth = height.toFloat()
        titleWidth = measured.coerceIn(height.toFloat(), maxOf(height.toFloat(), expanded - sideWidth))
        gap = spacing
        if (!joined) {
            panel.setAccessoryShape(null)
            geometryProgress = -1f
            return expanded
        }
        val count = if (showSearch) 2 else 1
        // The ellipsis is a persistent action, distinct from the left drawer.
        val endPadding = if (showSearch) 0f else 4f * d
        val w = (blend(expanded.toFloat(), sideWidth + titleWidth + endPadding) +
            count * (height + spacing * (1f - progress))).roundToInt()
        if (geometryWidth != w || geometryHeight != height || geometryProgress != progress || search != showSearch) {
            geometryWidth = w
            geometryHeight = height
            geometryProgress = progress
            search = showSearch
            val inset = (height + spacing) * (1f - progress * progress)
            panel.setAccessoryShape(GlasmioContactRow.joinActions(w.toFloat(), height.toFloat(), d, inset, showSearch))
            panel.invalidate()
        }
        return w
    }

    private fun blend(start: Float, end: Float) = start + (end - start) * progress
    fun labelX(fraction: Float, pad: Float, menu: Boolean = false): Float {
        val start = sideWidth + gap + pad + (fullWidth - 2f * pad) * fraction
        val end = if (menu) sideWidth * 1.5f else 2f * sideWidth + titleWidth * .5f
        return blend(start, end)
    }
    fun lensWidth(normal: Float) = blend(normal, titleWidth)
    fun expandedWidth() = fullWidth

    /** During contact, Android's expanded tab map must not receive a tap on a side glyph. */
    enum class Hit { DRAWER, MENU, SEARCH, EXPAND }

    fun touch(event: MotionEvent, panel: View?, action: (Hit) -> Unit): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pointer = joined && panel != null && event.x >= panel.left && event.x < panel.right &&
                event.y >= panel.top && event.y < panel.bottom
            downX = event.x
            downY = event.y
        }
        if (!pointer) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                pointer = false
                if (panel != null && abs(event.x - downX) < slop && abs(event.y - downY) < slop) {
                    val x = event.x - panel.left
                    action(when {
                        x < sideWidth -> Hit.DRAWER
                        x < 2f * sideWidth -> Hit.MENU
                        search && x > panel.width - sideWidth -> Hit.SEARCH
                        else -> Hit.EXPAND
                    })
                }
                panel?.invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pointer = false
                panel?.invalidate()
            }
        }
        return true
    }
}

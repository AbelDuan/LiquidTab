package io.github.offlineglass.hook.topbar

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/** One pointer owns the channel strip until up, even outside the original thumb. */
internal class GlasmioChannelDrag(private val host: View) {
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop
    private val hit = Rect()
    private val screen = IntArray(2)
    var externalMenu: View? = null
    var onExternalMenu: (() -> Unit)? = null
    private var pointer = -1
    private var initial = -1
    private var startX = 0f
    private var startY = 0f
    private var anchor = .5f
    private var moved = false
    private var consumed = false
    private var downLayout: TopBarTabLayout? = null
    private var downWidth = 0
    val active get() = pointer >= 0
    val held get() = active && !consumed && initial >= 0
    var center = 0f
        private set
    var width = 1f
        private set
    var sequence = 0
        private set

    fun cancel() {
        if (!active) return
        pointer = -1
        downLayout = null
        host.parent?.requestDisallowInterceptTouchEvent(false)
        host.invalidate()
    }

    fun dispatch(event: MotionEvent, count: Int, layout: TopBarTabLayout?, pad: Float,
                 actions: Set<Int>, selected: Int, tap: (Int) -> Unit): Boolean {
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        if (down) {
            cancel()
            pointer = event.getPointerId(0)
            downLayout = layout
            downWidth = host.width
            consumed = false
            moved = false
            startX = event.x
            startY = event.y
            host.parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (!active) return false
        val up = event.actionMasked == MotionEvent.ACTION_UP
        val p = event.findPointerIndex(pointer)
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || p < 0 ||
            event.pointerCount != 1 || downWidth != host.width ||
            (downLayout !== layout && (layout == null || downLayout?.sameSlots(layout) != true))) {
            cancel()
            return true
        }
        if (consumed) {
            if (up) cancel()
            return true
        }
        val x = event.getX(p)
        val y = event.getY(p)
        val step = ((host.width - 2 * pad) / count).coerceAtLeast(1f)
        fun edge(i: Int) = layout?.edge(i, host.width, pad) ?: (pad + step * i)
        val index = (((layout?.toUniform(x, host.width, pad) ?: x) - pad) / step)
            .toInt().coerceIn(0, count - 1)
        val left = edge(index)
        val span = (edge(index + 1) - left).coerceAtLeast(1f)
        if (down) {
            initial = if (index in actions) -1 else index
            if (initial < 0) return true
            anchor = ((x - left) / span).coerceIn(0f, 1f)
            sequence++
        }
        moved = moved || kotlin.math.abs(x - startX) > slop || kotlin.math.abs(y - startY) > slop
        val inside = x >= 0f && x < host.width && y >= 0f && y < host.height
        if (initial < 0) {
            if (up) {
                cancel()
                if (!moved && inside && index in actions) tap(index)
            }
            return true
        }
        val button = externalMenu
        val externalHit = moved && button != null && button.isShown && button.isEnabled &&
            button.alpha > .01f && button.rootView === host.rootView &&
            button.getLocalVisibleRect(hit) && run {
                button.getLocationOnScreen(screen)
                hit.contains(kotlin.math.floor(event.rawX - screen[0]).toInt(),
                    kotlin.math.floor(event.rawY - screen[1]).toInt())
            }
        if (externalHit || (inside && index in actions && (moved || up))) {
            // Latch before invoking native code. Opening the menu can synchronously
            // replace the row or send CANCEL to this host.
            consumed = true
            host.invalidate()
            if (up) cancel()
            if (externalHit) onExternalMenu?.invoke() ?: button.performClick() else tap(index)
            return true
        }
        if (up) {
            cancel()
            if (index !in actions && (index != selected || (!moved && index == initial))) tap(index)
            return true
        }
        if (index !in actions && (down || moved)) {
            width = span
            val first = if (0 in actions) 1 else 0
            val last = if (count - 1 in actions) count - 2 else count - 1
            val low = edge(first) + span / 2f
            val high = (edge(last + 1) - span / 2f).coerceAtLeast(low)
            center = if (down) left + span / 2f else (x + (.5f - anchor) * span).coerceIn(low, high)
            host.invalidate()
        }
        return true
    }
}

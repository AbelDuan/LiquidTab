package io.github.offlineglass.hook.adapters.shortfeed

import kotlin.math.abs

/** Observes a single already-bound player track. Never consumes or replays input. */
internal class FeedSeekGesture {
    private var down = false
    private var dragging = false
    private var x = 0f
    private var y = 0f
    private var threshold = 0
    private var until = 0L

    fun begin(rawX: Float, rawY: Float, left: Int, top: Int, width: Int, height: Int, padding: Int, slop: Int) {
        reset()
        if (!contains(rawX, rawY, left, top, width, height, padding)) return
        down = true
        x = rawX
        y = rawY
        threshold = slop
    }

    fun move(rawX: Float, rawY: Float) {
        if (!down || dragging) return
        val dx = abs(rawX - x)
        val dy = abs(rawY - y)
        if (maxOf(dx, dy) < threshold) return
        if (dx > dy) dragging = true else reset()
    }

    fun finish(now: Long) {
        // The player may restore its action strip after the UP event.
        if (down && dragging) until = now + RECOVERY_MS
        down = false
        dragging = false
    }

    fun holding(now: Long, pressed: Boolean): Boolean {
        if (down && pressed) dragging = true
        return down || now < until
    }

    fun reset() {
        down = false
        dragging = false
        until = 0L
    }

    companion object {
        const val RECOVERY_MS = 280L
        fun contains(x: Float, y: Float, left: Int, top: Int, width: Int, height: Int, padding: Int) =
            width > 0 && height > 0 && x >= left && x < left + width &&
                y >= top - padding && y <= top + height + padding
    }
}

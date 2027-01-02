package io.github.offlineglass.hook.adapters.bilibili_in

import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/** Follow the actual, centered progress child. Offsets, thresholds and callbacks stay native. */
internal class BilibiliInRefreshIndicator {
    private var container: ViewGroup? = null
    private var circle: View? = null
    private val location = IntArray(2)
    private var baseline = 0f
    private var applied = Float.NaN
    private var count = -1
    private var diameter = 0
    private var nextProbe = 0L

    fun update(feed: View?, safeTop: Int, density: Float) {
        var parent = feed?.parent as? ViewGroup
        var depth = 0
        while (parent != null && parent !== container && depth++ < 24) {
            if (parent.javaClass.name == "tv.danmaku.bili.widget.swiperefresh.SwipeRefreshLayout" ||
                parent.javaClass.name == "androidx.swiperefreshlayout.widget.SwipeRefreshLayout") break
            parent = parent.parent as? ViewGroup
        }
        if (parent == null || depth > 24) { restore(); return }
        if (parent !== container) {
            restore()
            container = parent
            val source = parent
            diameter = runCatching {
                source.javaClass.getMethod("getProgressCircleDiameter").invoke(source) as Int
            }.getOrDefault(0)
        }
        val cached = circle
        if (cached?.parent !== parent || count != parent.childCount) {
            if (cached == null && count == parent.childCount && android.os.SystemClock.uptimeMillis() < nextProbe) return
            release()
            nextProbe = android.os.SystemClock.uptimeMillis() + 250L
            count = parent.childCount
            if (count !in 2..12 || parent.width <= 0) return
            var match: View? = null
            for (i in 0 until count) {
                val child = parent.getChildAt(i)
                val size = child.width
                if (size < 20 * density || size > 80 * density || size != child.height ||
                    abs(child.left + child.right - parent.width) > 2 ||
                    (diameter > 0 && abs(size - diameter) > 2)) continue
                if (match != null) return
                match = child
            }
            circle = match
        }
        val spinner = circle ?: return
        if (spinner.visibility != View.VISIBLE || !parent.isShown) return
        if (spinner.translationY != applied) baseline = spinner.translationY
        parent.getLocationInWindow(location)
        val minimum = safeTop - location[1] - spinner.top
        val offset = maxOf(baseline, minimum.toFloat())
        if (spinner.translationY != offset) spinner.translationY = offset
        applied = offset
    }

    private fun release() {
        circle?.let { if (it.translationY == applied) it.translationY = baseline }
        circle = null
        applied = Float.NaN
    }

    fun restore() {
        release()
        container = null
        count = -1
        nextProbe = 0L
    }
}

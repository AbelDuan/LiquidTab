package io.github.offlineglass.hook.adapters.shortfeed

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup

/** One owner for native actions and touch, with a second parked cell during a swipe. */
internal class FeedPagerRails(private val family: FeedFamily) {
    private class Cell {
        var holder: ViewGroup? = null
        var binding: FeedRailBinding? = null
        var phase = -1
        var children = -1
        var misses = 0
        var retryAt = 0L

        fun reset() {
            binding?.release()
            binding = null
            holder = null
            phase = -1
            misses = 0
            retryAt = 0L
        }
    }

    private val viewport = Rect()
    private val visible = Rect()
    private val cells = arrayOf(Cell(), Cell())
    private val holders = arrayOfNulls<ViewGroup>(2)
    private val edges = IntArray(4)
    private var pager: ViewGroup? = null
    val active get() = pager != null
    var opacity = 1f
        private set
    var interactive = false
        private set

    fun clear() {
        pager = null
        interactive = false
        for (i in cells.indices) {
            cells[i].reset()
            holders[i] = null
        }
    }

    fun resolve(container: ViewGroup, now: Long, previous: FeedRailBinding?): FeedRailBinding? {
        interactive = false
        if (pager !== container) {
            clear()
            pager = container
        }
        if (container.childCount !in 1..12 || !container.isShown ||
            !container.getGlobalVisibleRect(viewport) || viewport.width() < container.width * .75f) {
            clear()
            return null
        }
        var count = 0
        holders.fill(null)
        edges.fill(0)
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i) as? ViewGroup ?: continue
            if (child.visibility != View.VISIBLE || child.alpha <= .01f ||
                child.height < container.height * .6f || !child.getGlobalVisibleRect(visible) ||
                !visible.intersect(viewport) || visible.width() < container.width * .75f) continue
            if (count == 2) {
                clear()
                return null
            }
            holders[count] = child
            edges[count * 2] = visible.top
            edges[count * 2 + 1] = visible.bottom
            count++
        }
        if (count == 2 && minOf(edges[1], edges[3]) > maxOf(edges[0], edges[2]) + 1) {
            clear()
            return null
        }
        // Release departed holders before acquiring their recycled children.
        for (cell in cells) if (cell.holder !== holders[0] && cell.holder !== holders[1]) cell.reset()
        if (count == 0) return null
        val height = viewport.height()
        val owner = FeedActionGeometry.owner(edges[0], edges[1], edges[2], edges[3], height)
        var selected: FeedRailBinding? = null
        var parked = 0
        for (i in 0 until count) {
            val holder = holders[i] ?: continue
            val cell = cells.firstOrNull { it.holder === holder } ?: cells.first { it.holder == null }
            cell.holder = holder
            val phase = when {
                i != owner -> 0
                edges[2 * i + 1] - edges[2 * i] < height - 2 -> 1
                else -> 2
            }
            val old = cell.binding
            if (old != null && (!old.belongsTo(holder) || old.recordArrived(now))) {
                old.release()
                cell.binding = null
                cell.phase = -1
            }
            if (phase != cell.phase || holder.childCount != cell.children) {
                cell.phase = phase
                cell.children = holder.childCount
                cell.misses = 0
                cell.retryAt = 0L
            }
            if (cell.binding == null && now >= cell.retryAt) {
                cell.binding = FeedRailBinding.resolve(holder, family, singleHolder = true)
                if (cell.binding == null) {
                    val delay = when (++cell.misses) { 1 -> 32L; 2 -> 80L; 3 -> 240L; else -> 1000L }
                    cell.retryAt = now + delay
                    if (cell.misses <= 3) container.postInvalidateDelayed(delay + 1)
                }
            }
            val binding = cell.binding ?: continue
            binding.layoutCaption(now)
            if (i == owner) selected = binding
            else for (slot in binding.slots) slot.conceal()
            parked++
        }
        opacity = 1f
        interactive = selected != null
        // At exactly half coverage there is no click owner. Keep the last ink
        // for that frame only if both non-overlapping pages are still bound.
        if (owner < 0 && parked == 2 && previous != null &&
            cells.any { it.binding === previous }) return previous
        if (selected != null && count == 2 && parked == 1) {
            val fraction = (edges[owner * 2 + 1] - edges[owner * 2]) / height.toFloat()
            val t = (fraction * 2f - 1f).coerceIn(0f, 1f)
            opacity = t * t * (3 - 2 * t)
        }
        return selected
    }
}

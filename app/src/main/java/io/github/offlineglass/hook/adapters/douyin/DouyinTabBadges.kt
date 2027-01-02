package io.github.offlineglass.hook.adapters.douyin

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** The native tab inflates badge stubs on demand. Keep its artwork and counter
 * formatting, but bind them to native slot identity, not the projected order. */
internal class DouyinTabBadges {
    private var row: ViewGroup? = null
    private val cells = arrayOfNulls<View>(5)
    private val candidates = Array(5) { ArrayList<View>(3) }
    private val visible = arrayOfNulls<View>(5)
    private val signature = IntArray(5)
    private var pending = true
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> pending = true }
    var key: Any = Any()
        private set

    fun clear() {
        cells.forEachIndexed { index, cell ->
            cell?.removeOnLayoutChangeListener(layout)
            candidates[index].clear()
        }
        row = null
        cells.fill(null)
        visible.fill(null)
        signature.fill(0)
        pending = true
        key = Any()
    }

    fun sync(source: ViewGroup?, host: View) {
        val next = source?.takeIf { it.childCount == 5 && it.isAttachedToWindow }
        if (row !== next) {
            clear()
            row = next
            host.invalidate()
        }
        if (next == null) return
        var changed = false
        for (i in cells.indices) {
            if (i == 2) continue
            val cell = next.getChildAt(i)
            val replaced = cells[i] !== cell
            if (replaced) {
                cells[i]?.removeOnLayoutChangeListener(layout)
                cells[i] = cell
                cell.addOnLayoutChangeListener(layout)
            }
            val list = candidates[i]
            if (replaced || pending) {
                list.clear()
                if (collect(cell, list, 0, 80) < 0) list.clear()
            }
            var badge: View? = null
            for (candidate in list) {
                if (!visibleIn(candidate, next)) continue
                if (badge != null) { badge = null; break }
                badge = candidate
            }
            val state = if (badge == null) 0 else
                31 * (31 * badge.width + badge.height) + ((badge as? TextView)?.text?.hashCode() ?: 0)
            if (visible[i] !== badge || signature[i] != state) {
                visible[i] = badge
                signature[i] = state
                changed = true
            }
        }
        pending = false
        if (changed) {
            key = Any()
            host.invalidate()
        }
    }

    private fun collect(view: View, result: MutableList<View>, depth: Int, budget: Int): Int {
        if (budget <= 0) return -1
        var left = budget - 1
        if (view.javaClass.name == "com.bytedance.dux.badge.DuxBadgeView") {
            result.add(view)
        } else if (view is ViewGroup && depth < 7) {
            for (i in 0 until view.childCount) {
                left = collect(view.getChildAt(i), result, depth + 1, left)
                if (left < 0) break
            }
        }
        return left
    }

    private fun visibleIn(view: View, parent: View): Boolean {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return false
        var child = view
        while (child !== parent) {
            if (child.visibility != View.VISIBLE || child.alpha <= .01f || child.width <= 0 || child.height <= 0) return false
            child = child.parent as? View ?: return false
        }
        return true
    }

    fun draw(canvas: Canvas, slot: Int, cx: Float, cy: Float, icon: Float, slotWidth: Float, top: Float) {
        val badge = visible[slot] ?: return
        if (badge.width <= 0 || badge.height <= 0) return
        val scale = minOf(1f, icon * .55f / badge.height, slotWidth * .47f / badge.width)
        val halfWidth = badge.width * scale * .5f
        val x = cx + minOf(icon * .43f, slotWidth * .49f - halfWidth)
        val y = maxOf(top, cy - icon * .39f - badge.height * scale * .5f)
        val save = canvas.save()
        try {
            canvas.translate(x - halfWidth, y)
            canvas.scale(scale, scale)
            badge.draw(canvas)
        } finally { canvas.restoreToCount(save) }
    }
}

package io.github.offlineglass.hook.adapters.pdd

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView

/** The host uses settings order. Only the native row knows the current server order. */
internal class PddTabs private constructor(
    private val row: LinearLayout,
    private val cells: Array<RelativeLayout>,
    private val groups: Array<Int?>,
    private val nativeIndex: IntArray,
) {
    private val titles = Array(cells.size) { titleOf(cells[it]) }
    private val counts = IntArray(cells.size) { cells[it].childCount }

    fun cell(slot: Int) = cells[nativeIndex[slot]]

    data class Artwork(val icon: ImageView, val caption: TextView, val badge: View?)

    /** Resolve only when capturing a changed cell. The badge can be a dot or a count.
     * Campaigns may reposition the dot relative to the icon instead of the parent. */
    fun artwork(slot: Int): Artwork? {
        val cell = cell(slot)
        val caption = titles[nativeIndex[slot]] ?: return null
        if (caption.id == View.NO_ID) return null
        var icon: ImageView? = null
        for (i in 0 until cell.childCount) {
            val image = cell.getChildAt(i) as? ImageView ?: continue
            val params = image.layoutParams as? RelativeLayout.LayoutParams ?: continue
            if (params.getRule(RelativeLayout.CENTER_HORIZONTAL) == 0 ||
                params.getRule(RelativeLayout.ABOVE) != caption.id) continue
            if (icon != null) return null
            icon = image
        }
        val primary = icon ?: return null
        var badge: View? = null
        for (i in 0 until cell.childCount) {
            val child = cell.getChildAt(i)
            if (child === primary || child === caption || child.visibility != View.VISIBLE ||
                child !is TextView && child !is ImageView) continue
            val params = child.layoutParams as? RelativeLayout.LayoutParams ?: continue
            val anchoredToCell = params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0 &&
                (params.getRule(RelativeLayout.ALIGN_PARENT_LEFT) != 0 ||
                    params.getRule(RelativeLayout.ALIGN_PARENT_START) != 0)
            val anchoredToIcon = primary.id != View.NO_ID && primary.id != 0 &&
                params.getRule(RelativeLayout.ALIGN_LEFT) == primary.id &&
                params.getRule(RelativeLayout.ALIGN_TOP) == primary.id
            if (!anchoredToCell && !anchoredToIcon) continue
            if (badge != null) return null
            badge = child
        }
        return Artwork(primary, caption, badge)
    }

    fun matches(source: ViewGroup?): Boolean {
        if (source !== row || row.childCount != cells.size) return false
        for (i in cells.indices) {
            val cell = cells[i]
            if (row.getChildAt(i) !== cell || cell.childCount != counts[i] ||
                (cell.tag as? Int) != groups[i] || cell.getTag(cell.id) != i ||
                titles[i]?.let { it.parent !== cell } == true) return false
        }
        return true
    }

    // The caption stays selected even for image-only campaigns where it is GONE.
    // The other TextView in a cell is a badge and must never vote.
    fun selected(): Int? {
        var result: Int? = null
        for (slot in nativeIndex.indices) {
            val title = titles[nativeIndex[slot]] ?: continue
            if (!title.isSelected) continue
            if (result != null) return null
            result = slot
        }
        return result
    }

    fun click(slot: Int): Boolean {
        if (slot !in nativeIndex.indices || !row.isAttachedToWindow || !matches(row)) return false
        val cell = cell(slot)
        if (!cell.isEnabled || cell.visibility != View.VISIBLE) return false
        if (cell.hasOnClickListeners()) return cell.performClick()
        // Tall artwork can transfer the listener to a bottom-aligned hit area.
        // Never try an arbitrary clickable badge or dispatch twice.
        var hit: View? = null
        for (i in 0 until cell.childCount) {
            val child = cell.getChildAt(i)
            val params = child.layoutParams as? RelativeLayout.LayoutParams ?: continue
            if (child.javaClass != View::class.java || !child.hasOnClickListeners() ||
                params.width != ViewGroup.LayoutParams.MATCH_PARENT || params.height <= 0 ||
                params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0) continue
            if (hit != null) return false
            hit = child
        }
        return hit?.takeIf { it.isEnabled && it.visibility == View.VISIBLE }?.performClick() == true
    }

    companion object {
        // HomeBottomTab business groups, also stored as the cell's unkeyed tag.
        // Campaigns do not have a constant group, title, drawable or resource ID.
        private const val HOME = 0
        private const val VIDEO = 14
        private const val CHAT = 3
        private const val PROFILE = 4

        fun bind(source: ViewGroup?): PddTabs? {
            val row = source as? LinearLayout ?: return null
            if (row.orientation != LinearLayout.HORIZONTAL || row.childCount != 5) return null
            val cells = Array(5) { row.getChildAt(it) as? RelativeLayout ?: return null }
            val groups = Array(5) { cells[it].tag as? Int }
            val order = IntArray(5) { -1 }
            for (i in cells.indices) {
                val cell = cells[i]
                // PddTabView's click listener reads this exact keyed tag.
                if (cell.getTag(cell.id) != i || cell.childCount !in 1..16) return null
                val slot = when (groups[i]) {
                    HOME -> 0
                    VIDEO -> 1
                    CHAT -> 3
                    PROFILE -> 4
                    else -> roleFromCaption(cell) ?: PDD_PROMOTION_INDEX
                }
                if (order[slot] != -1) return null
                order[slot] = i
            }
            return PddTabs(row, cells, groups, order)
        }

        // When a stable group's number changes, the native accessible name is
        // the caption followed by an optional badge. Never match campaign copy.
        private fun roleFromCaption(cell: RelativeLayout): Int? {
            val text = titleOf(cell)?.text?.toString()?.takeIf { it.isNotBlank() } ?: return null
            val description = cell.contentDescription?.toString() ?: return null
            if (!description.startsWith(text) || !description.drop(text.length).all(Char::isDigit)) return null
            val labels = targetSpec.entryLabels
            return labels.indices.singleOrNull { it != PDD_PROMOTION_INDEX && labels[it] == text }
        }

        private fun titleOf(cell: RelativeLayout): TextView? {
            var title: TextView? = null
            for (i in 0 until cell.childCount) {
                val text = cell.getChildAt(i) as? TextView ?: continue
                val params = text.layoutParams as? RelativeLayout.LayoutParams ?: continue
                if (params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0 ||
                    params.getRule(RelativeLayout.CENTER_HORIZONTAL) == 0) continue
                if (title != null) return null
                title = text
            }
            return title
        }
    }
}

/** Ignore only the outgoing native selection while a dispatched click is being acknowledged. */
internal class PddSelection {
    private var previous: Int? = null
    private var target: Int? = null
    private var deadline = 0L

    fun dispatched(from: Int?, to: Int, now: Long) {
        previous = from
        target = to
        deadline = now + ACK_MS
    }

    fun resolve(native: Int?, now: Long): Int? {
        val pending = target ?: return native
        if (now < deadline && native != pending && (native == null || native == previous)) return pending
        val confirmed = native ?: previous
        clear()
        return confirmed
    }

    fun clear() {
        target = null
        previous = null
    }

    companion object {
        const val ACK_MS = 650L
    }
}

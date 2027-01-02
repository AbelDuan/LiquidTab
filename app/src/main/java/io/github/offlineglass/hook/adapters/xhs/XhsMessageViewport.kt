package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.GlassHostLayout
import kotlin.math.roundToInt

/** The inbox owns one vertical list and transient full-width notices outside it. */
internal class XhsMessageViewport {
    private var page: ViewGroup? = null
    private var bottom = 0
    private var list: ViewGroup? = null
    private var listBottom = 0
    private var clip = true
    private var header: XhsMessageHeader? = null
    private val position = IntArray(2)
    private var notice: ViewGroup? = null
    private var base = 0f
    private var applied = 0f

    fun update(pages: ViewGroup?, host: GlassHostLayout) {
        val root = pages?.uniqueChild { isPage(it) && it.isShown } as? ViewGroup
        if (root !== page) {
            restore()
            page = root
            bottom = root?.paddingBottom ?: 0
        }
        if (root == null || root.width <= 0 || root.height <= 0 || host.height <= 0) return
        if (root.paddingBottom != 0) {
            bottom = root.paddingBottom
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, 0)
        }
        host.getLocationInWindow(position)
        val barTop = position[1]
        if (barTop <= 0) return
        val gap = (12f * root.resources.displayMetrics.density).roundToInt()
        val floor = liftNotice(root, barTop) - gap

        // Only inspect the page shell. Never traverse chat rows, adjacent pages or carousels.
        val column = root.uniqueChild { it is android.widget.LinearLayout && it.height > root.height / 2 } as? ViewGroup
        val refresh = column?.uniqueChild { it is ViewGroup && it.height > column.height / 2 } as? ViewGroup
        val feed = refresh?.uniqueChild { XhsTopBinding.isRecycler(it) } as? ViewGroup
        if (feed !== list || header?.valid() == false) {
            restoreList()
            if (feed != null) {
                list = feed
                listBottom = feed.paddingBottom
                clip = feed.clipToPadding
            }
        }
        if (feed == null) return
        if (header == null) header = XhsMessageHeader.bind(root, column, refresh, feed, host.config)
        header?.update(host.config)
        feed.getLocationInWindow(position)
        val clearance = maxOf(listBottom, position[1] + feed.height - floor)
        if (feed.paddingBottom != clearance)
            feed.setPadding(feed.paddingLeft, feed.paddingTop, feed.paddingRight, clearance)
        if (feed.clipToPadding) feed.clipToPadding = false
    }

    private fun liftNotice(root: ViewGroup, barTop: Int): Int {
        val card = root.uniqueChild { child ->
            child is ViewGroup && child.isShown && child.bottom == root.height &&
                child.height in 1..(root.height / 3) && child.width >= root.width * .8f &&
                child.uniqueChild { it is TextView && it.isShown } != null &&
                child.uniqueChild { it is ImageView && it.isShown } != null &&
                child.uniqueChild { it.isClickable && it.width >= child.width * .7f } != null
        } as? ViewGroup
        if (card !== notice) {
            releaseNotice()
            notice = card
            base = card?.translationY ?: 0f
            applied = base
        }
        if (card == null) return barTop
        root.getLocationInWindow(position)
        val y = position[1] - root.scrollY
        // The card includes native padding around its hit area. Align the outer
        // container with the bar, preserving that gap and both native click targets.
        if (card.translationY != applied) base = card.translationY
        applied = minOf(base, (barTop - y - card.bottom).toFloat())
        if (card.translationY != applied) card.translationY = applied
        return y + card.top + applied.roundToInt()
    }

    private fun releaseNotice() {
        notice?.let { if (it.translationY == applied && applied != base) it.translationY = base }
        notice = null
    }

    private fun restoreList() {
        header?.restore()
        header = null
        list?.let {
            it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, listBottom)
            it.clipToPadding = clip
        }
        list = null
    }

    fun restore() {
        val root = page ?: return
        releaseNotice()
        restoreList()
        if (root.paddingBottom == 0 && bottom != 0)
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, bottom)
        page = null
    }

    companion object {
        fun isPage(view: View) = view.javaClass.name == "com.xingin.im.v2.message.MessagePageView"
    }
}

internal inline fun ViewGroup.uniqueChild(matches: (View) -> Boolean): View? {
    var result: View? = null
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (!matches(child)) continue
        if (result != null) return null
        result = child
    }
    return result
}

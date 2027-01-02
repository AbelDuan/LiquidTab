package io.github.offlineglass.hook.adapters.hongguo

import io.github.offlineglass.hook.navigation.FeedCollapsePage
import kotlin.math.roundToInt

/** One stable page per channel, independent of player recycling and temporary native overlays. */
internal class HongguoFeedMotion {
    private var cached: FeedCollapsePage? = null

    fun page(role: HongguoPage, channel: String?, seconds: Int): FeedCollapsePage {
        val video = role == HongguoPage.HOME
        val old = cached
        val key = if (video) channel ?: old?.takeIf { it.retainOnHide }?.key ?: role else role
        val dwell = if (video) seconds.coerceIn(15, 120) * 1_000L else null
        if (old?.key == key && old.dwellMs == dwell) return old
        return FeedCollapsePage(key, dwell, collapseOnScroll = true, retainOnHide = video,
            expandOnScroll = false).also { cached = it }
    }

    fun clear() { cached = null }

    companion object {
        // The closest painted edge can switch from the horizontal rail to either lens.
        // The stable host itself never changes height during a fold.
        fun trackBottom(restingTop: Int, bottomGap: Int, panelTop: Float, rowTop: Int,
                        expandedRise: Int, progress: Float, density: Float): Int {
            val edge = if (expandedRise > 0) minOf(panelTop, rowTop.toFloat()) else panelTop
            val gap = bottomGap.coerceAtLeast(0) / 2
            return restingTop - gap + (edge + progress.coerceIn(0f, 1f) * (gap - 3f * density)).roundToInt()
        }

        fun controlBottom(trackBottom: Int, density: Float) = trackBottom - (4f * density).roundToInt()
    }
}

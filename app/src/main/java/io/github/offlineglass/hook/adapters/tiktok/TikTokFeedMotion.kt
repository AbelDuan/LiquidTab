package io.github.offlineglass.hook.adapters.tiktok

import kotlin.math.roundToInt

/** Feed controls follow the painted edge, never the transient translation of a hiding bar. */
internal object TikTokFeedMotion {
    fun trackBottom(restingTop: Int, bottomGap: Int, panelTop: Float, actionTop: Int?,
                    progress: Float, density: Float): Int {
        val edge = if (actionTop != null) minOf(panelTop, actionTop.toFloat()) else panelTop
        val gap = bottomGap.coerceAtLeast(0) / 2
        val shift = progress.coerceIn(0f, 1f) * (gap - 3f * density)
        return restingTop - gap + (edge + shift).roundToInt()
    }

    fun controlBottom(trackBottom: Int, density: Float) = trackBottom - (4f * density).roundToInt()
}

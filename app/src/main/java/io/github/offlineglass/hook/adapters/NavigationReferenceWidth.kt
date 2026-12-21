package io.github.offlineglass.hook.adapters

import android.content.Context
import android.hardware.display.DisplayManager
import kotlin.math.roundToInt

/**
 * Width reference for scaling artwork captured from a native bottom navigation row.
 *
 * JD and Taobao widen their native tab row on the foldable inner screen (phone layout
 * 1168px, tablet layout 2364px). Our glass host keeps a fixed dp width, so dividing the
 * host slot by the live native slot shrinks the captured icons by half on the inner
 * screen. Use the smallest physical display width of the device as the canonical
 * reference instead: both screens then draw the same icon size, while windows narrower
 * than the reference (split/parallel panes) keep their existing proportional shrink.
 */
internal object NavigationReferenceWidth {
    fun px(context: Context, currentWidth: Int): Int {
        if (currentWidth <= 0) return currentWidth
        val manager = context.getSystemService(DisplayManager::class.java) ?: return currentWidth
        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: return currentWidth
        val minimum = (currentWidth * 0.4f).coerceAtLeast(1f)
        var reference = currentWidth
        // When unfolded the outer panel is disabled and default getDisplays()
        // omits it; the "all including disabled" category still exposes the
        // phone-width panel so both screens can use the same icon scale.
        val displays = manager.getDisplays("android.hardware.display.category.ALL_INCLUDING_DISABLED")
        for (display in displays) {
            val physicalWidth = display.mode?.physicalWidth ?: continue
            if (physicalWidth <= 0) continue
            // Ignore small virtual/casting displays; the foldable pair stays within this range.
            if (physicalWidth < minimum) continue
            val widthDp = physicalWidth / density
            if (widthDp > 0f) reference = minOf(reference, (widthDp * density).roundToInt())
        }
        return reference.coerceAtLeast(1)
    }
}

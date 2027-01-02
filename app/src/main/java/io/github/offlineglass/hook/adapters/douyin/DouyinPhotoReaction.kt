package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs

/** The native like presenter switches from Compose to a sibling animation.
 * Its one-pixel positioning frame can be rounded down to zero. Give the frame
 * a real viewport without letting the tall animation measure the footer. */
internal class PhotoReaction private constructor(
    private val row: View,
    private val frame: FrameLayout,
    private val image: ImageView,
    private val original: FrameLayout.LayoutParams,
) {
    val slot = image.layoutParams.width
    private val animationHeight = image.layoutParams.height
    private val viewport = FrameLayout.LayoutParams(original).apply {
        width = slot
        // The footer wraps its children. MATCH_PARENT is measured as AT_MOST
        // on the first pass and would include the full animation in its height.
        height = row.height
    }
    private val clipped = frame.clipChildren
    private val padded = frame.clipToPadding
    private val initialX = row.translationX
    private var appliedRowX = Float.NaN
    private var applied = false
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var nativeX = frame.translationX
    private var nativeY = frame.translationY

    fun attached(footer: ViewGroup) = row.parent === footer && frame.parent === footer &&
        frame.childCount == 1 && image.parent === frame && image.layoutParams.width == slot &&
        image.layoutParams.height == animationHeight &&
        frame.layoutParams === (if (applied) viewport else original)

    fun align() {
        if (!applied || viewport.height != row.height) {
            frame.clipChildren = false
            frame.clipToPadding = false
            viewport.height = row.height
            frame.layoutParams = viewport
            applied = true
        }
        appliedRowX = (slot - row.height) * .5f
        if (row.translationX != appliedRowX) row.translationX = appliedRowX
        if (frame.visibility != View.VISIBLE || image.visibility != View.VISIBLE) return
        // Visibility can change after traversal. Repair that first frame as well.
        if (frame.width != slot || frame.height != row.height ||
            image.width != slot || image.height != animationHeight) {
            frame.measure(View.MeasureSpec.makeMeasureSpec(slot, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(row.height, View.MeasureSpec.EXACTLY))
            frame.layout(frame.left, frame.top, frame.left + slot, frame.top + row.height)
        }
        if (frame.translationX != lastX) nativeX = frame.translationX
        if (frame.translationY != lastY) nativeY = frame.translationY
        lastX = row.x + row.width - 4 * slot - frame.left
        // The native animation is bottom-anchored to the icon, above its count.
        // Preserve the presenter's anchor unless it lies outside the icon band.
        val bottom = frame.top + nativeY + animationHeight - row.y
        lastY = if (bottom in row.height * .48f..row.height * .70f) nativeY
            else row.y + row.height * .60f - animationHeight - frame.top
        if (frame.translationX != lastX) frame.translationX = lastX
        if (frame.translationY != lastY) frame.translationY = lastY
    }

    fun reset() {
        if (!applied) return
        if (row.translationX == appliedRowX) row.translationX = initialX
        if (frame.translationX == lastX) frame.translationX = nativeX
        if (frame.translationY == lastY) frame.translationY = nativeY
        if (frame.layoutParams === viewport) frame.layoutParams = original
        frame.clipChildren = clipped
        frame.clipToPadding = padded
        applied = false
        lastX = Float.NaN
        lastY = Float.NaN
    }

    companion object {
        fun find(footer: ViewGroup, row: View): PhotoReaction? {
            if (row.parent !== footer || footer.childCount !in 2..8 || row.height <= 0) return null
            var match: PhotoReaction? = null
            for (i in 0 until footer.childCount) {
                val holder = footer.getChildAt(i) as? FrameLayout ?: continue
                if (holder === row || holder.childCount != 1 || holder.isClickable) continue
                val p = holder.layoutParams as? FrameLayout.LayoutParams ?: continue
                if (p.width !in 0..2 || p.height !in 0..2) continue
                val icon = holder.getChildAt(0) as? ImageView ?: continue
                val size = icon.layoutParams
                if (icon.isClickable || size.width <= 0 || abs(size.width - row.height) > row.height / 3 ||
                    size.height <= size.width || size.height > 2 * size.width) continue
                if (match != null) {
                    android.util.Log.w("OfflineGlassDouyin", "Ambiguous photo reaction frames")
                    return null
                }
                match = PhotoReaction(row, holder, icon, p)
            }
            return match
        }
    }
}

package io.github.offlineglass.hook.adapters.shortfeed

import kotlin.math.roundToInt

internal object FeedActionGeometry {
    // Compute ownership from the unshifted pager cell, never from the lifted controls.
    // A one-pixel rounding overlap between adjacent cells is harmless, a stack is ambiguous.
    fun owner(firstTop: Int, firstBottom: Int, secondTop: Int, secondBottom: Int, height: Int): Int {
        val first = firstBottom - firstTop
        val second = secondBottom - secondTop
        if (height <= 0 || minOf(firstBottom, secondBottom) > maxOf(firstTop, secondTop) + 1 ||
            first == second || maxOf(first, second) <= height / 2) return -1
        return if (first > second) 0 else 1
    }

    fun lift(expanded: Float, gap: Float, progress: Float): Int =
        ((expanded + gap) * (1f - progress.coerceIn(0f, 1f))).roundToInt()

    fun center(width: Int, height: Int, count: Int, index: Int) =
        width - height * .5f - index * (width - height).toFloat() / (count - 1)

    fun artworkCenter(top: Int, bottom: Int, badgeBottom: Int, height: Int): Float {
        val end = maxOf(bottom, badgeBottom).coerceAtMost(height)
        return if (top in 0 until end) (top + end) * .5f else height * .5f
    }

    fun nativeTouchOffset(center: Float, height: Int, scale: Float) = center - height * .5f / scale

    fun foldedScale(fold: Float) = 1f + .10f * fold.coerceIn(0f, 1f)

    // Independent of the portrait scale. The badge keeps its original size at rest.
    fun followScale(original: Float, fold: Float) = original * (1f + .30f * fold.coerceIn(0f, 1f))

    fun followCenter(height: Int, portraitDiameter: Float) = (height + portraitDiameter) * .5f

    fun portraitDiameter(desired: Float, height: Int, badgeDiameter: Float) =
        minOf(desired, (height - badgeDiameter).coerceAtLeast(1f))

    fun withinBadge(dx: Float, dy: Float, radius: Float) = dx * dx + dy * dy <= radius * radius

    fun captionWidth(pageWidth: Int, inset: Int, wrapperLeft: Int) = pageWidth - inset - wrapperLeft
}

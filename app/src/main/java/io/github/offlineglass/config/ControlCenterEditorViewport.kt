package io.github.offlineglass.config

import kotlin.math.ceil

/** The saved board uses screen coordinates, whereas the plugin supplies a
 * four-span list item inside its own margins. Keep the model in screen units. */
internal class ControlCenterEditorViewport private constructor(
    val scale: Float, val logicalWidth: Int, val start: Int, holderWidth: Int,
) {
    val translationX = (holderWidth - logicalWidth * scale) * .5f
    fun hostX(x: Float) = translationX + (x + start) * scale
    fun hostY(y: Float) = y * scale
    fun boardDistance(delta: Float) = delta / scale
    fun hostHeight(height: Int) = ceil(hostY(height.toFloat())).toInt().coerceAtLeast(1)

    companion object {
        fun fit(board: ControlCenterLayout.Snapshot, holderWidth: Int, gutter: Int, outset: Int): ControlCenterEditorViewport {
            val grid = ControlCenterArrangement.Grid(board, 0)
            val full = grid.fullWidth ?: (board.width - 2 * grid.left).coerceAtLeast(1)
            // Include the external badge and arc, and line up the four column
            // centers with the native grid below whenever the margins allow it.
            val span = maxOf(4f * grid.pitch, full + 2f * gutter, 1f)
            val scale = holderWidth.coerceAtLeast(1) / span
            // Compose centers requiredSize overflow. Give even a full-width
            // card room for both handles before applying the one board transform.
            val start = (outset - (board.width - full) / 2).coerceAtLeast(0)
            return ControlCenterEditorViewport(scale, board.width + 2 * start, start, holderWidth)
        }
    }
}

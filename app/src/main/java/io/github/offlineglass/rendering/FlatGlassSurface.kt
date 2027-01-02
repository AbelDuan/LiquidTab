package io.github.offlineglass.rendering

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Reuses the live contour without creating a sampling layer or optical shader. */
internal object FlatGlassSurface {
    fun draw(canvas: Canvas, path: Path, paint: Paint, color: Int, dark: Boolean,
             density: Float, outlined: Boolean, opacity: Int = 255) {
        paint.color = color or 0xff000000.toInt()
        paint.alpha = opacity
        val previousStyle = paint.style
        paint.style = Paint.Style.FILL
        canvas.drawPath(path, paint)
        if (outlined) outline(canvas, path, paint, dark, density, opacity)
        paint.style = previousStyle
    }

    private const val SEARCH_EDGE_BLACK = 0x28000000
    private fun outlineColor(dark: Boolean) = if (dark) 0x38ffffff else SEARCH_EDGE_BLACK

    /** Black perimeter only. Paint before the material so the native specular
     * pass is untouched. Never add a dark-mode white rim over the highlights. */
    fun searchOutline(canvas: Canvas, width: Int, height: Int, paint: Paint, density: Float) {
        val line = (GlassEdgeHighlight.BLACK_HAIRLINE_STROKE_DP * .5f * density).coerceAtLeast(1f)
        val inset = line * .5f
        val radius = minOf(width, height) * .5f - inset
        if (radius <= 0f) return
        val color = paint.color
        val style = paint.style
        val stroke = paint.strokeWidth
        paint.style = Paint.Style.STROKE
        paint.color = SEARCH_EDGE_BLACK
        paint.strokeWidth = line
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
        paint.strokeWidth = stroke
        paint.style = style
        paint.color = color
    }

    fun outline(canvas: Canvas, path: Path, paint: Paint, dark: Boolean,
                density: Float, opacity: Int = 255) {
        val saved = canvas.save()
        val previousColor = paint.color
        val previousWidth = paint.strokeWidth
        val previousStyle = paint.style
        try {
            canvas.clipPath(path)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = outlineColor(dark)
            paint.alpha = paint.alpha * opacity / 255
            canvas.drawPath(path, paint)
        } finally {
            paint.style = previousStyle
            paint.strokeWidth = previousWidth
            paint.color = previousColor
            canvas.restoreToCount(saved)
        }
    }
}

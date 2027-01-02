package io.github.offlineglass.hook.adapters.mi_gallery

import android.graphics.*
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.*
import kotlin.math.ceil

/** Module-owned vector artwork; the user explicitly prefers direct redraw. */
internal object GalleryRedrawArtwork {
    fun make(control: Control, bounds: Box, density: Float, dark: Boolean): GalleryNativeArtwork {
        val bitmap = Bitmap.createBitmap(ceil(bounds.width()).toInt(), ceil(bounds.height()).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) Color.WHITE else Color.BLACK
            strokeWidth = 2.4f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            style = Paint.Style.STROKE
        }
        canvas.save(); canvas.translate(bitmap.width / 2f, if (isTab(control)) 18 * density else bitmap.height / 2f)
        canvas.scale(density, density)
        paint.strokeWidth = 2.4f
        // Visible native glyph pixels, measured in the full-resolution native
        // screenshot. DisplayList's 28dp bounds include invisible padding.
        when (control) {
            Control.PHOTOS -> canvas.scale(20.93f / 24.4f, 18.67f / 24.4f)
            Control.ALBUMS -> canvas.scale(18.35f / 22.4f, 20.60f / 24.4f)
            Control.SEARCH -> canvas.scale(20.93f / 24.4f, 21.25f / 24.4f)
            Control.FILTER -> canvas.scale(22f / 24.4f, 21f / 18.4f)
            else -> Unit
        }
        when (control) {
            Control.PHOTOS -> {
                canvas.drawRoundRect(-11f, -11f, 11f, 11f, 3f, 3f, paint)
                canvas.drawCircle(-4f, -4f, 2f, paint)
                canvas.drawPath(Path().apply { moveTo(-10f, 7f); lineTo(-2f, -1f); lineTo(3f, 4f); lineTo(7f, 0f); lineTo(11f, 5f) }, paint)
            }
            Control.ALBUMS -> {
                canvas.drawRoundRect(-10f, -11f, 10f, 11f, 3f, 3f, paint)
                canvas.drawPath(Path().apply { moveTo(1f,-7f); lineTo(3f,-2f); lineTo(8f,0f); lineTo(3f,2f); lineTo(1f,7f); lineTo(-1f,2f); lineTo(-6f,0f); lineTo(-1f,-2f); close() }, paint)
            }
            Control.SEARCH -> { canvas.drawCircle(-2f, -2f, 8f, paint); canvas.drawLine(4f, 4f, 12f, 12f, paint) }
            Control.FILTER -> {
                canvas.drawLine(-11f, -5f, 11f, -5f, paint); canvas.drawLine(-11f, 5f, 11f, 5f, paint)
                canvas.drawCircle(3f, -5f, 3f, paint); canvas.drawCircle(-4f, 5f, 3f, paint)
            }
            Control.MORE -> { paint.style = Paint.Style.FILL; for (y in listOf(-8f,0f,8f)) canvas.drawCircle(0f,y,2f,paint) }
        }
        canvas.restore()
        if (isTab(control)) {
            paint.style = Paint.Style.FILL; paint.textSize = 11 * density; paint.textAlign = Paint.Align.CENTER
            canvas.drawText(if (control == Control.PHOTOS) "照片" else "影集", bitmap.width / 2f, bitmap.height - 5 * density, paint)
        }
        return GalleryNativeArtwork(bounds, bitmap)
    }
    private fun isTab(control: Control) = GalleryGestureModel.isTab(control)
}

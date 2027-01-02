package io.github.offlineglass.hook.adapters.pdd

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import android.view.View
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import kotlin.math.min

/** Keep all three layers in the original cell's coordinate system. Neither a selected
 * red icon nor a badge overlapping the icon changes which pixels belong to the caption. */
internal class PddTabArtwork {
    private class Layer(val image: Bitmap, val bounds: Rect)
    private class Item(val icon: Layer, val caption: Layer?, val badge: Layer?, val embeddedIcon: Rect?) {
        val bounds = Rect(icon.bounds).apply { caption?.let { union(it.bounds) } }
        fun recycle() {
            icon.image.recycle()
            caption?.image?.recycle()
            badge?.image?.recycle()
        }
    }

    private val items = arrayOfNulls<Item>(5)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val lightTint = BlendModeColorFilter(Color.rgb(38, 38, 40), BlendMode.SRC_IN)
    private val darkTint = BlendModeColorFilter(Color.rgb(238, 238, 242), BlendMode.SRC_IN)
    private val destination = RectF()
    private var pixels = IntArray(0)
    private var reportedMismatch = false

    fun capture(row: PddTabs) {
        for (index in items.indices) {
            val cell = row.cell(index)
            if (cell.visibility != View.VISIBLE || cell.width <= 0 || cell.height <= 0) continue
            val parts = row.artwork(index)
            if (parts == null) {
                if (!reportedMismatch) {
                    Log.w("LiquidTabPdd", "Missing or ambiguous caption, icon or badge in slot $index")
                    reportedMismatch = true
                }
                continue
            }
            val icon = snapshot(parts.icon) ?: continue
            // A server-supplied image may include its own caption. Only split such
            // images when the native caption is gone, never a composed tab or badge.
            val embedded = if (parts.caption.visibility == View.GONE) {
                embeddedIcon(icon.image, cell.resources.displayMetrics.density)
            } else null
            val caption = snapshot(parts.caption)
            val badge = parts.badge?.let(::snapshot)
            items[index]?.recycle()
            items[index] = Item(icon, caption, badge, embedded)
        }
    }

    private fun snapshot(view: View): Layer? {
        if (view.visibility != View.VISIBLE || view.alpha <= 0f || view.width <= 0 || view.height <= 0) return null
        val raw = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(raw))
        readPixels(raw)
        val bounds = opaqueBounds(raw.width, raw.height)
        if (bounds == null) {
            raw.recycle()
            return null
        }
        val image = Bitmap.createBitmap(raw, bounds.left, bounds.top, bounds.width(), bounds.height())
        if (image !== raw) raw.recycle()
        bounds.offset(view.left, view.top)
        return Layer(image, bounds)
    }

    private fun readPixels(bitmap: Bitmap) {
        val size = bitmap.width * bitmap.height
        if (pixels.size < size) pixels = IntArray(size)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun opaqueBounds(width: Int, height: Int): Rect? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (Color.alpha(pixels[y * width + x]) <= 8) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = y
        }
        return if (right < 0) null else Rect(left, top, right + 1, bottom + 1)
    }

    private fun embeddedIcon(image: Bitmap, density: Float): Rect? {
        readPixels(image)
        val end = PddTabArtworkBands.iconEnd(pixels, image.width, image.height, density)
        return if (end > 0) opaqueBounds(image.width, end) else null
    }

    fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        if (frame.slotCount != items.size || frame.width <= 0 || frame.height <= 0) return
        val tint = if (frame.darkGlass) darkTint else lightTint
        frame.enabledIndices.forEachIndexed { visualIndex, index ->
            val item = items[index] ?: return@forEachIndexed
            val bounds = item.bounds
            val scale = min(frame.slotWidth * .86f / bounds.width(), 49f * frame.density / bounds.height()) *
                frame.iconScale * .80f * frame.extraScale
            val crop = item.embeddedIcon.takeIf { frame.iconOnly }
            val anchor = if (frame.iconOnly) item.icon.bounds else bounds
            val cx = crop?.let { anchor.left + it.exactCenterX() } ?: anchor.exactCenterX()
            val cy = crop?.let { anchor.top + it.exactCenterY() } ?: anchor.exactCenterY()
            val x = 4f * frame.density + (visualIndex + .5f) * frame.slotWidth - cx * scale
            val y = frame.height * .5f - cy * scale
            paint.colorFilter = if (index == frame.selectedIndex) null else tint
            paint.alpha = if (index == frame.selectedIndex) 255 else 248
            drawLayer(canvas, item.icon, x, y, scale, crop)
            if (!frame.iconOnly) item.caption?.let { drawLayer(canvas, it, x, y, scale) }
            paint.colorFilter = null
            paint.alpha = 255
            item.badge?.let {
                val badgeY = maxOf(y, frame.badgeTopLimit - it.bounds.top * scale)
                drawLayer(canvas, it, x, badgeY, scale)
            }
        }
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, x: Float, y: Float, scale: Float, crop: Rect? = null) {
        val left = x + (layer.bounds.left + (crop?.left ?: 0)) * scale
        val top = y + (layer.bounds.top + (crop?.top ?: 0)) * scale
        destination.set(left, top, left + (crop?.width() ?: layer.image.width) * scale,
            top + (crop?.height() ?: layer.image.height) * scale)
        canvas.drawBitmap(layer.image, crop, destination, paint)
    }

    fun clear() {
        items.forEach { it?.recycle() }
        items.fill(null)
        pixels = IntArray(0)
    }
}

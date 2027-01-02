package io.github.offlineglass.hook.adapters.mi_settings

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Outline
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.offlineglass.hook.adapters.mi_settings.SettingsCardLayout.Edge
import io.github.offlineglass.hook.adapters.setGlasmioContour
import kotlin.math.roundToInt

internal class CardColors(val dark: Boolean) {
    private val colors = defaultGlassColors(dark)
    val page = colors.groupedBackground.toArgb()
    val surface = colors.elevatedBackground.toArgb()
    val divider = colors.separator.toArgb()
}

/** Own only the background and layout metrics we actually change. */
internal class SettingsRow(private val view: View, private val spacer: Boolean) {
    private val background = view.background
    private val relative = view.isPaddingRelative
    private val left = if (relative) view.paddingStart else view.paddingLeft
    private val right = if (relative) view.paddingEnd else view.paddingRight
    private val top = view.paddingTop
    private val bottom = view.paddingBottom
    private val minimum = view.minimumHeight
    private val height = view.layoutParams.height
    private var appliedHeight = height
    private var appliedMin = minimum
    private var appliedLeft = -1
    private var appliedRight = -1
    private val layer = RowSurface(background)
    private val titleRect = Rect()
    private val imageRect = RectF()
    private var nativeOutline = view.outlineProvider
    private var nativeClip = view.clipToOutline
    private val outline = object : ViewOutlineProvider() {
        private val size = Rect()
        override fun getOutline(v: View, result: Outline) {
            if (v.width <= 0 || v.height <= 0) return result.setEmpty()
            // Changing Drawable.bounds here synchronously rebuilds this same
            // outline on HyperOS. Only update our private geometry.
            size.set(0, 0, v.width, v.height)
            layer.describe(size, result)
        }
    }

    fun current() = view.background === layer && (spacer || (view.outlineProvider === outline &&
        view.clipToOutline && view.paddingLeft == appliedLeft && view.paddingRight == appliedRight))

    fun matches(row: View, isSpacer: Boolean) = row.background === layer && isSpacer == spacer
    fun originalFor(row: View): Drawable? = if (row.background === layer) background else row.background

    fun bind(group: ViewGroup, row: View, title: TextView?, arrow: ImageView?, summary: Boolean, edge: Edge,
             palette: CardColors, density: Float) {
        val margin = (IosPageHorizontalPadding.value * density).roundToInt()
        val start = SettingsCardLayout.inset(margin, row.left + if (row === view) 0 else view.left)
        val end = SettingsCardLayout.inset(margin, group.width - row.right +
            if (row === view) 0 else row.width - view.right)
        val padding = (SettingsCardLayout.PADDING * density).roundToInt()
        val gap = (SettingsCardLayout.GROUP_GAP * density).roundToInt()
        val min = if (spacer) gap else ((if (summary) SettingsCardLayout.TWO_LINES
            else SettingsCardLayout.SINGLE_LINE) * density).roundToInt()
        val rtl = view.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val indent = if (title != null && view is ViewGroup && title.isLaidOut) {
            title.getDrawingRect(titleRect)
            view.offsetDescendantRectToMyCoords(title, titleRect)
            if (rtl) titleRect.right else titleRect.left
        } else if (rtl) view.width - end - padding else start + padding
        val tail = if (arrow != null && arrow.isLaidOut && view is ViewGroup && arrow.drawable != null) {
            arrow.getDrawingRect(titleRect)
            view.offsetDescendantRectToMyCoords(arrow, titleRect)
            imageRect.set(arrow.drawable.bounds)
            arrow.imageMatrix.mapRect(imageRect)
            imageRect.offset((titleRect.left + arrow.paddingLeft).toFloat(), (titleRect.top + arrow.paddingTop).toFloat())
            SettingsCardLayout.arrowTip(imageRect.left, imageRect.right, imageRect.height(), rtl).roundToInt()
        } else if (rtl) start + padding else view.width - end - padding
        val changed = layer.configure(palette, start, end, indent, tail, rtl, edge, density, spacer)
        if (view.background !== layer) view.background = layer
        if (!spacer) {
            if (view.outlineProvider !== outline) {
                nativeOutline = view.outlineProvider
                nativeClip = view.clipToOutline
                view.outlineProvider = outline
            }
            if (!view.clipToOutline) view.clipToOutline = true
            if (changed) view.invalidateOutline()
            appliedLeft = start + padding
            appliedRight = end + padding
            if (view.paddingLeft != start + padding || view.paddingRight != end + padding ||
                view.paddingTop != top || view.paddingBottom != bottom) {
                view.setPadding(start + padding, top, end + padding, bottom)
            }
        }
        // Only the minimum changes on content rows. Keep longer translations,
        // multi-line summaries and increased font scales measurable by MIUIX.
        appliedMin = min
        if (view.minimumHeight != min) view.minimumHeight = min
        if (spacer || height > 0) {
            appliedHeight = if (spacer) gap else ViewGroup.LayoutParams.WRAP_CONTENT
            if (view.layoutParams.height != appliedHeight) {
                view.layoutParams = view.layoutParams.apply { height = appliedHeight }
            }
        }
    }

    fun restore() {
        if (view.outlineProvider === outline) {
            view.outlineProvider = nativeOutline
            view.clipToOutline = nativeClip
        }
        // MIUIX can replace the background before recycling and keep our insets.
        // Check the ownership of each property before restoring the old values.
        val ownBackground = view.background === layer
        val ownPadding = !spacer && view.paddingLeft == appliedLeft && view.paddingRight == appliedRight &&
            view.paddingTop == top && view.paddingBottom == bottom
        val rebound = if (ownBackground && !ownPadding && !spacer)
            Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom) else null
        if (ownBackground) view.background = background
        if (ownPadding || (spacer && ownBackground)) {
            if (relative) view.setPaddingRelative(left, top, right, bottom)
            else view.setPadding(left, top, right, bottom)
        } else if (rebound != null) {
            view.setPadding(rebound.left, rebound.top, rebound.right, rebound.bottom)
        }
        if (view.minimumHeight == appliedMin && view.minimumHeight != minimum) view.minimumHeight = minimum
        val params = view.layoutParams
        if (params != null && params.height == appliedHeight && params.height != height) {
            params.height = height
            view.layoutParams = params
        }
    }
}

/** One group silhouette, clipped to this recycled row. MIUIX retains the actual
 * children, foreground feedback, accessibility, gestures and click handlers. */
private class RowSurface(private val original: Drawable?) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private val slice = Path()
    private val shapeBounds = Rect()
    private val rect = RectF()
    private var colors: CardColors? = null
    private var left = 0
    private var right = 0
    private var indent = 0
    private var tail = 0
    private var rtl = false
    private var edge = Edge.SINGLE
    private var density = 0f
    private var gap = false
    private var dirty = true
    private var highlighted = false

    fun configure(palette: CardColors, start: Int, end: Int, text: Int, limit: Int,
                  reversed: Boolean, position: Edge, scale: Float, blank: Boolean): Boolean {
        if (colors === palette && left == start && right == end && indent == text && tail == limit &&
            rtl == reversed && edge == position && density == scale && gap == blank) return false
        colors = palette
        left = start
        right = end
        indent = text
        tail = limit
        rtl = reversed
        edge = position
        density = scale
        gap = blank
        dirty = true
        invalidateSelf()
        return true
    }

    private fun shape(b: Rect) {
        if (!dirty && shapeBounds == b) return
        shapeBounds.set(b)
        val radius = SettingsCardLayout.RADIUS * density
        val continuation = radius * 2f
        rect.set(b.left + left.toFloat(), b.top - if (edge.first) 0f else continuation,
            b.right - right.toFloat(), b.bottom + if (edge.last) 0f else continuation)
        path.setGlasmioContour(rect, radius)
        slice.rewind()
        slice.addRect(RectF(b), Path.Direction.CW)
        clip.op(path, slice, Path.Op.INTERSECT)
        dirty = false
    }

    fun describe(size: Rect, outline: Outline) {
        shape(size)
        if (clip.isEmpty) outline.setEmpty() else outline.setPath(clip)
    }

    override fun onBoundsChange(bounds: Rect) { dirty = true }
    override fun getPadding(padding: Rect): Boolean = original?.getPadding(padding) ?: super.getPadding(padding)
    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        // Window focus changes reach every row on app transitions. Only
        // pressing or focusing the row itself affects the painted overlay.
        val next = android.R.attr.state_pressed in state || android.R.attr.state_focused in state
        if (next == highlighted) return false
        highlighted = next
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val palette = colors ?: return
        val b = bounds
        if (b.isEmpty) return
        val checkpoint = canvas.save()
        try {
            canvas.clipRect(b)
            paint.color = palette.page
            canvas.drawRect(b, paint)
            if (gap) return
            shape(b)
            paint.color = palette.surface
            canvas.drawPath(path, paint)
            if (!edge.first && indent > rect.left && indent < rect.right) {
                paint.color = palette.divider
                val from = if (rtl) tail.toFloat() else indent.toFloat()
                val to = if (rtl) indent.toFloat() else tail.toFloat()
                if (from >= rect.left && to <= rect.right && to > from)
                    canvas.drawRect(from, b.top.toFloat(), to, b.top + density, paint)
            }
            if (highlighted) {
                paint.color = if (palette.dark) 0x1CFFFFFF else 0x12000000
                canvas.drawPath(path, paint)
            }
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Drawable")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

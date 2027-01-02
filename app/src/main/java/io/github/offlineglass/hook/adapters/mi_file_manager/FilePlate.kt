package io.github.offlineglass.hook.adapters.mi_file_manager

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch.resourceEntryName
import io.github.offlineglass.hook.adapters.mi_navigation.onlyChild
import io.github.offlineglass.hook.adapters.mi_navigation.ready
import io.github.offlineglass.hook.glasmio.GlasmioControls
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene

/** A sibling of the page, never sampled into its own glass. In selection mode
 * this layer has no touch or accessibility targets. MIUIX keeps both. */
internal open class FilePlate(
    val page: FileWindow, val target: View, private val artwork: List<View> = emptyList(),
) : FrameLayout(page.content.context), AdapterOwnedOverlay {
    private val controls = GlasmioControls()
    private val shape = ContinuousRoundedRectangle(50)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val position = IntArray(2)
    private var originalAlpha = target.alpha
    private var dark = false
    private var last = page.host.config
    private var dx = 0f
    private var dy = 0f
    private var revision = 0L
    private var ink = 0
    private var masked = false

    init {
        setWillNotDraw(false)
        if (artwork.isNotEmpty()) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun sync() {
        val content = page.content
        val w = target.width
        val h = target.height
        if (parent == null) content.addView(this, LayoutParams(w, h))
        if (layoutParams.width != w || layoutParams.height != h) layoutParams = LayoutParams(w, h)
        if (width != w || height != h || isLayoutRequested) {
            measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            layout(0, 0, w, h)
        }
        target.getLocationInWindow(position)
        val left = position[0]
        val top = position[1]
        content.getLocationInWindow(position)
        val offsetX = (left - position[0]).toFloat()
        val offsetY = (top - position[1]).toFloat()
        if (x != offsetX) x = offsetX
        if (y != offsetY) y = offsetY
        val sourceParent = page.pager.parent as? View ?: return
        sourceParent.getLocationInWindow(position)
        val x0 = (position[0] - sourceParent.scrollX - left).toFloat()
        val y0 = (position[1] - sourceParent.scrollY - top).toFloat()
        val night = page.host.isDarkGlass()
        if (target.alpha > 0f) originalAlpha = target.alpha
        // An alpha-zero native item may remain dirty indefinitely. Track just
        // its visible content so it cannot drive a permanent rendering loop.
        var signature = 1
        for (i in artwork.indices) {
            val v = artwork[i]
            signature = 31 * signature + v.visibility + (if (v.isPressed) 3 else 0) +
                (if (v.isEnabled) 16 else 0) + v.left + v.top
            signature = 31 * signature + when (v) {
                is ImageView -> System.identityHashCode(v.drawable) + v.drawableState.contentHashCode()
                is TextView -> v.text.hashCode() + v.currentTextColor
                else -> 0
            }
        }
        if (!masked || ink != signature || last !== page.host.config || dark != night ||
            page.pager.isDirty || x0 != dx || y0 != dy) {
            ink = signature
            dark = night
            last = page.host.config
            dx = x0
            dy = y0
            revision++
            invalidate()
        }
        masked = true
        if (target.alpha != 0f) target.alpha = 0f
    }

    override fun onDraw(canvas: Canvas) {
        val node = SurfaceSafeScene.retained(page.pager)
        val rendered = node != null && runCatching {
            controls.draw(this, canvas, last, dark, node, dx, dy, width, height,
                signature = revision, contour = shape)
        }.getOrDefault(false)
        if (!rendered) {
            paint.color = if (dark) 0xe6333336.toInt() else 0xe6f4f4f7.toInt()
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
        }
        for (v in artwork) {
            if (!v.ready() || !v.isShown) continue
            val saved = canvas.save()
            try {
                if (v === target) {
                    val image = (v as? ImageView)?.drawable
                    if (image == null || image.bounds.isEmpty) v.draw(canvas) else {
                        canvas.translate(v.paddingLeft.toFloat(), v.paddingTop.toFloat())
                        canvas.concat(v.imageMatrix)
                        image.draw(canvas)
                    }
                } else {
                    val cell = v.parent as? View ?: continue
                    canvas.translate(cell.x + v.x, cell.y + v.y)
                    v.draw(canvas)
                }
            } finally { canvas.restoreToCount(saved) }
        }
    }

    open fun release() {
        if (masked && target.alpha == 0f) target.alpha = originalAlpha
        masked = false
        (parent as? ViewGroup)?.removeView(this)
    }
    override fun onDetachedFromWindow() { controls.release(); super.onDetachedFromWindow() }
}

internal class FileSelection(private val page: FileWindow) {
    private var top: List<FilePlate> = emptyList()
    private var bottom: FilePlate? = null
    private var cells: List<ViewGroup> = emptyList()

    fun update(contextBar: ViewGroup, split: ViewGroup?) {
        val left = contextBar.findViewById<ImageView>(android.R.id.button1)
        val right = contextBar.findViewById<ImageView>(android.R.id.button2)
        val valid = left != null && right != null && left.parent === right.parent &&
            left.isClickable && right.isClickable && left.ready() && right.ready()
        if (!valid || top.firstOrNull()?.target !== left || top.lastOrNull()?.target !== right) {
            top.forEach { it.release() }
            top = if (valid) listOfNotNull(left, right).map { FilePlate(page, it, listOf(it)) } else emptyList()
        }
        top.forEach { it.sync() }

        // A second zero-width menu may exist during entry. Never map buttons by
        // their position or forward a synthetic tap to a destructive action.
        val row = split?.takeIf { it.isShown && it.ready() }?.onlyChild<ViewGroup> {
            it.ready() && it.childCount in 2..7
        }
        if (row == null || row !== bottom?.target || cells.size != row.childCount ||
            cells.indices.any { row.getChildAt(it) !== cells[it] }) {
            bottom?.release()
            bottom = null
            cells = emptyList()
            if (row == null) return
            val views = ArrayList<View>(2 * row.childCount)
            val controls = ArrayList<ViewGroup>(row.childCount)
            for (i in 0 until row.childCount) {
                val cell = row.getChildAt(i) as? ViewGroup ?: return
                if (cell.visibility == View.GONE) { controls += cell; continue }
                if (!cell.ready() || !cell.isClickable) return
                val icon = cell.onlyChild<ImageView> { resourceEntryName(it) == "action_menu_item_child_icon" } ?: return
                val title = cell.onlyChild<TextView> { resourceEntryName(it) == "action_menu_item_child_text" } ?: return
                if (icon.drawable == null && title.text.isNullOrBlank()) return
                controls += cell
                views += icon
                views += title
            }
            if (views.isEmpty()) return
            cells = controls
            bottom = FilePlate(page, row, views)
        }
        bottom?.sync()
    }

    fun release() {
        top.forEach { it.release() }
        top = emptyList()
        bottom?.release()
        bottom = null
        cells = emptyList()
    }
}

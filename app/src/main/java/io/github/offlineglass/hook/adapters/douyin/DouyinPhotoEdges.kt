package io.github.offlineglass.hook.adapters.douyin

import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.widget.LinearLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.glasmio.EdgeBlurBackdrop

/** Sibling of the article, below the raised header and the composer. Never replay
 * a parent containing the glass or let the edge bands consume scrolling space. */
internal class DouyinPhotoEdges(private val b: PhotoBinding) : View(b.page.context), AdapterOwnedOverlay {
    private val upper = EdgeBlurBackdrop()
    private val lower = EdgeBlurBackdrop(bottomEdge = true)
    private val status = Rect()
    private val navigation = Rect()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setForceDarkAllowed(false)
    }

    fun sync(config: GlassConfig, statusHeight: Int, keyboardVisible: Boolean) {
        val body = b.body
        val height = body.height
        val band = statusHeight.coerceIn(0, height / 2)
        val top = if (config.topGradientBlurEnabled) band else 0
        val bottom = if (config.bottomGradientBlurEnabled && !keyboardVisible) band else 0
        if (top + bottom == 0 || body.width == 0) return close()

        // Cancel our exact measured height in the native linear column.
        val params = layoutParams as? LinearLayout.LayoutParams
        if (parent == null || params?.height != height) {
            val lp = LinearLayout.LayoutParams(-1, height).apply { topMargin = -height }
            if (parent == null) b.column.addView(this, b.column.indexOfChild(body) + 1, lp)
            else layoutParams = lp
        }
        val dy = body.y - this.top
        if (translationY != dy) translationY = dy
        if (z != body.z) z = body.z
        var dirty = status.height() != top || navigation.height() != bottom ||
            status.right != body.width || navigation.bottom != height
        if (dirty) {
            status.set(0, 0, body.width, top)
            navigation.set(0, height - bottom, body.width, height)
        }
        if (if (top > 0) upper.sync(this, body) else upper.clear()) dirty = true
        if (if (bottom > 0) lower.sync(this, body) else lower.clear()) dirty = true
        if (dirty) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!status.isEmpty) upper.draw(canvas, this, status)
        if (!navigation.isEmpty) lower.draw(canvas, this, navigation)
    }

    fun close() {
        upper.clear()
        lower.clear()
        if (parent === b.column) b.column.removeView(this)
    }
}

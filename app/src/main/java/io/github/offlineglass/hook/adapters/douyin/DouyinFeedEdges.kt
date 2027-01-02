package io.github.offlineglass.hook.adapters.douyin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.glasmio.EdgeBlurBackdrop
import io.github.offlineglass.hook.glasmio.edgeInsertionIndex
import io.github.offlineglass.hook.glasmio.statusStripOverlap

/** Screen-space strips below both glass controls, outside the moving native caption layer. */
internal class DouyinFeedEdges {
    private val bounds = Rect()
    private val shades = DouyinFeedShades()
    private var layer: Layer? = null

    fun update(host: GlassHostLayout, feed: Boolean, covered: Boolean) {
        if (!feed) return clear()
        if (covered || !host.isShown || host.alpha <= 0f || !host.barVisibilityTarget) {
            layer?.hide()
            return
        }
        val parent = host.parent as? FrameLayout ?: return clear()
        val pager = DouyinFeedViewport.actionPager(host.rootView, bounds) ?: return clear()
        val hostIndex = parent.indexOfChild(host)
        if (hostIndex < 0) return clear()
        shades.sync(pager)
        if (!host.config.topGradientBlurEnabled && !host.config.bottomGradientBlurEnabled) return detachLayer()
        val strip = layer ?: Layer(host.context).also { layer = it }
        val current = parent.indexOfChild(strip)
        val index = edgeInsertionIndex(hostIndex, current, {
            val child = parent.getChildAt(it)
            child is GlassHostLayout || child is AdapterOwnedOverlay || child === host.opticalSurfaceViewForAdapter
        }, { parent.getChildAt(it) is Layer })
        if (current != index) {
            (strip.parent as? ViewGroup)?.removeView(strip)
            parent.addView(strip, index, FrameLayout.LayoutParams(-1, -1))
        }
        strip.sync(host, pager)
    }

    fun clear() {
        shades.clear()
        detachLayer()
    }

    private fun detachLayer() {
        val strip = layer ?: return
        strip.hide()
        (strip.parent as? ViewGroup)?.removeView(strip)
        layer = null
    }

    private class Band(top: Boolean) {
        private val area = Rect()
        private val blur = EdgeBlurBackdrop(bottomEdge = !top)

        fun sync(owner: View, pager: ViewGroup, start: Int, end: Int, enabled: Boolean) {
            if (!enabled || start >= end) {
                if (!area.isEmpty) {
                    clear()
                    owner.invalidate()
                }
                return
            }
            val changed = area.top != start || area.bottom != end || area.right != owner.width
            area.set(0, start, owner.width, end)
            if (blur.sync(owner, pager) || changed) owner.invalidate()
        }

        fun draw(canvas: Canvas, owner: View) {
            if (!area.isEmpty) blur.draw(canvas, owner, area)
        }

        fun clear() {
            area.setEmpty()
            blur.clear()
        }
    }

    private class Layer(context: Context) : View(context), AdapterOwnedOverlay {
        private val upper = Band(true)
        private val lower = Band(false)
        private val position = IntArray(2)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setForceDarkAllowed(false)
        }

        fun sync(host: GlassHostLayout, pager: ViewGroup) {
            val insets = rootWindowInsets ?: return hide()
            if (width <= 0 || height <= 0 || insets.isVisible(WindowInsets.Type.ime())) return hide()
            getLocationInWindow(position)
            val status = insets.getInsets(WindowInsets.Type.statusBars()).top.coerceIn(0, height / 2)
            if (status == 0) return hide()
            val top = statusStripOverlap(status, position[1])
            val bottom = statusStripOverlap(status, rootView.height - position[1] - height)
            if (visibility != VISIBLE) visibility = VISIBLE
            if (alpha != host.alpha) alpha = host.alpha
            upper.sync(this, pager, 0, top, host.config.topGradientBlurEnabled)
            lower.sync(this, pager, height - bottom, height, host.config.bottomGradientBlurEnabled)
        }

        fun hide() {
            if (visibility != INVISIBLE) visibility = INVISIBLE
            upper.clear()
            lower.clear()
        }

        override fun onDraw(canvas: Canvas) {
            upper.draw(canvas, this)
            lower.draw(canvas, this)
        }

        override fun onDetachedFromWindow() {
            upper.clear()
            lower.clear()
            super.onDetachedFromWindow()
        }
    }
}

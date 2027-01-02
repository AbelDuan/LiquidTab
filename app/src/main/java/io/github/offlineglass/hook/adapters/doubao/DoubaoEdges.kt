package io.github.offlineglass.hook.adapters.doubao

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.home_glass.HomeEdgeColorGradient
import io.github.offlineglass.hook.glasmio.EdgeBlurBackdrop

/** Above messages, below the native toolbar and composer. The list never samples its overlay. */
internal class DoubaoEdges(private val v: ChatViews) : Drawable() {
    private val owner = v.messages
    private val decor = v.root.rootView as? ViewGroup
    private val bars = mutableMapOf<View, Float>()
    private val top = Rect()
    private val bottom = Rect()
    private val upper = EdgeBlurBackdrop()
    private val lower = EdgeBlurBackdrop(bottomEdge = true)
    private val tint = HomeEdgeColorGradient(top = true, topAlpha = 199)
    private var night = false
    private var blurTop = false
    private var blurBottom = false
    private var mounted = false

    fun sync(config: GlassConfig, dark: Boolean, status: Int) {
        // Leave system icons, gesture handle, insets and system-bar policy intact.
        decor?.let {
            for (i in 0 until it.childCount) {
                val child = it.getChildAt(i)
                if (child.id != android.R.id.statusBarBackground &&
                    child.id != android.R.id.navigationBarBackground) continue
                if (child.alpha != 0f) {
                    bars[child] = child.alpha
                    child.alpha = 0f
                }
            }
        }
        val w = owner.width
        val h = owner.height
        val band = status.coerceIn(0, h / 2)
        var changed = bounds.width() != w || bounds.height() != h || top.height() != band ||
            night != dark || blurTop != config.topGradientBlurEnabled ||
            blurBottom != config.bottomGradientBlurEnabled
        if (changed) {
            setBounds(0, 0, w, h)
            top.set(0, 0, w, band)
            bottom.set(0, h - band, w, h)
            tint.bounds = top
            night = dark
            tint.setDark(dark)
            blurTop = config.topGradientBlurEnabled
            blurBottom = config.bottomGradientBlurEnabled
        }
        if (if (blurTop) upper.sync(owner, v.list) else upper.clear()) changed = true
        if (if (blurBottom) lower.sync(owner, v.list) else lower.clear()) changed = true
        if (!mounted) {
            owner.overlay.add(this)
            mounted = true
        }
        if (changed) invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (top.isEmpty) return
        if (blurTop) upper.draw(canvas, owner, top) else tint.draw(canvas)
        if (blurBottom) lower.draw(canvas, owner, bottom) else {
            val checkpoint = canvas.save()
            canvas.translate(0f, bottom.bottom.toFloat())
            canvas.scale(1f, -1f)
            tint.draw(canvas)
            canvas.restoreToCount(checkpoint)
        }
    }

    fun release() {
        if (mounted) owner.overlay.remove(this)
        upper.clear()
        lower.clear()
        for ((bar, alpha) in bars) if (bar.alpha == 0f) bar.alpha = alpha
        bars.clear()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

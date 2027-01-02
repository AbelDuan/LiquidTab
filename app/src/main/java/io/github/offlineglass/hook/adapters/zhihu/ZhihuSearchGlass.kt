@file:Suppress("DEPRECATION")

package io.github.offlineglass.hook.adapters.zhihu

import android.animation.ValueAnimator
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.glasmio.GlasmioControls
import io.github.offlineglass.hook.glasmio.GlasmioLiveSource
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene
import io.github.offlineglass.hook.glasmio.edgeGradientEffect

/** Only the scrolling branch is recorded. A row containing a consumer must never
 * become its own source, even during a fragment or React tree replacement. */
internal class ZhihuSearchScene(val content: ViewGroup) {
    val live = GlasmioLiveSource(content)
    val node = RenderNode("Zhihu search content")
    val gradient = RenderNode("Zhihu search status")
    var serial = 0L
        private set
    private val location = IntArray(2)
    private var revision = -1L
    private var x = Int.MIN_VALUE
    private var y = Int.MIN_VALUE
    private var night = false
    private var blur = false
    private var effectDensity = 0f
    private var effectReady = false
    private val statusTint = Paint()
    private var retained: RenderNode? = null
    private val edge = StatusLayer()
    var surfaces = 0
    private set
    private val rows = mutableSetOf<ZhihuSearchGlass>()
    fun rendered(row: ZhihuSearchGlass, count: Int) {
        if (rows.size < 2 && rows.add(row)) surfaces += count
    }
    // An ordinary non-interactive sibling of the fragment host keeps the
    // status material outside React's clip and outside the sampled subtree.
    private inner class StatusLayer : View(content.context), AdapterOwnedOverlay {
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }
        override fun onDraw(canvas: Canvas) {
            if (content.isShown && canvas.isHardwareAccelerated && gradient.hasDisplayList())
                canvas.drawRenderNode(gradient)
        }
        override fun toString() = super.toString() +
            " source=${node.hasDisplayList()} revision=$serial surfaces=$surfaces"
    }

    fun prepare(width: Int, height: Int, status: Int, dark: Boolean, progressive: Boolean): Boolean {
        if (!content.isShown || width <= 0 || height <= 0 || !SurfaceSafeScene.canReplay()) return false
        val parent = content.parent as? View ?: return false
        val source = SurfaceSafeScene.retained(content) ?: return false
        // The retained node already includes the child's bounds and matrix.
        parent.getLocationInWindow(location)
        val left = location[0] - parent.scrollX
        val top = location[1] - parent.scrollY
        val changes = SurfaceSafeScene.revision()
        val density = content.resources.displayMetrics.density
        val gradientChanged = !gradient.hasDisplayList() || gradient.width != width || gradient.height != status
        val effectChanged = gradientChanged || blur != progressive || (progressive && density != effectDensity)
        if (retained === source && night == dark && blur == progressive && revision == changes &&
            node.width == width && node.height == height && gradient.height == status &&
            (status <= 0 || !effectChanged) && x == left && y == top && node.hasDisplayList()) return false
        val color = if (dark) 0xff17181a.toInt() else Color.WHITE
        node.setPosition(0, 0, width, height)
        val canvas = node.beginRecording()
        try {
            canvas.drawColor(color)
            canvas.translate(left.toFloat(), top.toFloat())
            SurfaceSafeScene.draw(canvas, content, source, SurfaceSafeScene.paths(content))
        } finally { node.endRecording() }
        gradient.setPosition(0, 0, width, status)
        if (status > 0) {
            // The live content changes on scroll. The gradient program and
            // tint only depend on the strip geometry, density and theme.
            if (effectChanged || !effectReady) {
                val effect = if (progressive) content.edgeGradientEffect(width, status) else null
                gradient.setRenderEffect(effect)
                effectDensity = density
                effectReady = !progressive || effect != null
            }
            if (gradientChanged || night != dark || statusTint.shader == null) {
                statusTint.shader = LinearGradient(0f, 0f, 0f, status.toFloat(),
                    (color and 0xffffff) or 0x99000000.toInt(), color and 0xffffff, Shader.TileMode.CLAMP)
            }
            val layer = gradient.beginRecording()
            try {
                layer.drawRenderNode(node)
                layer.drawRect(0f, 0f, width.toFloat(), status.toFloat(), statusTint)
            } finally { gradient.endRecording() }
            if (edge.parent == null) {
                val host = content.rootView.findViewById<View>(android.R.id.content) as? FrameLayout
                host?.addView(edge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, status))
            } else if (edge.layoutParams.height != status) {
                edge.layoutParams.height = status
                edge.requestLayout()
            }
            edge.invalidate()
        } else {
            (edge.parent as? ViewGroup)?.removeView(edge)
            gradient.discardDisplayList()
        }
        retained = source
        revision = changes
        night = dark
        blur = progressive
        x = left
        y = top
        serial++
        return true
    }

    fun release() {
        (edge.parent as? ViewGroup)?.removeView(edge)
        rows.clear()
        live.release()
        retained = null
        node.discardDisplayList()
        gradient.discardDisplayList()
    }
}

/** A native background, never a touch target. Its coordinates and the gesture
 * coordinates both use the same window origin, including multi-window offsets. */
internal class ZhihuSearchGlass(
    val view: View,
    private val style: ZhihuSearchStyle,
    private val project: Boolean = false,
) : Drawable() {
    private val original = view.background
    private val glass = GlasmioControls()
    private val boxes = arrayOf(RectF(), RectF())
    private val single = arrayOf(boxes[0])
    private val xy = IntArray(2)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pressed = 0
    private var progress = 0f
    private var motion: ValueAnimator? = null
    private var foreground: List<View> = emptyList()
    private val contact = RectF()
    private val animated = arrayOf(RectF(), RectF())
    private val animatedSingle = arrayOf(animated[0])

    fun update(first: RectF, second: RectF? = null) {
        if (first.isEmpty) return
        // ReactViewGroup rejects setBackground(). Its inherited Drawable setter
        // also leaves React's own styling object and border state intact.
        if (view.background !== this) view.setBackgroundDrawable(this)
        if (boxes[0] == first && (if (second != null) boxes[1] == second else boxes[1].isEmpty)) return
        boxes[0].set(first)
        if (second == null) boxes[1].setEmpty() else boxes[1].set(second)
        invalidateSelf()
    }

    fun down(x: Float, y: Float, artwork: (Int) -> List<View>): Boolean {
        if (!view.isShown || view.background !== this) return false
        view.getLocationInWindow(xy)
        val u = x - xy[0]
        val v = y - xy[1]
        val i = boxes.indexOfFirst { it.contains(u, v) }
        if (i < 0) return false
        reset()
        pressed = i
        contact.set(boxes[i])
        foreground = artwork(i).filter { it.isShown && it.scaleX == 1f && it.scaleY == 1f }
        glow.shader = RadialGradient(u, v, maxOf(contact.height(), contact.width() * .65f),
            0x66ffffff, 0x00ffffff, Shader.TileMode.CLAMP)
        animate(true)
        return true
    }

    fun up() = animate(false)

    private fun animate(hold: Boolean) {
        motion?.cancel()
        motion = ValueAnimator.ofFloat(progress, if (hold) 1f else 0f).apply {
            duration = if (hold) 100L else 260L
            interpolator = if (hold) DecelerateInterpolator() else OvershootInterpolator(1.1f)
            addUpdateListener { applyProgress(it.animatedValue as Float) }
            start()
        }
    }

    private fun scale() = 1f + progress * if (contact.width() <= contact.height() * 1.1f) .08f else .028f

    // The foreground and glass must use the same animated end cap, even
    // though React scales its query around a different pivot.
    fun currentBounds(index: Int, out: RectF) {
        out.set(boxes[index])
        if (progress != 0f && pressed == index) {
            val amount = (1f - scale()) * .5f
            out.inset(out.width() * amount, out.height() * amount)
        }
    }

    private fun applyProgress(value: Float) {
        progress = value
        for (v in foreground) {
            v.scaleX = scale()
            v.scaleY = scale()
        }
        invalidateSelf()
    }

    fun reset() {
        motion?.cancel()
        motion = null
        applyProgress(0f)
        foreground = emptyList()
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || boxes[0].isEmpty) return
        val scene = style.scene?.takeIf { it.node.hasDisplayList() && canvas.isHardwareAccelerated }
        view.getLocationInWindow(xy)
        val dx = -xy[0].toFloat()
        val dy = -xy[1].toFloat()
        if (project && scene != null) {
            // Continue the actual list through the header without changing the
            // React scroll range, its responder rectangles or its Yoga layout.
            val save = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(dx, dy)
            canvas.drawRenderNode(scene.node)
            canvas.restoreToCount(save)
        }
        val shapes = if (progress == 0f) {
            if (boxes[1].isEmpty) single else boxes
        } else {
            for (i in boxes.indices) currentBounds(i, animated[i])
            if (boxes[1].isEmpty) animatedSingle else animated
        }
        val rendered = glass.draw(view, canvas, style.config, style.dark, scene?.node, dx, dy,
            bounds.width(), bounds.height(), shapes, signature = scene?.serial ?: 0L, liveSource = scene?.live)
        if (rendered) scene?.rendered(this, shapes.size)
        if (!rendered || style.dark) {
            fill.color = if (rendered) 0x22edeafc else if (style.dark) 0xff343338.toInt() else 0xfff0f0f5.toInt()
            for (r in shapes) canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, fill)
        }
        if (progress > 0f && pressed < shapes.size) {
            val r = shapes[pressed]
            glow.alpha = (progress.coerceAtMost(1f) * 255).toInt()
            canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, glow)
        }
    }

    fun release() {
        reset()
        glass.release()
        if (view.background === this) view.setBackgroundDrawable(original)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class ZhihuSearchStyle(var config: GlassConfig) {
    var dark = false
    var scene: ZhihuSearchScene? = null
}

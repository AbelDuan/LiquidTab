package io.github.offlineglass.hook.adapters.doubao

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.FeedViewportClip
import io.github.offlineglass.hook.globalGlassBottomGapPx
import io.github.offlineglass.hook.scaleBottomBarMarginPx
import io.github.offlineglass.hook.glasmio.GlasmioLiveSource
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Keep the native constraints, editor, scrolling and click owners intact. */
internal class DoubaoChat(private val v: ChatViews, private var config: GlassConfig) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private val source = GlasmioLiveSource(v.list).apply { observeList(v.list) }
    private val optics = DoubaoOptics(v.root.resources.displayMetrics.density)
    private val header = DoubaoGlass(v.title, v.list, source, optics, 3)
    private val footer = DoubaoGlass(v.input, v.list, source, optics, 1, composer = true)
    private val edges = DoubaoEdges(v)
    private val actions = v.chips?.let { DoubaoGlass(it, v.list, source, optics, 0, commands = true) }
    private var published: GlassConfig? = null
    private val rowLeft = v.chips?.paddingLeft ?: 0
    private val rowRight = v.chips?.paddingRight ?: 0
    private val rowClipPadding = v.chips?.clipToPadding ?: false
    private val listOrigin = IntArray(2)
    private var fadeWidth = 0
    private var fadeInset = 0
    private val fade by lazy {
        RuntimeShader("""
            uniform shader content;
            uniform float2 edges;
            half4 main(float2 p) {
                float distanceToEdge = min(p.x, edges.x - p.x);
                return content.eval(p) * half(smoothstep(0.0, edges.y, distanceToEdge));
            }
        """.trimIndent())
    }
    private val hidden = WeakHashMap<Drawable, Int>()
    private val metrics = v.root.resources.displayMetrics
    private val clips = FeedViewportClip(v.list, v.root, v.viewport)
    private val initial = v.messages.layoutParams as FrameLayout.LayoutParams
    private val originalTop = initial.topMargin
    private val originalBottom = initial.bottomMargin
    private val paddingLeft = v.panel.paddingLeft
    private val paddingRight = v.panel.paddingRight
    private val box = RectF()
    private var topExtra = 0
    private var bottomExtra = 0
    private var appliedTop = -1
    private var appliedBottom = -1
    private var translation = 0f
    private var appliedY = Float.NaN
    private var closed = false

    fun current() = !closed && v.valid()

    fun start() {
        v.root.addOnAttachStateChangeListener(this)
        v.root.viewTreeObserver.addOnPreDrawListener(this)
        v.root.invalidate()
    }

    fun update(next: GlassConfig) {
        if (closed || config == next) return
        config = next
        v.root.invalidate()
    }

    private fun hide(drawable: Drawable?) {
        if (drawable == null || drawable.alpha == 0) return
        hidden[drawable] = drawable.alpha
        drawable.alpha = 0
    }

    override fun onPreDraw(): Boolean {
        if (closed) return true
        if (!v.valid()) {
            close()
            return true
        }
        DoubaoAdapter.pushedConfig()?.let { config = it }
        if (!config.enabled) {
            close()
            return true
        }
        if (v.root.windowVisibility != View.VISIBLE || v.root.height == 0 ||
            v.area.height == 0 || v.viewport.height == 0) return true
        val dark = Color.red(v.editor.currentTextColor) > 150
        if (published !== config) {
            if (config.glassmioEnabled) {
                XhsGlassFace.listen(v.root.context)
                XhsGlassFace.commit(config.glasmioFace)
            }
            published = config
        }
        val side = if (config.glassmioEnabled) (20f * metrics.density).roundToInt()
            else globalGlassBottomGapPx(v.root)
        val insets = v.root.rootWindowInsets
        val nav = insets?.getInsetsIgnoringVisibility(
            WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())?.bottom ?: 0
        val base = if (config.glassmioEnabled) maxOf(nav, side) else side
        val bottom = scaleBottomBarMarginPx(if (config.classicNavigation) 2 * base else base,
            config.bottomBarMarginPercent)
        // The panel already has native vertical padding. Move the entire command
        // row with its input. Do not move through a keyboard or an open drawer.
        val resting = insets?.isVisible(WindowInsets.Type.ime()) != true &&
            v.drawer?.let { it.isShown && it.height > 0 } != true &&
            (v.drawer != null || v.root.height - v.input.bottom <= maxOf(nav, side) + 1)
        val nativeGap = v.root.height - (v.input.top + v.delegate.y + v.panel.y + v.area.y + v.area.height).roundToInt()
        val delta = if (resting && v.input.isShown) nativeGap - bottom else 0
        val nativeY = v.input.translationY - if (appliedY == v.input.translationY) translation else 0f
        translation = delta.toFloat()
        appliedY = nativeY + translation
        if (v.input.translationY != appliedY) v.input.translationY = appliedY

        if (v.panel.width == v.root.width && (v.panel.paddingLeft != side || v.panel.paddingRight != side))
            v.panel.setPadding(side, v.panel.paddingTop, side, v.panel.paddingBottom)

        extendMessages(minOf(v.viewport.top, v.title.bottom).coerceAtLeast(0),
            (v.root.height - v.viewport.bottom).coerceAtLeast(0), delta)
        val status = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top
        edges.sync(config, dark, status?.takeIf { it > 0 } ?: v.title.top)

        // The panel style controller can re-apply both inset drawables onMeasure.
        for (view in v.masks) hide(view.background)
        hide(v.panel.foreground)
        hide(v.area.foreground)
        val extra = (4 * metrics.density).roundToInt()
        val gap = (6 * metrics.density).roundToInt()
        val center = v.middle
        val cy = v.bar.y + v.bar.height / 2f
        val height = maxOf(v.left.maxOfOrNull { it.height } ?: 0, v.right.maxOfOrNull { it.height } ?: 0)
            .takeIf { it > 0 } ?: (44 * metrics.density).roundToInt()
        val half = minOf(v.bar.height / 2f, height / 2f + extra)
        val leftEnd = group(v.left, 0, extra, cy, half)
        val rightStart = group(v.right, 2, extra, cy, half)
        val l = maxOf(leftEnd + gap, v.bar.x + center.x - 3 * extra)
        val r = minOf(rightStart - gap, v.bar.x + center.x + center.width + 3 * extra)
        if (center.visibility == View.VISIBLE && r > l) box.set(l, cy-half, r, cy+half)
        else box.setEmpty()
        header.box(1, box)
        // All three control groups sample this same list in the current pre-draw.
        v.list.getLocationInWindow(listOrigin)
        header.bind(config, dark, listOrigin)

        val x = v.delegate.x + v.panel.x + v.area.x
        val y = v.delegate.y + v.panel.y
        if (v.area.isShown) box.set(x, y + minOf(v.area.y, v.panel.paddingTop.toFloat()),
            x + v.area.width, y + v.area.y + v.area.height)
        else box.setEmpty()
        footer.box(0, box)
        footer.bind(config, dark, listOrigin)
        syncActions(side, dark)
        return true
    }

    private fun syncActions(side: Int, dark: Boolean) {
        val row = v.chips ?: return
        val glass = actions ?: return
        if (!row.isShown || row.width <= 2 * side || row.height == 0) return
        // Native item decorations already provide the original panel inset.
        val l = (rowLeft + side - paddingLeft).coerceAtLeast(0)
        val r = (rowRight + side - paddingRight).coerceAtLeast(0)
        if (row.paddingLeft != l || row.paddingRight != r)
            row.setPadding(l, row.paddingTop, r, row.paddingBottom)
        // Fade the composited row (material, icons and labels) only in the two
        // outer gutters. No layer or shader recreation while the row scrolls.
        if (row.clipToPadding) row.clipToPadding = false
        if (fadeWidth != row.width || fadeInset != side) {
            fadeWidth = row.width
            fadeInset = side
            fade.setFloatUniform("edges", fadeWidth.toFloat(), maxOf(1, side).toFloat())
            row.setRenderEffect(RenderEffect.createRuntimeShaderEffect(fade, "content"))
        }
        glass.resize(row.childCount)
        for (i in 0 until row.childCount) {
            val item = row.getChildAt(i)
            val x = item.x - row.scrollX
            val y = item.y - row.scrollY
            if (item.visibility == View.VISIBLE && item.alpha > 0f && item.width > 0 && item.height > 0) {
                hide(item.background)
                box.set(x, y, x + item.width, y + item.height)
            } else box.setEmpty()
            glass.box(i, box)
        }
        glass.bind(config, dark, listOrigin)
    }

    private fun group(views: List<View>, index: Int, extra: Int, cy: Float, half: Float): Float {
        box.setEmpty()
        for (button in views) {
            if (button.visibility != View.VISIBLE || button.width == 0) continue
            val x = v.bar.x + button.x
            val y = v.bar.y + button.y
            box.union(x, y, x + button.width, y + button.height)
        }
        if (!box.isEmpty) box.set(box.left - extra, cy - half, box.right + extra, cy + half)
        header.box(index, box)
        return if (index == 0) box.right else if (box.isEmpty) v.title.width.toFloat() else box.left
    }

    private fun extendMessages(top: Int, bottom: Int, shift: Int) {
        // Negative FrameLayout margins enlarge only the message branch. Matching
        // non-clipping padding leaves the original first/last scroll anchors.
        val lp = v.messages.layoutParams as? FrameLayout.LayoutParams ?: return
        clips.extend()
        if (lp.topMargin != originalTop-top || lp.bottomMargin != originalBottom-bottom) {
            lp.topMargin = originalTop-top
            lp.bottomMargin = originalBottom-bottom
            v.messages.layoutParams = lp
        }
        val list = v.list
        val pt = list.paddingTop - (if (appliedTop == list.paddingTop) topExtra else 0)
        val pb = list.paddingBottom - (if (appliedBottom == list.paddingBottom) bottomExtra else 0)
        topExtra = top
        bottomExtra = bottom-shift
        appliedTop = pt + topExtra
        appliedBottom = pb + bottomExtra
        if (list.paddingTop != appliedTop || list.paddingBottom != appliedBottom)
            list.setPadding(list.paddingLeft, appliedTop, list.paddingRight, appliedBottom)
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = close()

    fun close() {
        if (closed) return
        closed = true
        v.root.removeOnAttachStateChangeListener(this)
        v.root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        header.release()
        footer.release()
        edges.release()
        actions?.release()
        v.chips?.run {
            setPadding(rowLeft, paddingTop, rowRight, paddingBottom)
            clipToPadding = rowClipPadding
            if (fadeWidth != 0) setRenderEffect(null)
        }
        source.release()
        for ((drawable, alpha) in hidden) if (drawable.alpha == 0) drawable.alpha = alpha
        if (v.input.translationY == appliedY) v.input.translationY -= translation
        v.panel.setPadding(paddingLeft, v.panel.paddingTop, paddingRight, v.panel.paddingBottom)
        clips.restore()
        v.list.run {
            setPadding(paddingLeft, paddingTop - (if (paddingTop == appliedTop) topExtra else 0),
                paddingRight, paddingBottom - (if (paddingBottom == appliedBottom) bottomExtra else 0))
        }
        (v.messages.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.topMargin = originalTop
            it.bottomMargin = originalBottom
            v.messages.layoutParams = it
        }
    }
}

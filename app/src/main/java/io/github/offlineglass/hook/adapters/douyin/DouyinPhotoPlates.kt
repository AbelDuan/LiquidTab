package io.github.offlineglass.hook.adapters.douyin

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.glasmio.GlasmioControls
import io.github.offlineglass.rendering.GlassButtonPressFeedback

internal class PhotoPlates(context: Context) : FrameLayout(context), AdapterOwnedOverlay {
    init {
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private val presses = mutableListOf<GlassButtonPressFeedback>()
    fun down(x: Float, y: Float) = presses.firstOrNull { it.pressAtScreen(x, y) }

    fun panel(binding: PhotoBinding, anchor: ViewGroup, config: GlassConfig): GlassHostLayout {
        val sources = listOf<View>(binding.body)
        lateinit var press: GlassButtonPressFeedback
        val state = object : AppNavigationState {
            override val backdropSceneViewsAreDescendants = true
            override val allowsSoftwareBackdropCapture = false
            override fun resolveBackdropScene(host: View) = binding.body
            override fun backdropSceneViews(content: ViewGroup, hostIndex: Int) = sources
            override fun backdropSceneBaseColor(scene: View, fallback: Int) =
                if (binding.dark()) 0xff171719.toInt() else Color.WHITE
            override fun forceDarkMode(selectedIndex: Int) = binding.dark()
            override fun allowsHostTouch() = false
            override fun drawsNavigationContent() = false
            override fun suppressRedrawnSource() = false
            override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?) = anchor.isShown
            override fun pauseBackdropWork(host: View) = !anchor.isShown || !binding.page.isShown
            override fun drawPanelEdgeGlow(canvas: Canvas, path: Path, density: Float) = press.drawLight(canvas, path)
        }
        val adapter = object : TargetAdapter {
            override val key = "douyin-photo-control"
            override val ownsNavigationDrawing = true
            override val ownsHostLayout = true
            override val contentAncestorMaxDepth = 0
            override val skipNavigationSnapshot = true
            override val keepNavigationSourceVisible = true
            override val preserveNativeSourceMetrics = true
            override val managesNativeTabVisibility = true
            override val skipBackdropStableDelay = true
            override val panelHighlightFollowsAllThemes = true
            override fun normalizeConfig(config: GlassConfig) = config.copy(detachedPublish = false, hiddenMask = 0)
            override fun createNavigationState(context: Context) = state
        }
        return GlassHostLayout(context, config, 1, nativeSelectionReliable = false,
            navigationSource = anchor, sliderEnabled = false, adapterOverride = adapter,
            managesWindowNavigationInsets = false).apply {
            isClickable = false
            isFocusable = false
            press = GlassButtonPressFeedback(this)
            presses.add(press)
            this@PhotoPlates.addView(this, LayoutParams(1, 1, Gravity.TOP or Gravity.LEFT))
        }
    }

    fun close() {
        presses.forEach { it.reset() }
        (parent as? ViewGroup)?.removeView(this)
    }
}

internal fun PhotoBinding.dark(): Boolean {
    val ink = switcher?.takeIf { it.group.visibility == View.VISIBLE && it.group.alpha > author.alpha }
        ?.first?.currentTextColor ?: name.currentTextColor
    return Color.red(ink) + Color.green(ink) + Color.blue(ink) > 3 * 145
}

internal fun View.placePhotoPlate(x: Int, y: Int, w: Int, h: Int) {
    if (w <= 0 || h <= 0) return
    val p = layoutParams as FrameLayout.LayoutParams
    p.width = w
    p.height = h
    p.leftMargin = x
    p.topMargin = y
    if (measuredWidth != w || measuredHeight != h) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
    }
    if (x != left || y != top || w != width || h != height) layout(x, y, x + w, y + h)
}

/** Same retained rail and Glasmio moving lens as the wallpaper mode selector.
 * Keep the real tab texts, counts, touch routing and current-page indicator as the source. */
internal class PhotoSelector(context: Context) : View(context) {
    private val optics = GlasmioControls()
    private val glass = GlassConfig(glassmioEnabled = true, liquidGlassEnabled = true)
    private val rail = RenderNode("Photo tabs")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxes = arrayOf(RectF())
    private var dark = false
    private var progress = 0f
    private var selected = -1
    private var animation: ValueAnimator? = null
    private var fallback = false

    fun sync(show: Boolean, night: Boolean, index: Int) {
        if (dark != night) {
            dark = night
            rail.discardDisplayList()
            invalidate()
        }
        if (!show) {
            if (visibility == VISIBLE) {
                visibility = INVISIBLE
                animation?.cancel()
                selected = -1
            }
            return
        }
        visibility = VISIBLE
        if (index == selected) return
        animation?.cancel()
        if (selected < 0) {
            progress = index.toFloat()
            invalidate()
        } else {
            animation = ValueAnimator.ofFloat(progress, index.toFloat()).apply {
                duration = 190L
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        selected = index
    }

    private fun rail(canvas: Canvas) {
        paint.color = if (dark) 0xff333336.toInt() else 0xffe9e9ee.toInt()
        val r = height * .5f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        rail(canvas)
        val pad = 1.6f * resources.displayMetrics.density
        val left = pad + (width * .5f - pad) * progress
        val lens = boxes[0]
        lens.set(left, pad, left + width * .5f - pad, height - pad)
        paint.color = if (dark) 0xff626268.toInt() else Color.WHITE
        canvas.drawRoundRect(lens, lens.height() / 2, lens.height() / 2, paint)
        if (fallback || !canvas.isHardwareAccelerated) return
        runCatching {
            if (!rail.hasDisplayList() || rail.width != width || rail.height != height) {
                rail.setPosition(0, 0, width, height)
                val c = rail.beginRecording()
                try { rail(c) } finally { rail.endRecording() }
            }
            optics.draw(this, canvas, glass, dark, rail, 0f, 0f, width, height,
                boxes = boxes, tint = if (dark) 0x45ffffff else 0x33ffffff,
                signature = width.toLong() * 8192 + height * 2 + if (dark) 1 else 0)
        }.onFailure { fallback = true; runCatching { optics.release() } }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        optics.release()
        rail.discardDisplayList()
        super.onDetachedFromWindow()
    }
}

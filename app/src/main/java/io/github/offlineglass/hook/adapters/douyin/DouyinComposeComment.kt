package io.github.offlineglass.hook.adapters.douyin

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.bottomBarMarginIncreasePx
import io.github.offlineglass.hook.glassHostBottomMarginPx
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene
import io.github.offlineglass.hook.symmetricGlassSideMarginPx
import kotlin.math.roundToInt

/** Newer native sheets compose the list and the editor into a single page. Keep
 * all input and state on that owner. Only replay the editor's ink over the glass. */
internal class DouyinComposeComment private constructor(
    val sheet: ViewGroup,
    private val frame: FrameLayout,
    private val pager: ViewGroup,
    private val page: ViewGroup,
    private val compose: ViewGroup,
    private val owner: ViewGroup,
    config: GlassConfig,
    private val detached: (DouyinComposeComment) -> Unit,
) : AppNavigationState, View.OnAttachStateChangeListener {
    companion object {
        private fun ViewGroup.children() = (0 until childCount).asSequence().map { getChildAt(it) }
            .filter { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }

        fun bind(sheet: ViewGroup, config: GlassConfig,
                 detached: (DouyinComposeComment) -> Unit): DouyinComposeComment? {
            if (!sheet.isHardwareAccelerated) return null
            val frame = sheet.children().filterIsInstance<FrameLayout>()
                .singleOrNull { it.width == sheet.width && it.bottom == sheet.height } ?: return null
            val column = frame.children().filterIsInstance<LinearLayout>()
                .singleOrNull { it.orientation == LinearLayout.VERTICAL && it.width == frame.width &&
                    it.height == frame.height } ?: return null
            val pager = column.children().filterIsInstance<ViewGroup>().singleOrNull {
                it.javaClass.simpleName == "FixedCommentViewPager" && it.width == column.width &&
                    it.bottom == column.height && it.top > 0
            } ?: return null
            val page = pager.children().filterIsInstance<ViewGroup>().singleOrNull {
                it.left == pager.scrollX && it.width == pager.width && it.height == pager.height
            } ?: return null
            val compose = page.children().singleOrNull() as? ViewGroup ?: return null
            if (compose.javaClass.name != "androidx.compose.ui.platform.ComposeView" ||
                compose.width != page.width || compose.height != page.height) return null
            val owner = compose.children().singleOrNull() as? ViewGroup ?: return null
            if (owner.javaClass.name != "androidx.compose.ui.platform.AndroidComposeView" ||
                owner.width != page.width || owner.height != page.height ||
                SurfaceSafeScene.retained(owner) == null) return null
            return DouyinComposeComment(sheet, frame, pager, page, compose, owner, config, detached)
        }
    }

    private val d = sheet.resources.displayMetrics.density
    private fun dp(value: Int) = (value * d).roundToInt()
    private val pageViews = listOf<View>(page)
    private val initialHeight = compose.layoutParams.height
    private var assignedHeight = -1
    private var dispatched: WindowInsets? = null
    private var enabled = false
    private var closed = false
    private var theme: Boolean? = null
    private var settings = config
    private val panel = GlassHostLayout(sheet.context, config, 1, nativeSelectionReliable = false,
        navigationSource = compose, sliderEnabled = false,
        adapterOverride = DouyinHomeCommentGlass.ComposerAdapter(this), managesWindowNavigationInsets = false)
    private val ink = ComposerInk()
    private val clip = page.clipChildren
    private val translation = Matrix()

    init {
        panel.isClickable = false
        panel.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        for (v in arrayOf<View>(panel, ink)) {
            v.visibility = View.INVISIBLE
            frame.addView(v, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.LEFT))
        }
        sheet.addOnAttachStateChangeListener(this)
    }

    fun valid() = !closed && page.isShown && page.parent === pager && page.left == pager.scrollX &&
        compose.parent === page && owner.parent === compose && frame.parent === sheet &&
        owner.isAttachedToWindow && pager.width == page.width

    fun update(config: GlassConfig) {
        val root = sheet.rootView
        val insets = root.rootWindowInsets ?: return
        if (insets.isVisible(WindowInsets.Type.ime())) {
            restore()
            return
        }
        if (settings !== config) {
            settings = config
            panel.syncAdapterConfig(config)
        }
        // The native idle composer has a 40dp control, 8dp above and below.
        // This sheet can be fitted by the window or laid out edge to edge.
        // Only the glass reserves navigation space. Keep the idle Compose
        // owner's source strip identical in both modes, and restore normal
        // inset dispatch as soon as the keyboard or another page takes over.
        val outside = (root.height - sheet.height).coerceAtLeast(0)
        val target = page.height + dp(56)
        val gap = glassHostBottomMarginPx(root, config) + bottomBarMarginIncreasePx(root, config)
        val side = symmetricGlassSideMarginPx(root, d)
        val w = frame.width - side * 2
        val h = dp(40)
        val top = frame.height - h - gap + outside
        if (w <= h || top < frame.height - page.height || owner.width <= dp(24)) return restore()
        if (!enabled && SurfaceSafeScene.retained(owner) == null) return
        if (dispatched != insets) {
            val navigation = WindowInsets.Type.navigationBars()
            val bars = insets.getInsetsIgnoringVisibility(navigation)
            val edges = Insets.of(bars.left, bars.top, bars.right, 0)
            dispatched = insets
            compose.dispatchApplyWindowInsets(WindowInsets.Builder(insets)
                .setInsets(navigation, edges).setInsetsIgnoringVisibility(navigation, edges).build())
        }
        if (!page.clipChildren) page.clipChildren = true
        if (compose.layoutParams.height != target) {
            assignedHeight = target
            compose.layoutParams = compose.layoutParams.apply { height = target }
        }
        if (compose.height != target || compose.width != page.width) {
            compose.measure(View.MeasureSpec.makeMeasureSpec(page.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(target, View.MeasureSpec.EXACTLY))
            compose.layout(0, 0, page.width, target)
        }
        if (owner.height != target) return restore()
        val dark = forceDarkMode(0)
        if (theme != dark) {
            theme = dark
            ink.setRenderEffect(inkEffect(dark))
        }
        // The displayed control and the source use the exact same transform for touch and ink.
        val sourceY = owner.height - dp(8) - h
        val ratio = (owner.width - 2f * dp(12)) / w
        if (ink.sourceY != sourceY || ink.ratio != ratio || owner.isDirty) {
            ink.sourceY = sourceY
            ink.ratio = ratio
            translation.setScale(ratio, 1f)
            translation.postTranslate(dp(12).toFloat(), sourceY.toFloat())
            ink.invalidate()
            panel.invalidate()
        }
        enabled = true
        place(panel, side, top, w, h)
        place(ink, side, top, w, h)
    }

    private fun place(v: View, x: Int, y: Int, w: Int, h: Int) {
        val params = v.layoutParams as FrameLayout.LayoutParams
        if (params.width != w || params.height != h || params.topMargin != y || params.leftMargin != x) {
            params.width = w
            params.height = h
            params.topMargin = y
            params.leftMargin = x
            v.layoutParams = params
        }
        if (v.measuredWidth != w || v.measuredHeight != h)
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        if (v.left != x || v.top != y || v.width != w || v.height != h) v.layout(x, y, x+w, y+h)
        v.visibility = View.VISIBLE
    }

    private inner class ComposerInk : View(sheet.context) {
        var sourceY = 0
        var ratio = 1f
        override fun onDraw(canvas: Canvas) {
            val node = SurfaceSafeScene.retained(owner) ?: return
            if (!canvas.isHardwareAccelerated) return
            val save = canvas.save()
            canvas.clipRect(0, 0, width, height)
            canvas.scale(1f / ratio, 1f)
            canvas.translate(-dp(12).toFloat(), -sourceY.toFloat())
            canvas.drawRenderNode(node)
            canvas.restoreToCount(save)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!enabled) return false
            val copy = MotionEvent.obtain(event)
            return try {
                copy.transform(translation)
                owner.dispatchTouchEvent(copy)
            } finally { copy.recycle() }
        }
    }

    private fun inkEffect(dark: Boolean): RenderEffect {
        val shader = RuntimeShader("""
            uniform shader content;
            uniform float night;
            half4 main(float2 p) {
                half4 c = content.eval(p);
                float3 rgb = float3(c.rgb) / max(float(c.a), 0.001);
                float3 ink = mix(1.0 - rgb, rgb, night);
                float contrast = max(ink.r, max(ink.g, ink.b));
                return c * half(smoothstep(0.085 + 0.10 * night, 0.24 + 0.13 * night, contrast));
            }
        """.trimIndent())
        shader.setFloatUniform("night", if (dark) 1f else 0f)
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    override fun forceDarkMode(selectedIndex: Int): Boolean = DouyinCommentLayoutHooks.panelColor(sheet)
        ?.let { Color.luminance(it) <= .179f } ?: (sheet.resources.configuration.uiMode and 48 == 32)
    override val backdropSceneViewsAreDescendants = true
    override val allowsSoftwareBackdropCapture = false
    override fun resolveBackdropScene(host: View) = pager
    override fun backdropSceneViews(content: ViewGroup, hostIndex: Int) = pageViews
    override fun backdropSceneBaseColor(scene: View, fallback: Int): Int =
        DouyinCommentLayoutHooks.panelColor(sheet) ?: if (forceDarkMode(0)) Color.rgb(26,26,26) else Color.WHITE
    override fun suppressRedrawnSource() = false
    override fun drawsNavigationContent() = false
    override fun allowsHostTouch() = false
    override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?) = enabled
    override fun pauseBackdropWork(host: View) = !enabled

    private fun restore() {
        enabled = false
        panel.visibility = View.INVISIBLE
        ink.visibility = View.INVISIBLE
        if (assignedHeight > 0 && compose.layoutParams.height == assignedHeight)
            compose.layoutParams = compose.layoutParams.apply { height = initialHeight }
        assignedHeight = -1
        if (dispatched != null) {
            dispatched = null
            compose.requestApplyInsets()
        }
        page.clipChildren = clip
    }

    fun close() {
        if (closed) return
        closed = true
        restore()
        sheet.removeOnAttachStateChangeListener(this)
        frame.removeView(ink)
        frame.removeView(panel)
    }
    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) {
        detached(this)
        android.os.Handler(android.os.Looper.getMainLooper()).post { close() }
    }
}

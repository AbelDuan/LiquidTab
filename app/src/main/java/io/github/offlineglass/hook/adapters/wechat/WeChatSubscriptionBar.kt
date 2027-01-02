package io.github.offlineglass.hook.adapters.wechat

import android.app.Activity
import android.graphics.*
import android.view.*
import android.widget.FrameLayout
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import io.github.offlineglass.hook.glassHostWidthPx
import kotlin.math.*

/**
 * After its first frame WeChat may hand the feed to a separate SurfaceView.
 * Flutter keeps the original texture attached (and readable) with alpha zero.
 * Only the original, live texture participates in the viewport's RenderEffect.
 */
private class TimelineTexture(private val page: ViewGroup, private val texture: TextureView) {
    private class Switch(page: ViewGroup, texture: TextureView) {
        val attached = page.javaClass.getMethod("getAttachedRenderSurface")
        val running = page.javaClass.getMethod("isAttachedToFlutterEngine")
        val available = texture.javaClass.getMethod("isAvailableForRendering")
        val swapped = page.javaClass.getMethod("isInSwapSurface")
        val switch = page.javaClass.getMethod("switchSurface", Boolean::class.javaPrimitiveType)
        val enable = page.javaClass.getMethod("setEnableSwitchSurface", Boolean::class.javaPrimitiveType)

        init {
            require(running.returnType == Boolean::class.javaPrimitiveType &&
                available.returnType == running.returnType && swapped.returnType == running.returnType &&
                switch.returnType == Void.TYPE && enable.returnType == Void.TYPE)
        }
    }

    private val api by lazy { runCatching { Switch(page, texture) }.getOrNull() }
    private var held = false
    private var pending = false

    fun ready(settings: io.github.offlineglass.config.GlassConfig, retry: Boolean = false): Boolean {
        if (!settings.backdropCapture || settings.solidBarEnabled ||
            (!settings.liquidGlassEnabled && settings.blurRadius <= 0f)) {
            if (held) release()
            return true
        }
        if (texture.alpha > 0f) {
            pending = false
            return true
        }
        if ((pending && !retry) || !texture.isAvailable) return false
        pending = true
        val methods = api ?: return false
        runCatching {
            if (methods.attached.invoke(page) !== texture || methods.running.invoke(page) != true ||
                methods.available.invoke(texture) != true || methods.swapped.invoke(page) != true) return false
            // Ask Flutter to swap back, request the last frame and shrink the
            // SurfaceView itself. Do not expose the stale frame by forcing alpha.
            methods.switch.invoke(page, false)
            if (methods.swapped.invoke(page) == false) {
                methods.enable.invoke(page, false)
                held = true
            }
        }.onFailure { android.util.Log.w("LiquidTabWeChat", "Timeline texture resume failed", it) }
        return false
    }

    fun release() {
        pending = false
        if (!held) return
        held = false
        runCatching { api?.enable?.invoke(page, true) }
    }
}

/** The subscription timeline exposes one texture, not Android toolbar children. */
internal class WeChatSubscriptionBar private constructor(
    private val activity: Activity, private val flutter: ViewGroup, private val texture: TextureView,
    private val frame: FrameLayout, private val scene: View,
) : FrameLayout(activity), AdapterOwnedOverlay {
    companion object {
        @Volatile private var current = java.lang.ref.WeakReference<WeChatSubscriptionBar>(null)

        fun onMaterialChanged() {
            val bar = current.get() ?: return
            bar.post {
                if (current.get() !== bar || !bar.isAttachedToWindow) return@post
                val next = HookConfigReader.cachedSnapshot("com.tencent.mm") ?: return@post
                if (!next.enabled || bar.material == next) return@post
                bar.material = next
                bar.leftPanel?.applyMaterial(next)
                bar.rightPanel?.applyMaterial(next)
                bar.optics.reset()
                bar.invalidate()
            }
        }

        fun observe(activity: Activity, event: MotionEvent) {
            val bar = current.get() ?: return
            if (bar.activity === activity && bar.isShown) bar.trackDrag(event)
        }

        fun bind(activity: Activity) {
            if (activity.javaClass.name != "com.tencent.mm.plugin.brandservice.ui.flutter.BizFlutterTLFlutterViewActivity") return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val pending = ArrayDeque<View>()
            pending.add(content)
            var match: ViewGroup? = null
            var existing: WeChatSubscriptionBar? = null
            var budget = 48
            while (pending.isNotEmpty()) {
                if (--budget < 0) return
                val v = pending.removeFirst()
                if (v is WeChatSubscriptionBar) {
                    if (existing != null) return
                    existing = v
                    continue
                }
                if (v !is ViewGroup) continue
                if (WeChatChatInsets.hasType(v, "io.flutter.embedding.android.FlutterView")) {
                    if (match != null) return
                    match = v
                } else if (v.childCount <= 16) {
                    for (i in 0 until v.childCount) pending.add(v.getChildAt(i))
                } else return
            }
            val page = match ?: return
            val host = page.parent as? FrameLayout ?: return
            val surface = (0 until page.childCount).map(page::getChildAt).filterIsInstance<TextureView>()
                .singleOrNull { it.isShown && WeChatChatInsets.hasType(it, "io.flutter.embedding.android.FlutterTextureView") }
                ?: return
            existing?.let {
                if (it.flutter === page && it.texture === surface && it.frame === host) {
                    it.refresh()
                    return
                }
                // The controls can outlive a replaced Flutter subtree on resume.
                (it.parent as? ViewGroup)?.removeView(it)
            }
            // In the Flutter activity the single-child viewport is fixed at (0,0).
            // Keep our controls outside that layer so neither their icons nor
            // their shadows can be present in the refraction input.
            val separate = host.parent === content && content is FrameLayout &&
                host.childCount == 1 && host.x == 0f && host.y == 0f &&
                (host.width == 0 || host.width == content.width) &&
                content.paddingLeft == 0 && content.paddingTop == 0
            val bar = WeChatSubscriptionBar(activity, page, surface, host, if (separate) host else page)
            (if (separate) content else host).addView(bar, LayoutParams(-1, 1))
            bar.refresh()
        }
    }

    private val originalClip = flutter.clipBounds
    private val originalTranslation = flutter.translationY
    private var clearance = 0f
    private var dragY = 0f
    private var dragX = 0f
    private var tracking = false
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    // A drawable on the input layer fills just the exposed safe area. No
    // extra copy of Flutter's texture and no opaque strip above the lenses.
    private val gap = android.graphics.drawable.ColorDrawable()
    private var gapAttached = false
    private var settle: android.animation.ValueAnimator? = null
    private fun updateGap() {
        val bottom = ceil(flutter.top + flutter.translationY + lifted).toInt().coerceIn(0, frame.height)
        if (bottom == gap.bounds.bottom && width == gap.bounds.right) return
        gap.setBounds(0, 0, width, bottom)
        if (scene === frame) {
            if (bottom > 0 && !gapAttached) {
                frame.overlay.add(gap)
                gapAttached = true
            } else if (bottom == 0 && gapAttached) {
                frame.overlay.remove(gap)
                gapAttached = false
            }
        } else invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (scene === flutter && !gap.bounds.isEmpty) gap.draw(canvas)
    }

    private fun setClearance(value: Float) {
        clearance = value.coerceIn(0f, lifted.toFloat())
        flutter.translationY = originalTranslation + clearance
        updateGap()
    }

    // Clearance belongs to the first presentation, not the scroll direction.
    // Once consumed, leave all subsequent gestures entirely to Flutter.
    private fun trackDrag(event: MotionEvent) {
        if (clearance <= 0f || settle?.isRunning == true) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragY = event.y
                dragX = event.x
                tracking = dragY > lifted && !activity.isFinishing
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return
                val delta = event.y - dragY
                if (!dragging) {
                    if (max(abs(delta), abs(event.x - dragX)) < slop) return
                    if (delta >= 0 || abs(event.x - dragX) > -delta) {
                        tracking = false
                        return
                    }
                    dragging = true
                }
                if (delta < 0) {
                    dragY = event.y
                    setClearance(clearance + delta)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                if (!dragging) return
                dragging = false
                settle = android.animation.ValueAnimator.ofFloat(clearance, 0f).apply {
                    duration = 160L
                    addUpdateListener { setClearance(it.animatedValue as Float) }
                    start()
                }
            }
        }
    }

    private val statusShade = View(activity)
    private var lifted = 0
    private var nativeActionY = 0f
    private var originalContrast: Boolean? = null
    private var originalColor = Color.TRANSPARENT
    private var appliedIcons: Int? = null
    private var originalIcons = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var leftPanel: WeChatTimelineLens? = null
    private var rightPanel: WeChatTimelineLens? = null
    private val leftBox = Rect()
    private val rightBox = Rect()
    private var glyphs = emptyList<Bitmap>()
    private var centers = emptyList<Float>()
    private var offsets = emptyList<Float>()
    private var sampleScale = 1f
    private var attempts = 0
    private val probe = Runnable { probeFrame() }
    private fun probeFrame() {
        if (isAttachedToWindow && WeChatUiStartup.active(activity, rootView)) {
            val ok = runCatching { resolve() }.onFailure {
                android.util.Log.w("LiquidTabWeChat", "Subscription bar unavailable", it)
            }.getOrDefault(false)
            if (!ok && ++attempts < 4) postDelayed(probe, 250L)
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        addView(statusShade, LayoutParams(-1, 0))
    }

    private fun refresh() {
        removeCallbacks(probe)
        attempts = 0
        post(probe)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldw != w) refresh()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val safeTop = insets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
        if (safeTop != statusShade.layoutParams.height) refresh()
        return super.onApplyWindowInsets(insets)
    }

    private val optics = WeChatTimelineOptics(scene, this)
    // The regular Glasmio preview (and its automatic rollback) must also
    // wake an idle Flutter page. No polling or second preview receiver.
    private val previews = SnapshotStateObserver { notify -> post { notify() } }
    private val feed = TimelineTexture(flutter, texture)
    private var material: io.github.offlineglass.config.GlassConfig? = null
    private val frameSync = ViewTreeObserver.OnPreDrawListener {
        if (lifted > 0 && texture.parent === flutter && flutter.parent === frame && isShown) {
            updateGap()
            val left = leftPanel
            val right = rightPanel
            val style = material
            if (left != null && right != null && style != null) {
                // Direct Flutter hosts have no separate viewport. Their visible
                // coordinates move with the first scroll, unlike the outer frame.
                val offset = if (scene === frame) 0f else -flutter.y
                val active = feed.ready(style) && optics.sync(style, leftBox, rightBox, offset,
                    if (scene === frame) 0 else lifted, left.scaleX, right.scaleX, left.night)
                // With a direct Flutter child the safe area is drawn locally,
                // outside the filter. Keep the local fill on just that portion.
                val localBottom = if (scene === flutter) gap.bounds.bottom else 0
                left.setOpticalFace(active, localBottom)
                right.setOpticalFace(active, localBottom)
            }
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        XhsGlassFace.listen(context)
        previews.start()
        previews.observeReads(this, { it.invalidate() }) { XhsGlassFace.face }
        viewTreeObserver.addOnPreDrawListener(frameSync)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(frameSync)
        previews.stop()
        previews.clear()
        optics.reset()
        feed.release()
        if (gapAttached) frame.overlay.remove(gap)
        gapAttached = false
        gap.setBounds(0, 0, 0, 0)
        material = null
        val lp = flutter.layoutParams as? FrameLayout.LayoutParams
        if (lifted > 0 && lp != null && lp.topMargin == -lifted) {
            lp.topMargin = 0
            if (flutter.isAttachedToWindow) flutter.requestLayout()
        }
        settle?.cancel()
        settle = null
        if (current.get() === this) current.clear()
        if (lifted > 0) {
            flutter.translationY = originalTranslation
            flutter.clipBounds = originalClip
        }
        lifted = 0
        if (!activity.isDestroyed && !activity.isFinishing) {
            val window = activity.window
            originalContrast?.let {
                window.isStatusBarContrastEnforced = it
                window.statusBarColor = originalColor
            }
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            window.insetsController?.let {
                if ((it.systemBarsAppearance and mask) == appliedIcons)
                    it.setSystemBarsAppearance(originalIcons, mask)
            }
        }
        removeCallbacks(probe)
        super.onDetachedFromWindow()
    }

    private fun resolve(): Boolean {
        val settings = HookConfigReader.cachedSnapshot("com.tencent.mm") ?: return false
        if (!settings.enabled || !texture.isAvailable || texture.parent !== flutter ||
            flutter.parent !== frame || texture.width != width || width <= 0 ||
            texture.height != flutter.height || flutter.left != 0 || flutter.top != -lifted) return false
        if (scene === frame && (frame.parent !== parent || frame.width != width ||
            frame.x != 0f || frame.y != 0f)) return false
        val lp = flutter.layoutParams as? FrameLayout.LayoutParams ?: return false
        if (!texture.isHardwareAccelerated || originalTranslation != 0f || originalClip != null) return false
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.topMargin != -lifted ||
            flutter.bottom != frame.height || frame.paddingTop != 0) return false
        val window = activity.window
        val insets = rootWindowInsets ?: return false
        val buttons = insets.getInsetsIgnoringVisibility(WindowInsets.Type.tappableElement()).bottom
        if (buttons == 0 && !insets.isVisible(WindowInsets.Type.ime())) {
            window.isNavigationBarContrastEnforced = false
            window.navigationBarColor = Color.TRANSPARENT
            window.setDecorFitsSystemWindows(false)
        }
        val density = resources.displayMetrics.density
        val top = insets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
        val band = (48 * density).roundToInt()
        if (top + band >= texture.height || texture.left != 0 || texture.top != 0) return false
        // Prefer the resumed frame. On an unknown engine the last toolbar
        // can still supply glyphs, but never use it for the optical face.
        if (!feed.ready(settings, retry = true) && attempts < 3) return false
        // One bounded read on entry/resume, never a frame listener. Keep only the five glyphs.
        val scale = minOf(1f, 840f / width, 1920f / texture.height)
        val sample = texture.getBitmap((width * scale).roundToInt(), (texture.height * scale).roundToInt()) ?: return false
        try {
            val y = (top * scale).roundToInt()
            val h = (band * scale).roundToInt()
            val w = sample.width
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, y, w, h)
            val color = pixels[w * (h / 2)]
            if (Color.alpha(color) < 240) return false
            val runs = marks(pixels, w, h, color) ?: return false
            val side = WeChatChatConversationHeader.buttonSidePx(density, band)
            val x = (width - glassHostWidthPx(rootView, 5, settings, density)) / 2
            val cy = top + band / 2
            val title = (runs[1].width() * 1.06f / scale).roundToInt()
            val unit = (side * .91f).roundToInt()
            val end = width - x
            val start = end - 3 * unit - side / 5
            if (x + side + title + side / 2 > start) return false
            leftBox.set(x, cy - side / 2, x + side + title + side / 3, cy - side / 2 + side)
            rightBox.set(start, leftBox.top, end, leftBox.bottom)
            sampleScale = scale
            // Preserve vertical offsets such as the unread dot above the headset.
            offsets = runs.map { (it.exactCenterY() - h / 2f) / scale }
            centers = runs.map { it.exactCenterX() / scale }
            glyphs = runs.map { Bitmap.createBitmap(pixels, it.top * w + it.left, w, it.width(), it.height(), Bitmap.Config.ARGB_8888) }
            // FrameLayout measures a MATCH_PARENT child with its margins deducted.
            // A negative start margin gives Flutter a taller real viewport, keeping
            // the bottom fixed and Android's normal feed hit testing in sync.
            val extent = top + band
            nativeActionY = cy.toFloat()
            gap.color = color
            if (current.get() !== this) current = java.lang.ref.WeakReference(this)
            val initialGap = lifted == 0 || clearance == lifted.toFloat()
            if (lifted != extent) {
                lifted = extent
                lp.topMargin = -extent
                flutter.layoutParams = lp
            }
            // Keep Flutter's own toolbar clipped even when the feed is at rest.
            // Crop the complete Flutter scene so auxiliary render surfaces
            // cannot show a second copy of the native title or back icon.
            flutter.clipBounds = Rect(0, extent, width, frame.height + extent)
            setClearance(if (initialGap) extent.toFloat() else clearance)
            // Leave room for the full blur tail even at peak press expansion.
            val drawHeight = extent + WeChatTimelineLens.halo(density) + side / 10
            if (height != drawHeight) layoutParams = LayoutParams(-1, drawHeight)
            val dark = Color.luminance(color) < .4f
            statusShade.layoutParams = LayoutParams(-1, top)
            statusShade.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                WeChatStatusGradientSurface.conversationColors(dark))
            if (originalContrast == null) {
                originalContrast = window.isStatusBarContrastEnforced
                originalColor = window.statusBarColor
            }
            window.statusBarColor = Color.TRANSPARENT
            window.isStatusBarContrastEnforced = false
            window.insetsController?.let {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                if (appliedIcons == null) originalIcons = it.systemBarsAppearance and mask
                val target = if (dark) 0 else mask
                if ((it.systemBarsAppearance and mask) != target) it.setSystemBarsAppearance(target, mask)
                appliedIcons = target
            }
            fun panel(previous: WeChatTimelineLens?, box: Rect): WeChatTimelineLens {
                val view = previous ?: WeChatTimelineLens(context).also { addView(it) }
                view.update(settings, box, dark)
                return view
            }
            optics.reset()
            material = settings
            leftPanel = panel(leftPanel, leftBox)
            rightPanel = panel(rightPanel, rightBox)
            invalidate()
            return true
        } finally { sample.recycle() }
    }

    // Reject ambiguous toolbars, extra controls and loading placeholders.
    private fun marks(p: IntArray, w: Int, h: Int, bg: Int): List<Rect>? {
        val runs = ArrayList<Rect>()
        for (x in 0 until w) {
            var first = h
            var last = -1
            for (y in h / 12 until h - h / 12) {
                val i = y * w + x
                val c = p[i]
                val diff = maxOf(abs(Color.red(c)-Color.red(bg)), abs(Color.green(c)-Color.green(bg)),
                    abs(Color.blue(c)-Color.blue(bg)))
                if (diff < 10) p[i] = 0
                if (diff > 55) { first = min(first, y); last = y }
            }
            if (last < 0) continue
            val prev = runs.lastOrNull()
            if (prev == null || x - prev.right > h / 10) runs.add(Rect(x, first, x+1, last+1))
            else prev.union(x, first, x+1, last+1)
            if (runs.size > 5) return null
        }
        if (runs.size != 5 || runs[0].centerX() > h || abs(runs[1].centerX()-w/2) > h/3 ||
            runs[2].left < w/2 || w-runs.last().centerX() > h ||
            runs.any { it.height() !in h/6..h*3/4 } ||
            (2..4).any { runs[it].width() !in h/7..h*3/4 } ||
            (3..4).any { runs[it].centerX()-runs[it-1].centerX() !in h/2..h*3/2 }) return null
        return runs
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (glyphs.size != 5) return
        val side = leftBox.height()
        for (i in glyphs.indices) {
            val b = glyphs[i]
            val factor = (if (i == 1) 1.06f else 1f) / sampleScale
            val cx = when(i) {
                0 -> leftBox.left + side * .48f
                1 -> leftBox.left + side + b.width * factor / 2
                else -> rightBox.exactCenterX() + (i-3) * side * .91f
            }
            canvas.save()
            canvas.translate(cx, leftBox.exactCenterY() + offsets[i])
            canvas.scale(factor, factor)
            canvas.drawBitmap(b, -b.width/2f, -b.height/2f, paint)
            canvas.restore()
        }
    }

    private var target = -1
    private var pressedPanel: WeChatTimelineLens? = null
    private var dx = 0f
    private var dy = 0f
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (glyphs.size != 5 || flutter.parent !== frame || texture.parent !== flutter) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val x = event.x.toInt()
            val y = event.y.toInt()
            target = when {
                leftBox.contains(x,y) -> 0
                rightBox.contains(x,y) -> 3 + ((x-rightBox.exactCenterX())/(rightBox.height()*.91f)).roundToInt().coerceIn(-1,1)
                else -> -1
            }
            if (target < 0) return event.y < clearance
            pressedPanel = if (target == 0) leftPanel else rightPanel
            pressedPanel?.press(event.x,event.y)
            dx = centers[target] - event.x
            dy = nativeActionY - event.y
        }
        if (target < 0) return true
        val copy = MotionEvent.obtain(event)
        try {
            copy.offsetLocation(dx,dy)
            flutter.dispatchTouchEvent(copy)
        } finally { copy.recycle() }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pressedPanel?.releasePress(event.actionMasked == MotionEvent.ACTION_UP)
            pressedPanel = null
            target = -1
        }
        return true
    }
}

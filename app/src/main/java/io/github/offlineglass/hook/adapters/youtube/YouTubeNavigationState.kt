package io.github.offlineglass.hook.adapters.youtube

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.AppVideoBackdrop
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import io.github.offlineglass.hook.navigation.FeedCollapsePage
import kotlin.math.min

/** Owns YouTube's Shorts visibility rules and tab badge artwork for one glass host. */
internal class YouTubeNavigationState(
    private val host: GlassHostLayout,
) : AppNavigationState {
    // Shorts avatars may use hardware BitmapShaders. Software drawing the
    // parent tree throws inside YouTube/Litho as new clips become visible.
    // Native pages use the live scene; decoder pages use videoSampler instead.
    override val allowsSoftwareBackdropCapture = false
    private var badgeRects: List<RectF?> = emptyList()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphPath = Path()

    private val shortsLayout = YouTubeShortsLayout()
    private val watchPlayer = YouTubeWatchPlayer()
    private val searchLayout = YouTubeSearchLayout()
    private val videoSampler = YouTubeVideoSampler()
    private val tabsRenderer = YouTubeTabsRenderer()
    private val bottomGradient = YouTubeBottomGradient(host)
    // YouTube retains the same bottom row and fixed-size host across rotation.
    // Configuration callbacks still see the old window. Wait for actual layout.
    private var windowWidth = 0
    private var windowHeight = 0
    private val resize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val content = host.parent as? View ?: return@OnLayoutChangeListener
        if (content.width <= 0 || content.height <= 0 ||
            (windowWidth == content.width && windowHeight == content.height)) return@OnLayoutChangeListener
        windowWidth = content.width
        windowHeight = content.height
        host.updateHostLayoutForConfig()
    }
    init { host.addOnLayoutChangeListener(resize) }

    override fun hostPanelWidth(defaultWidth: Int): Int {
        // Compact bars can be sized from stale display metrics during resize.
        val width = (host.parent as? View)?.width ?: return defaultWidth
        if (width <= 0 || defaultWidth < width) return defaultWidth
        val inset = io.github.offlineglass.hook.symmetricGlassSideMarginPx(host, host.resources.displayMetrics.density)
        return (width - 2 * inset).coerceAtLeast(1)
    }
    private val opticalHandler = Handler(Looper.getMainLooper())
    // Native tab Views are painted live; keep their drawing on the UI thread.
    override fun opticalSurfaceCopyHandler(): Handler = opticalHandler
    override fun deferOpticalCopyRenderToUi(): Boolean = true
    private var contentMovingUntil = 0L
    private var observedPage = -1
    private var capturePageEpoch = 0L
    override fun contentMotionHoldUntil(): Long = contentMovingUntil
    override fun opticalCaptureEpoch(): Long = capturePageEpoch

    override fun onNavigationSelectionRequested(index: Int, slotCount: Int, now: Long): Boolean {
        // The native centre action opens publishing; it is not a feed page.
        if (slotCount != 5 || index !in 0 until slotCount || index == 2) return false
        contentMovingUntil = maxOf(contentMovingUntil, now + 240L)
        surfaceDirty = true
        // The shared host resets only its idle copy backoff, once per tap.
        return true
    }

    override fun acceptNativeNavigationSelection(index: Int, now: Long): Boolean? {
        if (index in 0..4 && index != 2 && index != observedPage) {
            observedPage = index
            capturePageEpoch++
            surfaceDirty = true
            contentMovingUntil = maxOf(contentMovingUntil, now + 120L)
            videoSampler.invalidatePage()
        }
        return null // Native selection continues to own the page state.
    }
    private var surfaceDirty = true
    private var renderedVideoEpoch = -1
    private var wasAnimating = false
    private var artworkRefreshAt = 0L

    override fun onOpticalBackdropChanged() { surfaceDirty = true }
    override fun onOpticalRendererConfigurationChanged() { surfaceDirty = true }
    override fun onOpticalSurfaceFrameInvalidated() { surfaceDirty = true }
    override fun shouldQueueOpticalRenderFromUi(animating: Boolean): Boolean? {
        if (!host.hasWindowFocus() || host.windowVisibility != View.VISIBLE) return false
        val draw = surfaceDirty || animating || wasAnimating ||
            (videoSampler.frame(host)?.epoch ?: -1) != renderedVideoEpoch ||
            SystemClock.uptimeMillis() >= artworkRefreshAt
        wasAnimating = animating
        return if (draw) null else false
    }
    override fun onOpticalSurfaceFrameRendered(): Boolean {
        surfaceDirty = false
        renderedVideoEpoch = videoSampler.frame(host)?.epoch ?: -1
        artworkRefreshAt = SystemClock.uptimeMillis() + 250L
        return false
    }
    private var compact = false
    private var hadDecoder = false
    private var sceneFrame = Long.MIN_VALUE
    private val decoderPath = HashSet<View>()
    private var frameViews: List<View> = emptyList()
    private var frameRoot: ViewGroup? = null
    private val sharedGlass get() = host.config.glassmioEnabled && host.config.liquidGlassEnabled &&
        !host.config.solidBarEnabled

    override fun logDiagnostic(message: String) = android.util.Log.i("YouTubeGlassDiag", message).let { }

    private var pivot: YouTubePivotBinding? = null
    private var pivotRetryAt = 0L
    private var lastPivotProbe: ViewGroup? = null

    private fun bindPivot(source: ViewGroup? = host.adapterNavigationSource): YouTubePivotBinding? {
        if (source == null) { pivot = null; return null }
        pivot?.takeIf { it.matches(source) }?.let { return it }
        val now = SystemClock.uptimeMillis()
        if (lastPivotProbe === source && pivot == null && now < pivotRetryAt) return null
        lastPivotProbe = source
        pivotRetryAt = now + 250L
        return YouTubePivotBinding.resolve(source).also { pivot = it }
    }

    override fun isNavigationEntryAvailable(index: Int): Boolean = bindPivot()?.entry(index) != null

    override fun feedCollapsePage(host: GlassHostLayout): FeedCollapsePage? =
        if (bindPivot()?.selected() == 0 && canDrawNavigation()) HOME_COLLAPSE_PAGE else null

    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int =
        bindPivot(source)?.selected() ?: host.adapterSelectedIndex

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        // Revalidate the current cell against its role before dispatching.
        val verified = source?.let(YouTubePivotBinding::resolve) ?: return false
        pivot = verified
        val target = verified.entry(index)?.cell ?: return false
        if (!target.isAttachedToWindow || !target.isEnabled || !target.hasOnClickListeners()) return false
        if (!target.performClick()) return false
        onNavigationSelectionRequested(index, slotCount, SystemClock.uptimeMillis())
        return true
    }

    // A feed video can touch only the padded edge of the moving lens.
    // Keep the rest of the feed underneath it. Shorts owns the entire player.
    override fun skipLiveBackdrop(selectedIndex: Int): Boolean =
        (!sharedGlass || selectedIndex == 1) && videoBackdrop() != null

    override fun updateBackdropRendererMode(host: GlassHostLayout): Boolean {
        val videoReady = !sharedGlass && canDrawNavigation() && videoBackdrop() != null
        host.disableOpticalSurfaceNativeBlurForAdapter()
        if (videoReady) host.enableOpticalSurfaceRendererForAdapter()
        else host.disableOpticalSurfaceRendererForAdapter()
        return true
    }

    override fun opticalSurfaceVisibleDuringTransition(hostVisibility: Int, hostAlpha: Float): Boolean =
        canDrawNavigation() && hostVisibility == View.VISIBLE && hostAlpha > 0.001f

    override fun requestVideoBackdrop(host: GlassHostLayout) {
        val pageAllowed = host.currentPageAllowsNavigation()
        if (!host.hasWindowFocus() || host.windowVisibility != View.VISIBLE) { videoSampler.pause(); return }
        val folded = this.host.usesFeedCollapseGeometry
        if (compact != folded) {
            compact = folded
            videoSampler.recheckOverlap()
            surfaceDirty = true
            sceneFrame = Long.MIN_VALUE
        }
        val shorts = this.host.adapterSelectedIndex == 1
        val player = shortsLayout.player
        videoSampler.request(this.host, pageAllowed && canDrawNavigation() && (!shorts || player != null),
            if (shorts) player else null)
        val decoder = videoBackdrop() != null
        if (decoder != hadDecoder) {
            hadDecoder = decoder
            sceneFrame = Long.MIN_VALUE
            surfaceDirty = true
            this.host.onGlasmioTextureFrame()
        }
    }

    override fun videoBackdrop(): AppVideoBackdrop? = videoSampler.frame(host)

    override fun onHostFrame(host: View) {
        val allowed = canDrawNavigation()
        bottomGradient.update(allowed)
        watchPlayer.avoidBar(host, allowed && this.host.config.enabled)
        searchLayout.update(host.rootView, YouTubeSearchPage.active(host.rootView))
        // Resume the existing full-rate probe on a native page redraw rather
        // than increasing the sampling rate of genuinely idle pages.
        if (host.rootView.isDirty) contentMovingUntil = SystemClock.uptimeMillis() + 120L
        updateBackdropRendererMode(this.host)
    }

    override fun onHostFocusLost() {
        decoderPath.clear()
        frameViews = emptyList()
        frameRoot = null
        hadDecoder = false
        sceneFrame = Long.MIN_VALUE
        videoSampler.pause()
    }

    override fun onHostWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) { surfaceDirty = true; host.postInvalidateOnAnimation() }
    }

    override fun syncVisibilityCompanion(host: View, selectedIndex: Int): Boolean {
        bottomGradient.update(canDrawNavigation())
        return false // Keep the shared optical Surface synchronization.
    }

    override fun pauseBackdropWork(host: View): Boolean =
        !host.hasWindowFocus() || host.windowVisibility != View.VISIBLE

    private fun canDrawNavigation(): Boolean {
        if (YouTubeSearchPage.active(host.rootView)) return false
        var context: Context? = host.context
        while (context is ContextWrapper) {
            if (context is Activity) return !context.isInPictureInPictureMode
            val next = context.baseContext
            if (next === context) break
            context = next
        }
        return true
    }

    override fun beforeHostDraw(host: View, source: ViewGroup?): Boolean = canDrawNavigation()
    override fun drawsNavigationContent(): Boolean = canDrawNavigation()
    override fun includeNavigationInIndicatorScene(surfaceActive: Boolean): Boolean = true
    override fun navigationOpticalMixEnabled(): Boolean = host.adapterNavigationAnimationRunning
    override fun drawForeground(
        canvas: Canvas,
        frame: io.github.offlineglass.hook.adapters.AdapterNavigationFrame,
        selectionPath: android.graphics.Path,
        drawSource: () -> Unit,
    ): Boolean {
        if (frame.navigationOpticalMix <= 0f || selectionPath.isEmpty || !host.adapterNavigationAnimationRunning) {
            drawSource()
            return true
        }
        fun drawHalf(inside: Boolean, alpha: Float = 1f) {
            val save = canvas.save()
            if (inside) canvas.clipPath(selectionPath) else canvas.clipOutPath(selectionPath)
            tabsRenderer.opticalSelected = inside
            val layer = if (alpha < 0.999f) canvas.saveLayerAlpha(
                0f, 0f, frame.width.toFloat(), frame.height.toFloat(),
                (alpha * 255f).toInt().coerceIn(0, 255),
            ) else -1
            try { drawSource() } finally {
                if (layer >= 0) canvas.restoreToCount(layer)
                tabsRenderer.opticalSelected = null
                canvas.restoreToCount(save)
            }
        }
        drawHalf(inside = false)
        val residual = (1f - frame.navigationOpticalMix).coerceIn(0f, 1f)
        if (residual > 0f) drawHalf(inside = true, alpha = residual)
        return true
    }
    override fun hostChromeAlpha(host: View, selectedIndex: Int): Float =
        if (canDrawNavigation()) 1f else 0f
    override fun allowsHostTouch(): Boolean =
        host.hasWindowFocus() && navigationVisible() && !YouTubeDrawerPage.active(host.rootView)

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        if (!canDrawNavigation()) return
        val binding = bindPivot()
        val scale = frame.iconScale * frame.extraScale
        frame.enabledIndices.forEachIndexed { visual, index ->
            val cx = 4f * frame.density + (visual + .5f) * frame.artworkSlotWidth
            val cy = frame.height / 2f
            frame.drawFeedArtwork(canvas, visual, index, cx) {
                val caption = if (frame.iconOnly) 0f else frame.labelFraction(index)
                val optical = if (frame.glasmio) host.drawingNavigationForIndicatorOptics
                else tabsRenderer.opticalSelected ?: if (host.drawingNavigationForIndicatorOptics) {
                    if (frame.feedCollapseActive) index == frame.selectedIndex
                    else host.isNavigationSlotInsideIndicator(cx, cy)
                } else null
                // Glasmio clips a complete accent pass to its moving lens.
                val tint = frame.accentColor.takeIf { frame.glasmio && optical == true && index != 2 && index != 4 }
                val drawn = binding != null && tabsRenderer.drawSlot(canvas, binding,
                    index, cx, cy, scale, host.config, optical, frame.darkGlass,
                    frame.iconOnly, frame::localizeNavigationLabel, caption, tint)
                if (!drawn) {
                    val iconY = cy - 8f * frame.density * caption
                    drawFallbackGlyph(canvas, index, cx, iconY, 44f * frame.density * scale, frame.darkGlass, tint)
                    if (caption > 0f) {
                        val paint = badgePaint.apply {
                            color = if (frame.darkGlass) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                            style = Paint.Style.FILL; textAlign = Paint.Align.CENTER
                            textSize = frame.textSize * frame.scaledDensity
                            alpha = (255f * caption).toInt()
                        }
                        canvas.drawText(frame.localizeNavigationLabel(listOf("首页", "Shorts", "发布", "订阅", "我").getOrElse(index) { "" }),
                            cx, cy + 19f * frame.density, paint)
                    }
                }
            }
        }
    }

    override fun drawFixedNavigationSlot(
        canvas: Canvas, index: Int, selectedIndex: Int, dark: Boolean,
        centerX: Float, centerY: Float, boxSize: Float,
    ): Boolean {
        val binding = bindPivot() ?: return true
        val source = binding.source
        val scale = boxSize / min(source.width / host.adapterSlotCount.toFloat(), source.height.toFloat()).coerceAtLeast(1f)
        val opticalState = tabsRenderer.opticalSelected ?: if (host.drawingNavigationForIndicatorOptics) {
            host.isNavigationSlotInsideIndicator(centerX, centerY)
        } else null
        val drawn = canDrawNavigation() && tabsRenderer.drawSlot(canvas, binding,
            index, centerX, host.height / 2f, scale, host.config, opticalState, dark,
            host.config.iconOnly || host.config.bottomBarIconOnly,
            { label ->
                if (host.config.localizeNavigationLabels)
                    io.github.offlineglass.hook.adapters.NavigationLabelLocalization.localize("youtube", label)
                else label
            })
        if (!drawn) drawFallbackGlyph(canvas, index, centerX, host.height / 2f, boxSize, dark)
        return true
    }

    override fun drawAppBadgeOverlay(canvas: Canvas, host: View, contentScale: Float) {
        if (!canDrawNavigation()) return
        if (!isNavigationEntryAvailable(2)) return
        val action = this.host.animatedNavigationLayout()?.takeIf { it.actionIndex == 2 && it.actionSize > 0f } ?: return
        drawPublishGlyph(canvas, action.actionLeft + action.actionSize / 2f,
            action.actionCenterY(host.height.toFloat()), action.actionSize, false)
    }

    private fun drawPublishGlyph(canvas: Canvas, cx: Float, cy: Float, box: Float, dark: Boolean) {
        val paint = glyphPaint.apply {
            color = android.graphics.Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = (box * .045f).coerceAtLeast(1.5f)
            strokeCap = Paint.Cap.ROUND
        }
        val arm = box * .18f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, paint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, paint)
    }

    private fun drawFallbackGlyph(canvas: Canvas, index: Int, cx: Float, cy: Float, box: Float, dark: Boolean, tint: Int? = null) {
        val size = (box * .28f).coerceAtLeast(9f)
        val paint = glyphPaint.apply {
            color = tint ?: if (dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            style = Paint.Style.STROKE; strokeWidth = (box * .055f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        when (index) {
            0 -> {
                val path = glyphPath.apply {
                    rewind()
                    moveTo(cx-size, cy-size*.05f); lineTo(cx, cy-size); lineTo(cx+size, cy-size*.05f)
                    lineTo(cx+size*.72f, cy-size*.05f); lineTo(cx+size*.72f, cy+size)
                    lineTo(cx+size*.2f, cy+size); lineTo(cx+size*.2f, cy+size*.32f)
                    lineTo(cx-size*.2f, cy+size*.32f); lineTo(cx-size*.2f, cy+size)
                    lineTo(cx-size*.72f, cy+size); lineTo(cx-size*.72f, cy-size*.05f); close()
                }
                paint.style = Paint.Style.FILL; canvas.drawPath(path, paint)
            }
            1 -> {
                val path = glyphPath.apply {
                    rewind()
                    moveTo(cx-size*.7f, cy-size); cubicTo(cx+size*.6f, cy-size*1.2f, cx-size*.7f, cy-size*.1f, cx+size*.65f, cy-size*.08f)
                    cubicTo(cx-size*.45f, cy+size*.1f, cx+size*.7f, cy+size*1.15f, cx-size*.65f, cy+size)
                }
                canvas.drawPath(path, paint)
            }
            3 -> {
                val r = size*.8f
                canvas.drawRect(cx-r, cy-r*.7f, cx+r, cy+r*.7f, paint)
                val play = glyphPath.apply { rewind(); moveTo(cx-size*.22f, cy-size*.38f); lineTo(cx+size*.43f, cy); lineTo(cx-size*.22f, cy+size*.38f); close() }
                paint.style = Paint.Style.FILL; canvas.drawPath(play, paint)
            }
            4 -> {
                canvas.drawCircle(cx, cy-size*.35f, size*.42f, paint)
                canvas.drawArc(cx-size, cy-size*.05f, cx+size, cy+size*1.2f, 185f, 170f, false, paint)
            }
        }
    }

    // Use the host parent as a transparent scene when a decoder is present.
    // Drawing the window background over that decoder would erase its pixels.
    override val backdropSceneViewsAreDescendants = true
    override fun resolveBackdropScene(host: View): View? =
        if (sharedGlass && hadDecoder) host.parent as? ViewGroup else null

    override fun backdropSceneViews(content: ViewGroup, hostIndex: Int): List<View> {
        val root = host.parent as? ViewGroup ?: return emptyList()
        val end = root.indexOfChild(host)
        if (end <= 0) return emptyList()
        val frame = host.drawingTime
        if (frame > 0 && frame == sceneFrame && root === frameRoot) return frameViews
        val safe = ArrayList<View>()
        // The shared renderer already tracks SurfaceView attach/detach and
        // reconstructs their ancestors. No per-row walk on ordinary feed frames.
        val retained = sharedGlass && io.github.offlineglass.hook.glasmio.SurfaceSafeScene.canReplay()
        if (retained && hadDecoder) videoSampler.decoderPathInto(decoderPath) else decoderPath.clear()
        var remaining = 4096
        // Never retain a RenderNode whose descendants include a SurfaceView
        // compositor hole or a TextureView external texture. Split such a
        // branch into safe siblings, retaining Android's native draw order.
        fun collect(view: View, depth: Int): Boolean {
            if (--remaining < 0 || depth > 40) return true
            if (view === host || view === host.adapterNavigationSource ||
                view is io.github.offlineglass.hook.adapters.AdapterOwnedOverlay ||
                view is GlassHostLayout) return true
            if (view.visibility != View.VISIBLE || view.alpha <= 0.001f) return false
            if (view is SurfaceView || view is TextureView) return true
            val start = safe.size
            // Recycled holders stop being video branches as soon as the
            // player leaves. A lifetime split discarded the feed background.
            var split = false
            if (view is ViewGroup && (!retained || view in decoderPath)) {
                for (index in 0 until view.childCount) {
                    if (remaining <= 0) return true
                    if (collect(view.getChildAt(index), depth + 1)) split = true
                }
            }
            if (!split) {
                while (safe.size > start) safe.removeAt(safe.lastIndex)
                safe += view
            }
            return split
        }
        for (index in 0 until end) collect(root.getChildAt(index), 0)
        sceneFrame = frame
        frameRoot = root
        frameViews = safe
        return safe
    }

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int, surfaceColor: () -> Int,
    ) {
        val previousPlayer = shortsLayout.player
        shortsLayout.update(this.host, enabled && this.host.adapterSelectedIndex == 1)
        if (previousPlayer !== shortsLayout.player) {
            videoSampler.invalidatePage()
            surfaceDirty = true
            this.host.clearLiveBackdropForAdapter()
            this.host.postInvalidateOnAnimation()
        }
    }

    private val nativeBottomBounds = Rect()
    private fun nativeBottomVisible(): Boolean {
        val source = host.adapterNavigationSource ?: return false
        // YouTube may leave the PivotBar visible with just a few pixels of
        // inset while its actual row and all tab cells have collapsed to zero.
        return source.isAttachedToWindow && bindPivot(source)?.hasVisibleCell(nativeBottomBounds) == true
    }

    private var watchPanel: View? = null
    private var watchWindow: View? = null
    private var watchPanelId = 0
    private var nextWatchProbeAt = 0L

    private fun expandedWatchPageVisible(root: View): Boolean {
        if (root.width <= 0 || root.height <= 0) return false
        if (root !== watchWindow) {
            watchWindow = root
            watchPanelId = 0
            watchPanel = null
            nextWatchProbeAt = 0L
        }
        val now = SystemClock.uptimeMillis()
        val current = watchPanel
        val stale = current != null && (!current.isAttachedToWindow || current.rootView !== root ||
            current.id != watchPanelId)
        if (stale || now >= nextWatchProbeAt && current?.isShown != true) {
            if (watchPanelId == 0) watchPanelId =
                root.resources.getIdentifier("watch_panel", "id", host.context.packageName)
            watchPanel = if (watchPanelId != 0) root.findViewById(watchPanelId) else null
            nextWatchProbeAt = now + 100L
        }
        val panel = watchPanel ?: return false
        return panel.isShown && panel.getGlobalVisibleRect(nativeBottomBounds) &&
            nativeBottomBounds.height() > root.height / 3
    }

    override fun retainNavigationWhenNativeRowHidden(selectedIndex: Int): Boolean {
        // The shared feed fold only runs in portrait. A retained Home tab
        // under fullscreen playback must not override a hidden native row.
        val root = host.rootView
        return host.config.feedScrollCollapse && selectedIndex == 0 && root.width <= root.height &&
            feedCollapsePage(host) != null && !expandedWatchPageVisible(root)
    }

    // The pivot can remain laid out behind the video. Veto the visibility
    // target, leaving the artwork available for the shared exit animation.
    private fun navigationVisible(): Boolean =
        canDrawNavigation() && !watchPlayer.landscapeActive(host.rootView) && (nativeBottomVisible() ||
            retainNavigationWhenNativeRowHidden(host.adapterSelectedIndex))

    override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?): Boolean = navigationVisible()
    override fun forceNavigationBarImmersed(host: GlassHostLayout): Boolean? =
        if (YouTubeSearchPage.active(host.rootView)) false else null

    override fun suppressNativeChrome(source: ViewGroup?) {
        source ?: return
        fun clearBackground(view: View) {
            if (view.background != null) view.background = null
            if (view.backgroundTintList != null) view.backgroundTintList = null
        }
        clearBackground(source)
        if (source.isHorizontalFadingEdgeEnabled) source.isHorizontalFadingEdgeEnabled = false
        if (source.isHorizontalScrollBarEnabled) source.isHorizontalScrollBarEnabled = false
        (source.parent as? ViewGroup)?.let(::clearBackground)
        // Preserve the native reverse-child traversal without a stack and a
        // Pair allocation for every pivot descendant on every frame.
        fun suppress(view: View, depth: Int) {
            if (view !== source && (view is android.widget.Button || view.isClickable)) {
                clearBackground(view)
                if (view.foreground != null) view.foreground = null
            }
            if (view is ViewGroup && depth < 5) {
                for (index in view.childCount - 1 downTo 0) suppress(view.getChildAt(index), depth + 1)
            }
        }
        suppress(source, 0)
    }

    override fun transformNavigationSnapshot(
        source: ViewGroup,
        snapshot: Bitmap,
        slotCount: Int,
    ): Bitmap? {
        val content = (0 until source.childCount).asSequence()
            .map(source::getChildAt)
            .firstOrNull { it.width >= source.width * 0.9f && it.height in 1 until source.height }
            ?: return null
        if (snapshot.height <= content.height || snapshot.width != content.width) return null
        val top = content.top.coerceIn(0, snapshot.height - content.height)
        return runCatching { Bitmap.createBitmap(snapshot, 0, top, snapshot.width, content.height) }
            .onSuccess {
                XposedBridge.log(
                    "[OfflineGlass][YouTubeDiag] trim snapshot ${snapshot.height}->${it.height} " +
                        "row=${source.height} content=${content.height}",
                )
            }
            .getOrNull()
    }

    override fun onNavigationSnapshotReady(snapshot: Bitmap, slotCount: Int) {
        if (snapshot.isRecycled || snapshot.width <= 0 || snapshot.height <= 0 || slotCount <= 0) {
            badgeRects = emptyList()
            return
        }
        runCatching {
            val width = snapshot.width
            val height = snapshot.height
            val pixels = IntArray(width * height)
            snapshot.getPixels(pixels, 0, width, 0, 0, width, height)
            val slotWidth = width.toFloat() / slotCount
            badgeRects = (0 until slotCount).map { slot ->
                val left = (slot * slotWidth).toInt().coerceIn(0, width - 1)
                val right = ((slot + 1) * slotWidth).toInt().coerceIn(left + 1, width)
                var minX = Int.MAX_VALUE
                var minY = Int.MAX_VALUE
                var maxX = -1
                var maxY = -1
                for (y in 0 until height) {
                    val rowOffset = y * width
                    for (x in left until right) {
                        val pixel = pixels[rowOffset + x]
                        if (pixel ushr 24 < 200) continue
                        if ((pixel ushr 16 and 0xFF) >= 170 &&
                            (pixel ushr 8 and 0xFF) <= 110 && (pixel and 0xFF) <= 110
                        ) {
                            if (x < minX) minX = x
                            if (y < minY) minY = y
                            if (x > maxX) maxX = x
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (maxX < minX || maxY < minY) null
                else RectF(minX.toFloat(), minY.toFloat(), maxX + 1f, maxY + 1f)
            }
        }.onFailure { error ->
            badgeRects = emptyList()
            XposedBridge.log("[OfflineGlass][YouTubeDiag] badge scan failed: $error")
        }
    }

    override fun drawNavigationSnapshotOverlay(
        canvas: Canvas,
        frame: AdapterNavigationFrame,
        snapshot: Bitmap?,
    ) {
        val bitmap = snapshot?.takeUnless(Bitmap::isRecycled) ?: return
        if (frame.width <= 0 || frame.height <= 0 || badgeRects.isEmpty()) return
        val sourceWidth = bitmap.width.toFloat()
        val sourceHeight = bitmap.height.toFloat()
        val nativeSlotWidth = sourceWidth / frame.slotCount.coerceAtLeast(1)
        val slotWidth = frame.artworkSlotWidth
        val pad = 4f * frame.density
        for ((visualIndex, index) in frame.enabledIndices.withIndex()) {
            val badge = badgeRects.getOrNull(index) ?: continue
            val scale = min(slotWidth / nativeSlotWidth, frame.height / sourceHeight).coerceAtLeast(0.0001f)
            val sourceCenterX = (index + 0.5f) * nativeSlotWidth
            val targetCenterX = pad + (visualIndex + 0.5f) * slotWidth
            val dx = targetCenterX - sourceCenterX * scale
            val dy = (frame.height - sourceHeight * scale) / 2f
            val left = pad + visualIndex * slotWidth
            val right = left + slotWidth
            val centerX = (left + right) / 2f
            val savedSlot = frame.beginFeedArtwork(canvas, visualIndex, index, centerX)
            if (savedSlot < 0) continue
            canvas.clipRect(left, 0f, right, frame.height.toFloat())
            canvas.scale(frame.extraScale, frame.extraScale, centerX, frame.height / 2f)
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            val src = Rect(badge.left.toInt(), badge.top.toInt(), badge.right.toInt(), badge.bottom.toInt())
            canvas.drawBitmap(bitmap, src, badge, badgePaint)
            canvas.restoreToCount(savedSlot)
        }
    }

    override fun onHostDetached() {
        bottomGradient.release()
        pivot = null
        tabsRenderer.clear()
        shortsLayout.restore()
        videoSampler.dispose()
        resetPageState()
    }

    override fun dispose() {
        host.removeOnLayoutChangeListener(resize)
        bottomGradient.release()
        pivot = null
        tabsRenderer.clear()
        shortsLayout.restore()
        videoSampler.dispose()
        resetPageState()
        badgeRects = emptyList()
    }

    private fun resetPageState() {
        decoderPath.clear()
        sceneFrame = Long.MIN_VALUE
        frameRoot = null
        frameViews = emptyList()
        compact = false
        hadDecoder = false
        watchPlayer.clear()
        windowWidth = 0
        windowHeight = 0
        watchPanel = null
        watchWindow = null
        watchPanelId = 0
        nextWatchProbeAt = 0L
    }

    private companion object {
        val HOME_COLLAPSE_PAGE = FeedCollapsePage(0)
    }
}

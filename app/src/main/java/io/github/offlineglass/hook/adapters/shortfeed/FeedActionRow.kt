package io.github.offlineglass.hook.adapters.shortfeed

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AdapterBarLayout
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.hook.symmetricGlassSideMarginPx
import io.github.offlineglass.hook.navigation.EdgeNavigationCollapse
import io.github.offlineglass.rendering.GlassButtonPressFeedback
import kotlin.math.roundToInt

/** The two lenses share a decoder but must not consume each other's frame clock. */
internal interface FeedTextureSource {
    fun onActionFrame(host: GlassHostLayout) {}
    val actionTexture: TextureView?
    fun actionScene(content: ViewGroup, hostIndex: Int): List<View>
}

/** One surface per active feed. No player hooks, additional video sampling or copied bitmaps. */
internal class FeedActionRow(
    private val family: FeedFamily,
    private val pageChanged: ((GlassHostLayout) -> Boolean)? = null,
    private val previewVisible: ((GlassHostLayout) -> Boolean)? = null,
) {
    private var binding: FeedRailBinding? = null
    private val pages = FeedPagerRails(family)
    var ownerRevision = 0
        private set
    private var surface: Surface? = null
    private var retryAt = 0L
    private var scope: View? = null
    private var misses = 0
    private var lastLift = 0
    private var keepUntil = 0L
    private var nextNeighborProbe = 0L
    private var revealStart = -1L
    private var handoffPending = false
    private var wasPreview = false
    private var incoming: FeedRailBinding? = null
    private var artworkAlpha = 1f
    private val seek = FeedSeekGesture()
    private val trackPosition = IntArray(2)
    private var seekTrack: View? = null

    fun hitsTrack(event: MotionEvent, track: View): Boolean {
        val layer = surface ?: return false
        if (!track.isShown || !track.isAttachedToWindow || track.rootView !== layer.rootView) return false
        val padding = (16f * track.resources.displayMetrics.density).roundToInt()
        track.getLocationOnScreen(trackPosition)
        return FeedSeekGesture.contains(event.rawX, event.rawY, trackPosition[0], trackPosition[1],
            track.width, track.height, padding)
    }

    fun observeSeek(event: MotionEvent, track: View?) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endSeek()
                val layer = surface ?: return
                if (!layer.isShown || binding == null || track == null || !track.isShown ||
                    track.rootView !== layer.rootView || !track.isAttachedToWindow) return
                // The native drag padding may overlap the top of an action.
                // Never cancel an actual button's DOWN during the next traversal.
                layer.getLocationOnScreen(trackPosition)
                if (event.rawY >= trackPosition[1]) return
                val slop = android.view.ViewConfiguration.get(track.context).scaledTouchSlop
                val padding = (16f * track.resources.displayMetrics.density).roundToInt()
                track.getLocationOnScreen(trackPosition)
                seek.begin(event.rawX, event.rawY, trackPosition[0], trackPosition[1], track.width,
                    track.height, padding, slop)
                if (seek.holding(event.eventTime, false)) seekTrack = track
            }
            MotionEvent.ACTION_MOVE -> if (seekTrack != null) seek.move(event.rawX, event.rawY)
            MotionEvent.ACTION_UP -> if (seekTrack != null) {
                seek.finish(event.eventTime)
                surface?.bar?.postInvalidateDelayed(FeedSeekGesture.RECOVERY_MS + 1)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> endSeek()
        }
    }

    private fun endSeek() {
        seekTrack = null
        seek.reset()
    }

    fun retainingSeek(): Boolean {
        val track = seekTrack ?: return false
        val layer = surface
        if (layer != null && layer.bar.config.horizontalFeedActions && track.isAttachedToWindow &&
            track.rootView === layer.rootView && layer.hasWindowFocus() &&
            seek.holding(SystemClock.uptimeMillis(), track.isPressed) && binding?.ownsSeek(track) == true) return true
        endSeek()
        return false
    }

    fun setArtworkAlpha(alpha: Float) {
        artworkAlpha = alpha
        surface?.setArtworkAlpha(alpha)
    }

    /** The sheet owns input; keep the pager's views parked and its caption wide. */
    fun suspendForOverlay() {
        endSeek()
        revealStart = -1L
        handoffPending = false
        surface?.suspendInput()
        binding?.slots?.forEach { it.conceal() }
        retryAt = 0L
        keepUntil = 0L
    }
    // One decoder band for the two lenses. Keep the union stable throughout
    // the animation so a paused frame never acquires a moving crop boundary.
    val captureRise: Int get() = surface?.captureRise ?: 0
    // Keep the native layout reservation constant while the row moves into
    // the gap between the compact lenses. Coordinates are relative to the bar.
    val expandedRise: Int get() =
        if (binding == null && keepUntil == 0L) 0 else surface?.expandedRise ?: 0
    val rowTop: Int get() = surface?.let { it.top - it.bar.top } ?: 0

    fun update(bar: GlassHostLayout, enabled: Boolean, scene: View? = bar.parent as? View,
               pager: ViewGroup? = if (family == FeedFamily.TIKTOK) scene as? ViewGroup else null): Int {
        if (!enabled || !bar.config.enabled || !bar.config.horizontalFeedActions || scene == null ||
            bar.width == 0 || bar.height == 0 || bar.parent !is FrameLayout) {
            clear()
            return 0
        }
        if (scope !== scene || surface?.let { it.bar !== bar || it.parent !== bar.parent } == true) {
            clear()
            scope = scene
        }
        val now = SystemClock.uptimeMillis()
        // During scrubbing the native column is intentionally invisible. Its
        // attached holder still owns the last artwork. Android keeps this
        // pointer stream with the seek delegate until UP or cancellation.
        if (retainingSeek()) {
            lastLift = surface?.present(1f, seeking = true) ?: 0
            return lastLift
        }
        // Only a measured scene can satisfy the rail's geometry contract.
        // Never spend cold retries or schedule a wake-up on a zero-size shell.
        if (binding == null && incoming == null && !pages.active && keepUntil == 0L &&
            (scene.width <= 0 || scene.height <= 0)) return 0
        if (pager != null) {
            if (!pages.active && (binding != null || incoming != null)) {
                incoming?.release()
                incoming = null
                unbind()
            }
            val next = pages.resolve(pager, now, binding)
            if (next == null) {
                if (binding != null) {
                    ownerRevision++
                    surface?.hide()
                    binding = null
                    keepUntil = now + 180L
                    bar.postInvalidateDelayed(181L)
                }
                if (now < keepUntil) return lastLift
                keepUntil = 0L
                return 0
            }
            if (next !== binding) {
                if (!attach(bar, next)) return 0
                keepUntil = 0L
            }
            lastLift = surface?.present(pages.opacity, pages.interactive) ?: 0
            return lastLift
        }
        if (pages.active) {
            pages.clear()
            binding = null
            surface?.hide()
            keepUntil = 0L
            retryAt = 0L
            misses = 0
        }
        val previous = binding
        if (previous != null && keepUntil == 0L && (!previous.valid(scene) || previous.recordArrived(now))) {
            // Disconnect touches immediately, but don't expose the native column
            // while the new holder is still measuring its children.
            surface?.hide()
            keepUntil = now + 220L
            retryAt = 0
        }
        if (previous == null || keepUntil != 0L) {
            val preview = previewVisible?.invoke(bar) == true
            if (pageChanged?.invoke(bar) == true || (wasPreview && !preview)) {
                // The negative result belongs to the old page. Still require
                // the normal unique rail, slot metrics and window validation.
                retryAt = 0L
                misses = 0
            }
            wasPreview = preview
            if (preview) handoffPending = true
            val reservation = if (now < keepUntil) lastLift else 0
            if (now < retryAt && (now < keepUntil || previous == null)) return reservation
            // A live/ad page may have no previous column. Park the incoming one
            // before it gains input and revalidate ownership at the midpoint.
            val candidate = incoming
            if (candidate != null) {
                if (candidate.parkIncoming(scene) && candidate.pageCoverage < .5f) return reservation
                candidate.release()
                incoming = null
            }
            val next = FeedRailBinding.resolve(scene, family,
                allowIncoming = family == FeedFamily.DOUYIN && previous == null) ?: run {
                if (now >= keepUntil && previous != null) {
                    unbind()
                    keepUntil = 0L
                }
                val delay = when {
                    now < keepUntil -> 32L
                    misses < 2 -> 64L
                    misses < 4 -> 240L
                    else -> 1000L
                }
                retryAt = now + delay
                if (now < keepUntil || ++misses <= 4) bar.postInvalidateDelayed(delay + 1L)
                return reservation
            }
            misses = 0
            keepUntil = 0L
            if (next.pageCoverage < .5f) {
                if (next.parkIncoming(scene)) incoming = next
                return reservation
            }
            // Never animate a cold bind, a record arriving or a normal rail
            // replacement. A live-to-post handoff may already be fully landed.
            revealStart = if (handoffPending && previous == null) now else -1L
            handoffPending = false
            wasPreview = false
            previous?.release()
            if (!attach(bar, next)) return 0
            nextNeighborProbe = 0
        } else if (previous.needsNeighborProbe() && now >= nextNeighborProbe) {
            previous.probeNeighbor(scene, family)
            nextNeighborProbe = now + 48L
        }
        binding?.parkNeighbor(scene)
        binding?.layoutCaption(now)
        var opacity = 1f
        if (previewVisible != null) {
            val current = binding ?: return 0
            // Keep the panel solid when both cells provide actions. When
            // leaving for a rail-less page, follow the actual drag in either
            // direction, ending at the dominant-holder handoff threshold.
            if (current.neighbor == null && current.pageCoverage < .99f &&
                (revealStart >= 0L || previewVisible.invoke(bar))) {
                val t = (current.pageCoverage * 2f - 1f).coerceIn(0f, 1f)
                opacity = t * t * (3f - 2f * t)
            }
            if (revealStart >= 0L) {
                val t = ((now - revealStart) / 100f).coerceIn(0f, 1f)
                opacity = minOf(opacity, 1f - (1f - t) * (1f - t))
                if (t < 1f) bar.postInvalidateOnAnimation() else revealStart = -1L
            }
        }
        lastLift = surface?.present(opacity) ?: 0
        return lastLift
    }

    private fun attach(bar: GlassHostLayout, next: FeedRailBinding): Boolean {
        var branch: View = next.rail
        while (branch.parent !== bar.parent) branch = branch.parent as? View ?: return false
        val layer = surface ?: Surface(bar, family).also {
            surface = it
            it.setArtworkAlpha(artworkAlpha)
            (bar.parent as FrameLayout).addView(it, FrameLayout.LayoutParams(1, 1))
        }
        layer.bind(next, branch)
        binding = next
        ownerRevision++
        return true
    }

    private fun unbind() {
        surface?.hide()
        if (pages.active) pages.clear() else binding?.release()
        binding = null
    }

    fun clear() {
        endSeek()
        incoming?.release()
        incoming = null
        if (scope == null && surface == null) return
        scope = null
        retryAt = 0
        unbind()
        misses = 0
        keepUntil = 0
        revealStart = -1L
        handoffPending = false
        wasPreview = false
        lastLift = 0
        surface?.let { layer ->
            // Detach may be running inside the parent's child iteration.
            val owner = layer.parent as? ViewGroup
            if (!layer.bar.isAttachedToWindow || owner?.isAttachedToWindow != true)
                android.os.Handler(android.os.Looper.getMainLooper()).post { owner?.removeView(layer) }
            else owner.removeView(layer)
        }
        surface = null
    }

    private class Surface(val bar: GlassHostLayout, family: FeedFamily) : FrameLayout(bar.context),
        AdapterOwnedOverlay, AppNavigationState {
        private var scene: View? = null
        private var sources: List<View> = emptyList()
        private var rail: FeedRailBinding? = null
        private var lastConfig = bar.config
        private var frameTexture: TextureView? = null
        private var frameTimestamp = Long.MIN_VALUE
        private var recordedVideoEpoch = -1
        private var recordedScene = false
        private var nativeScene: View? = null
        private val panel = GlassHostLayout(context, lastConfig, 1, nativeSelectionReliable = false,
            navigationSource = null, sliderEnabled = false, adapterOverride = RowAdapter(this, bar),
            externalNavigationConfig = true,
            managesWindowNavigationInsets = false)
        private val ink = Artwork(context, family)
        private val indices = listOf(0)
        private var dock: AdapterBarLayout? = null
        override fun animatedBarLayout(base: AdapterBarLayout?, width: Int, height: Int) = dock ?: base
        fun setArtworkAlpha(alpha: Float) { ink.alpha = alpha }
        fun suspendInput() {
            if (visibility != INVISIBLE) {
                visibility = INVISIBLE
                ink.cancel()
            }
        }
        private val d = resources.displayMetrics.density
        var captureRise = 0
            private set
        var expandedRise = 0
            private set
        init {
            clipChildren = false
            clipToPadding = false
            panel.isClickable = false
            panel.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(panel, LayoutParams(-1, -1, android.view.Gravity.TOP or android.view.Gravity.LEFT))
            addView(ink, LayoutParams(-1, -1))
        }

        fun bind(next: FeedRailBinding, source: View) {
            if (rail !== next) ink.cancel()
            scene = source
            sources = listOf(source)
            recordedScene = false
            rail = next
            ink.slots = next.slots
            ink.invalidate()
            panel.invalidate()
        }

        private var interactive = false
        private var heldArtwork = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean =
            interactive && super.dispatchTouchEvent(event)

        fun present(opacity: Float, hasOwner: Boolean = true, seeking: Boolean = false): Int {
            val current = rail ?: return 0
            if (!hasOwner && interactive) ink.cancel()
            interactive = hasOwner
            if (lastConfig !== bar.config) {
                lastConfig = bar.config
                panel.syncAdapterConfig(lastConfig)
            }
            val side = symmetricGlassSideMarginPx(bar, d)
            val full = (parent as View).width - 2 * side
            val expanded = minOf(56f * d, full / current.slots.size.toFloat())
            val gap = 8f * d
            val layout = if (bar.usesFeedCollapseGeometry) bar.animatedNavigationLayout() else null
            val ref = bar.left + bar.bottomBarReferenceLeftOffset
            val action = layout != null && layout.actionSize > 0f
            val compact = if (action) bar.feedCompactActionSize() else EdgeNavigationCollapse.compactHeight(bar.height.toFloat(), d)
            val start = ref + (layout?.compactMainWidth ?: 0f) + gap
            val end = ref + bar.bottomBarReferenceWidth - (if (action) compact + gap else 0f)
            val bottom = if (layout == null) 0f else if (action) layout.actionBottomY(bar.height.toFloat())
                else layout.mainBottomY(bar.height.toFloat())
            val p = if (compact > 0 && end - start > compact) layout?.collapseProgress ?: 0f else 0f
            val lift = FeedActionGeometry.lift(expanded, gap, p)
            ink.fold = p
            val x = (side + (start - side) * p).roundToInt()
            val y = bar.top - lift + ((bottom - compact) * p).roundToInt()
            val w = (full + (end - start - full) * p).roundToInt()
            val h = (expanded + (compact - expanded) * p).roundToInt()
            if (w <= h || h <= 0) {
                current.slots.forEach { it.restore() }
                visibility = INVISIBLE
                captureRise = 0
                expandedRise = 0
                return 0
            }
            expandedRise = (expanded + gap).roundToInt()
            captureRise = if (y < bar.top) expandedRise else 0
            // The touch host and ink follow the painted shape. The much heavier
            // composition keeps one measured envelope, including the first frame.
            val fixed = lastConfig.glassmioEnabled && lastConfig.liquidGlassEnabled &&
                !lastConfig.solidBarEnabled
            val pw = if (fixed) maxOf(full, w) else w
            val ph = if (fixed) maxOf(expanded.roundToInt(), compact.roundToInt(), h) else h
            val child = panel.layoutParams
            val envelopeChanged = child.width != pw || child.height != ph
            if (envelopeChanged) {
                child.width = pw
                child.height = ph
                forceLayout()
            }
            val shapeChanged = fixed != (dock != null) || (fixed &&
                (envelopeChanged || width != w || height != h || dock?.collapseProgress != p))
            if (shapeChanged) {
                panel.pivotX = w * .5f
                panel.pivotY = h * .5f
                dock = if (!fixed) null else AdapterBarLayout(w.toFloat(), pw.toFloat(), 0f, -1, indices,
                    localMainOptics = true, collapseProgress = p, mainHeight = h.toFloat(),
                    anchoredMainBottom = h.toFloat())
            }
            // The parent can re-layout for native caption or video changes. Do
            // not let its layout pass restore the original 1x1 placeholder.
            val params = layoutParams as LayoutParams
            params.width = w
            params.height = h
            params.leftMargin = x
            params.topMargin = y
            params.gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
            if (width != w || height != h || isLayoutRequested) {
                measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
            if (width != w || height != h || left != x || top != y || isLayoutRequested)
                layout(x, y, x + w, y + h)
            if (shapeChanged) panel.refreshAnimatedBarGeometry()
            translationY = if (seeking) 0f else bar.translationY
            translationZ = bar.z
            alpha = if (seeking) 1f else bar.alpha * opacity
            visibility = if (seeking || bar.isShown && alpha > .01f) VISIBLE else INVISIBLE
            var redrawInk = heldArtwork && !seeking
            heldArtwork = seeking
            for (slot in current.slots) {
                slot.conceal()
                if (seeking) continue
                if (slot.refreshArt() || (if (ink.fold >= 1f) slot.iconBand ?: slot.view else slot.view).isDirty)
                    redrawInk = true
            }
            if (redrawInk) ink.invalidate()
            return lift
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            ink.drawFeedback(canvas)
        }

        fun hide() {
            visibility = INVISIBLE
            captureRise = 0
            ink.cancel()
            ink.slots = emptyList()
            scene = null
            nativeScene = null
            frameTexture = null
            frameTimestamp = Long.MIN_VALUE
            sources = emptyList()
            rail = null
        }

        override fun onDetachedFromWindow() {
            rail?.release()
            ink.cancel()
            super.onDetachedFromWindow()
        }

        override fun onHostFrame(host: View) {
            (bar.appNavigationState as? FeedTextureSource)?.onActionFrame(panel)
        }
        override fun videoBackdrop() = bar.appNavigationState?.videoBackdrop()
        override val blocksBackdropSampling get() = bar.appNavigationState?.blocksBackdropSampling == true
        override fun forceLiveBackdropFrame(selectedIndex: Int): Boolean {
            val texture = (bar.appNavigationState as? FeedTextureSource)?.actionTexture
            val stamp = if (texture == null) Long.MIN_VALUE else
                runCatching { texture.surfaceTexture?.timestamp }.getOrNull() ?: Long.MIN_VALUE
            if (texture === frameTexture && stamp == frameTimestamp) return false
            frameTexture = texture
            frameTimestamp = stamp
            return true
        }
        override fun onLiveBackdropRecorded(selectedIndex: Int) {
            if (!recordedScene) panel.invalidate()
            recordedScene = true
        }
        override fun outerBackdropNeedsRecord(backdrop: android.graphics.Bitmap?, width: Int, height: Int,
                                             hasDisplayList: Boolean): Boolean? =
            if (!hasDisplayList || recordedVideoEpoch != (videoBackdrop()?.epoch ?: -1)) true else null
        override fun onOuterBackdropRecorded(backdrop: android.graphics.Bitmap?, width: Int, height: Int) {
            recordedVideoEpoch = videoBackdrop()?.epoch ?: -1
        }
        // Use the bar's filtered native scene, never the bar's cropped pixels. The
        // horizontal lens records its own window offset, even during a fold.
        override fun resolveBackdropScene(host: View): View? {
            nativeScene = bar.appNavigationState?.resolveBackdropScene(bar)
            return nativeScene ?: scene
        }
        override fun glasmioTextureRoot(host: View) = bar.appNavigationState?.glasmioTextureRoot(bar)
        override val backdropSceneViewsAreDescendants = true
        override fun backdropSceneViews(content: ViewGroup, hostIndex: Int): List<View>? {
            val state = bar.appNavigationState
            if (state is FeedTextureSource) return state.actionScene(content, hostIndex)
            if (state?.backdropSceneViewsAreDescendants == true)
                return state.backdropSceneViews(content, hostIndex)
            return if (nativeScene == null) sources else null
        }
        override fun surfaceTintFraction() = bar.appNavigationState?.surfaceTintFraction() ?: 1f
        override fun emptyGlasmioSceneColor(dark: Boolean) = bar.appNavigationState?.emptyGlasmioSceneColor(dark)
        override val allowsSoftwareBackdropCapture = false
        override fun suppressRedrawnSource() = false
        override fun drawsNavigationContent() = false
        override fun allowsHostTouch() = false
        override fun forceDarkMode(selectedIndex: Int) = bar.isDarkGlass()
        override fun pauseBackdropWork(host: View) = rail == null || !isShown
    }

    private class RowAdapter(private val state: AppNavigationState, private val bar: GlassHostLayout) : TargetAdapter {
        // Delegate optics only. Selection, navigation taps and window insets belong to the bar.
        private val material = TargetAdapterRegistry.forPackage(bar.context.packageName)
        override val usesShortVideoTint get() = material?.usesShortVideoTint == true
        override fun absoluteBarOpacity(config: GlassConfig) = material?.absoluteBarOpacity(config)
        override fun surfaceOpacityScale(config: GlassConfig) = material?.surfaceOpacityScale(config) ?: 1f
        override fun glassSurfaceFillColor(dark: Boolean, selectedIndex: Int, defaultColor: Int) =
            material?.glassSurfaceFillColor(dark, bar.adapterSelectedIndex, defaultColor) ?: defaultColor
        override val secondaryBlurScale get() = material?.secondaryBlurScale ?: 1f
        override val restingOpticalMix get() = material?.restingOpticalMix
        override val suppressPlatformElevation get() = material?.suppressPlatformElevation == true
        override val panelHighlightFollowsAllThemes get() = material?.panelHighlightFollowsAllThemes == true
        override val featheredInnerPanelHighlight get() = material?.featheredInnerPanelHighlight != false
        override val panelShadowBlurDp get() = material?.panelShadowBlurDp
        override val panelShadowAlphaScale get() = material?.panelShadowAlphaScale ?: 1f
        override val allowsSystemBackgroundBlur get() = material?.allowsSystemBackgroundBlur != false
        override val hasPerFrameScene get() = material?.hasPerFrameScene == true
        override val forceCompositorFrames get() = material?.forceCompositorFrames == true
        override val retainsExistingBackdropRenderNode get() = material?.retainsExistingBackdropRenderNode == true
        override fun backdropBlurEffect(radius: Float) =
            material?.backdropBlurEffect(radius) ?: super.backdropBlurEffect(radius)
        override val key = "shortfeed-actions"
        override val ownsNavigationDrawing = true
        override val ownsHostLayout = true
        override val contentAncestorMaxDepth = 0
        override val skipNavigationSnapshot = true
        override val keepNavigationSourceVisible = true
        override val preserveNativeSourceMetrics = true
        override val managesNativeTabVisibility = true
        override val skipBackdropStableDelay = true
        override val allowRenderNodeRefresh = true
        override fun normalizeConfig(config: GlassConfig) = config.copy(detachedPublish = false, hiddenMask = 0)
        override fun createNavigationState(context: Context) = state
    }

    private class Artwork(context: Context, family: FeedFamily) : View(context) {
        private val douyin = family == FeedFamily.DOUYIN
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var followMark: View? = null
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        var slots: List<RailSlot> = emptyList()
        private val edge = Path()
        private val feedback by lazy { GlassButtonPressFeedback(parent as View) }
        private val mapping = Matrix()
        private var pressedTarget: View? = null
        private var lastTime = 0L
        private fun cx(index: Int) = FeedActionGeometry.center(width, height, slots.size, index)
        var fold = 0f
            set(value) {
                if (value == field) return
                field = value
                invalidate()
            }
        private fun centerY(slot: RailSlot) =
            if (slot.iconEnd == slot.height.toFloat()) slot.centerY
            else slot.centerY + (slot.iconCenter - slot.centerY) * fold

        private fun baseScale(slot: RailSlot): Float {
            val spacing = (width - height) / (slots.size - 1).toFloat()
            val full = minOf(height * .90f / slot.height, spacing * .96f / slot.span)
            if (fold == 0f || slot.iconEnd == slot.height.toFloat()) return full
            val compact = minOf(height * .84f / slot.iconEnd, spacing * 1.08f / slot.span, full * 1.24f)
            return full + (compact - full) * fold
        }

        private fun scale(slot: RailSlot) = baseScale(slot) * FeedActionGeometry.foldedScale(fold)

        private fun badgeScale(slot: RailSlot) = FeedActionGeometry.followScale(baseScale(slot), fold)

        private fun portraitSize(slot: RailSlot, image: View): Float {
            val cover = slots.last()
            val desired = if (cover !== slot && cover.imageDiameter > 0)
                cover.imageDiameter * scale(cover) else (slot.author?.imageDiameter ?: image.width) * scale(slot)
            return FeedActionGeometry.portraitDiameter(desired, height,
                (slot.author?.badge?.height ?: 0) * badgeScale(slot))
        }

        private fun drawPart(canvas: Canvas, view: View, x: Float, y: Float, zoom: Float, opacity: Float) {
            if (opacity <= 0f || zoom <= 0f) return
            val checkpoint = canvas.save()
            try {
                canvas.translate(x, y)
                canvas.scale(zoom, zoom)
                canvas.translate(-view.width * .5f, -view.height * .5f)
                if (opacity < 1f) canvas.saveLayerAlpha(0f, 0f, view.width.toFloat(), view.height.toFloat(),
                    (255f * opacity).roundToInt())
                view.draw(canvas)
            } finally { canvas.restoreToCount(checkpoint) }
        }

        private fun drawAuthor(canvas: Canvas, slot: RailSlot): Boolean {
            val author = slot.author ?: return false
            val image = author.image?.takeIf { it.width > 0 && it.isShown } ?: return false
            val diameter = portraitSize(slot, image)
            drawPart(canvas, image, cx(0), height * .5f, diameter / author.imageDiameter.coerceAtLeast(1), image.alpha)
            val mark = author.badge
            val owner = author.target
            if (mark != null && owner != null && mark.isShown) {
                drawPart(canvas, mark, cx(0), FeedActionGeometry.followCenter(height, diameter),
                    badgeScale(slot), mark.alpha * owner.alpha)
            }
            return true
        }

        // Resolve the native target once per pointer stream. Replaying the whole row's
        // touch coordinates here would still hit the old, much wider follow rectangle.
        private fun authorTarget(slot: RailSlot, x: Float, y: Float): View? {
            val author = slot.author ?: return null
            val image = author.image?.takeIf { it.width > 0 && it.isShown } ?: return null
            val diameter = portraitSize(slot, image)
            val mark = author.badge
            val owner = author.target
            val zoom = badgeScale(slot)
            if (mark != null && owner != null && mark.isShown && mark.alpha * owner.alpha > .01f &&
                FeedActionGeometry.withinBadge(x - cx(0), y - FeedActionGeometry.followCenter(height, diameter),
                    minOf(mark.width, mark.height) * zoom * .5f + if (douyin) 2f * resources.displayMetrics.density else 0f)) {
                // Douyin parks the entire native rail outside the viewport. A replayed
                // MotionEvent still reports the glass row's raw coordinates, which the
                // native follow hit test can reject. Only a confirmed tap invokes it.
                if (douyin && owner.isEnabled && owner.hasOnClickListeners()) {
                    followMark = mark
                    downX = x
                    downY = y
                    moved = false
                    return owner
                }
                mapping.setScale(1f / zoom, 1f / zoom)
                mapping.postTranslate(mark.left + mark.width*.5f - x / zoom, mark.top + mark.height*.5f - y / zoom)
                return owner
            }
            val inverse = author.imageDiameter.coerceAtLeast(1) / diameter
            mapping.setScale(inverse, inverse)
            mapping.postTranslate(image.width*.5f - x * inverse, image.height*.5f - y * inverse)
            return image
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            edge.rewind()
            edge.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), h*.5f, h*.5f, Path.Direction.CW)
        }
        override fun onDraw(canvas: Canvas) {
            for (i in slots.indices) {
                val slot = slots[i]
                if (i == 0 && drawAuthor(canvas, slot)) continue
                val zoom = scale(slot)
                val band = slot.iconBand
                if (band != null && fold >= 1f) {
                    // Replay the native icon only. A negatively offset count can
                    // otherwise leak into the row even after clipping at its seam.
                    if (band.visibility == View.VISIBLE) drawPart(canvas, band, cx(i) + slot.bandOffsetX * zoom,
                        height * .5f + slot.bandOffsetY * zoom, zoom, band.alpha)
                    continue
                }
                val checkpoint = canvas.save()
                try {
                    canvas.translate(cx(i), height * .5f)
                    canvas.scale(zoom, zoom)
                    canvas.translate(-slot.center, -centerY(slot))
                    val end = slot.height + (slot.iconEnd - slot.height) * fold
                    canvas.clipRect(slot.center - slot.span*.5f, 0f, slot.center + slot.span*.5f, end)
                    slot.view.draw(canvas)
                } finally { canvas.restoreToCount(checkpoint) }
            }
        }
        fun drawFeedback(canvas: Canvas) = feedback.drawLight(canvas, edge)
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (slots.isEmpty()) return false
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val index = ((cx(0) - event.x) * (slots.size - 1) / (width - height))
                    .roundToInt().coerceIn(slots.indices)
                val slot = slots[index]
                followMark = null
                pressedTarget = authorTarget(slot, event.x, event.y) ?: run {
                    val zoom = scale(slot)
                    mapping.setScale(1f / zoom, 1f / zoom)
                    mapping.postTranslate(slot.center - cx(index) / zoom,
                        FeedActionGeometry.nativeTouchOffset(centerY(slot), height, zoom))
                    // Keep the entire stream in one coordinate system, including the padded ends.
                    val local = floatArrayOf(event.x, event.y)
                    mapping.mapPoints(local)
                    mapping.postTranslate(local[0].coerceIn(slot.center - slot.span*.32f, slot.center + slot.span*.32f) - local[0],
                        local[1].coerceIn(slot.touchTop, slot.touchBottom) - local[1])
                    slot.view
                }
                lastTime = event.downTime
                feedback.press(event.x / width, event.y / height)
            }
            val target = pressedTarget ?: return false
            val mark = followMark
            if (mark != null) {
                val dx = event.x - downX
                val dy = event.y - downY
                if (event.pointerCount != 1 || dx * dx + dy * dy > slop * slop) moved = true
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    pressedTarget = null
                    followMark = null
                    val author = slots.firstOrNull()?.author
                    val click = !moved && event.actionMasked == MotionEvent.ACTION_UP &&
                        author?.target === target && author?.badge === mark && mark.parent === target &&
                        mark.isShown && mark.alpha * target.alpha > .01f && target.isEnabled && target.hasOnClickListeners()
                    feedback.release(click)
                    if (click) target.performClick()
                }
                return true
            }
            val copy = MotionEvent.obtain(event)
            try {
                copy.transform(mapping)
                target.dispatchTouchEvent(copy)
            } finally { copy.recycle() }
            if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_UP) {
                pressedTarget = null
                feedback.release(event.actionMasked == MotionEvent.ACTION_UP)
            }
            invalidate()
            return true
        }
        fun cancel() {
            val target = pressedTarget ?: return
            pressedTarget = null
            if (followMark != null) {
                followMark = null
                feedback.reset()
                return
            }
            val cancel = MotionEvent.obtain(lastTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { target.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            feedback.reset()
        }
    }
}

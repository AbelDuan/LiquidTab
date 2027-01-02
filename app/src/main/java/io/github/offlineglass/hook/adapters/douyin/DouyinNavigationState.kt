package io.github.offlineglass.hook.adapters.douyin

import io.github.offlineglass.hook.adapters.shortfeed.TallVideoFill
import io.github.offlineglass.hook.adapters.shortfeed.FeedChromeDelay

import io.github.offlineglass.hook.adapters.shortfeed.FeedActionRow
import io.github.offlineglass.hook.adapters.shortfeed.FeedFamily
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.AppVideoBackdrop
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.navigation.FeedCollapsePage

/** All per-host Douyin navigation and page state lives with the Douyin adapter. */
internal class DouyinNavigationState(context: Context) : AppNavigationState {
    override val reserveContactHairline = true
    private val haloPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        color = android.graphics.Color.argb(28, 255, 255, 255)
    }
    private var haloDensity = 0f
    override fun drawPanelEdgeGlow(canvas: Canvas, path: Path, density: Float) {
        if (density != haloDensity) {
            haloDensity = density
            haloPaint.strokeWidth = 0.8f * density
            haloPaint.setShadowLayer(18f * density, 0f, 0f, android.graphics.Color.argb(45, 255, 255, 255))
        }
        // The supplied path includes both surfaces when the action is detached.
        canvas.drawPath(path, haloPaint)
    }

    private val renderer = DouyinNavigationRenderer(context)
    override fun glasmioArtworkNormal(index: Int, dark: Boolean) = renderer.normalTint(index, dark)
    override fun glasmioArtworkAccent(index: Int, dark: Boolean) = renderer.selectedTint(index, dark)
    private val actionPage = DouyinActionPage()
    private val feedEdges = DouyinFeedEdges()
    private val actionBounds = android.graphics.Rect()
    private val actionRow = FeedActionRow(FeedFamily.DOUYIN, ::actionPageChanged) { host ->
        DouyinLiveMaskHooks.previewVisible(host.rootView, actionBounds)
    }

    // Called only while the row is missing. A live preview can have no action
    // column for minutes. Its negative cache must not survive a vertical swipe.
    private fun actionPageChanged(host: GlassHostLayout): Boolean {
        val root = host.rootView
        val pager = DouyinFeedViewport.actionPager(root, actionBounds)
        var page: View? = null
        var settled = false
        var incoming: View? = null
        if (pager != null) {
            for (i in 0 until pager.childCount) {
                val child = pager.getChildAt(i)
                if (!child.isShown || child.alpha <= .01f || child.height < pager.height * .6f ||
                    !child.getGlobalVisibleRect(actionBounds) || actionBounds.width() < pager.width * .75f) continue
                if (actionBounds.height() <= pager.height * .5f) {
                    incoming = child
                    continue
                }
                if (page != null) return false
                page = child
                settled = actionBounds.height() >= minOf(pager.height, child.height) - 2
            }
        }
        return actionPage.changed(page, settled, host.usesFeedCollapseGeometry, incoming)
    }
    private val pageController = DouyinPageController(context)
    fun observeSeek(event: android.view.MotionEvent) {
        actionRow.observeSeek(event, if (feedSelected && event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
            pageController.activeTrack else null)
    }
    private val videoSampler = DouyinVideoSampler(context, pageController::logDiagnostic)
    private var outerRecordedVideoEpoch = Int.MIN_VALUE
    private var outerRecordedBackdrop: Bitmap? = null
    private var outerRecordedWidth = 0
    private var outerRecordedHeight = 0
    private var outerRecordedSamplingBlocked = false
    private var chromeRoot = java.lang.ref.WeakReference<View>(null)
    override val blocksBackdropSampling: Boolean get() = pageController.shopPageActive
    override fun pauseBackdropWork(host: View): Boolean =
        (!host.isShown || host.alpha <= 0.001f) &&
            (commentSheetVisible(host.rootView) || pageController.profilePageActive() ||
                pageController.messageComposerVisible(host.rootView) || DouyinSidebarPages.isVisible(host.rootView))

    // The shared host retains its outer RenderNode while the live view scene is
    // active. The player's frame is painted into that node by value, so
    // a new video frame must invalidate the node even though the view tree and
    // the host's ordinary backdrop bitmap have not changed. The indicator
    // records every frame independently; without this policy only it moves.
    override fun outerBackdropNeedsRecord(
        backdrop: Bitmap?, width: Int, height: Int, hasDisplayList: Boolean,
    ): Boolean = !hasDisplayList ||
        outerRecordedVideoEpoch != (videoSampler.snapshot()?.epoch ?: -1) ||
        outerRecordedBackdrop !== backdrop ||
        outerRecordedWidth != width || outerRecordedHeight != height ||
        outerRecordedSamplingBlocked != blocksBackdropSampling

    override fun onOuterBackdropRecorded(backdrop: Bitmap?, width: Int, height: Int) {
        outerRecordedVideoEpoch = videoSampler.snapshot()?.epoch ?: -1
        outerRecordedBackdrop = backdrop
        outerRecordedWidth = width
        outerRecordedHeight = height
        outerRecordedSamplingBlocked = blocksBackdropSampling
    }

    private val dimDelay = FeedChromeDelay()
    private var dimmed = false
    private var inkOpacity = 1f
    private var inkFade: android.animation.ValueAnimator? = null
    override fun glasmioArtworkKey(): Any = renderer.badges.key
    override fun glasmioArtworkOpacity() = inkOpacity
    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        if (frame.glasmio || inkOpacity == 1f) {
            renderer.draw(canvas, frame)
            return
        }
        val save = canvas.saveLayerAlpha(0f, 0f, frame.width.toFloat(), frame.height.toFloat(),
            (inkOpacity * 255f + .5f).toInt())
        try { renderer.draw(canvas, frame) } finally { canvas.restoreToCount(save) }
    }

    private fun updateInk(host: GlassHostLayout, tab: Int) {
        val folded = host.config.feedScrollCollapse && host.usesFeedCollapseGeometry &&
            (host.animatedNavigationLayout()?.collapseProgress ?: 0f) >= .999f
        if (!folded) dimDelay.reset()
        val next = folded && dimDelay.elapsed(android.os.SystemClock.uptimeMillis(),
            if (tab == 0) sampledHomeChannel ?: tab else tab, host.config.douyinCollapseSeconds,
            host::postInvalidateDelayed) >= 0
        if (dimmed == next) return
        dimmed = next
        inkFade?.cancel()
        inkFade = android.animation.ValueAnimator.ofFloat(inkOpacity, if (next) FeedChromeDelay.BOTTOM_DIM else 1f).apply {
            duration = if (next) 220L else 160L
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener {
                inkOpacity = it.animatedValue as Float
                actionRow.setArtworkAlpha(inkOpacity)
                host.invalidate()
            }
            start()
        }
    }

    override fun logDiagnostic(message: String) = pageController.logDiagnostic(message)
    override fun requestVideoBackdrop(host: GlassHostLayout) =
        videoSampler.request(host, host.currentPageAllowsNavigation(), blocksBackdropSampling || pageController.grouponPageActive,
            actionRow.captureRise)
    override fun videoBackdrop(): AppVideoBackdrop? = videoSampler.snapshot()
    override fun pageAllowsNavigation(root: View?): Boolean =
        !pageController.messageComposerVisible(root) && !DouyinProfilePages.isVisible(root, entering = true) &&
            !DouyinSidebarPages.isVisible(root) && !commentSheetVisible(root)

    private fun commentSheetVisible(root: View?): Boolean =
        root?.let(DouyinCommentLayoutHooks::visibleSheet) != null

    private var nativeFeedRowHidden = false

    private var feedSelected = false
    private var resumeFeed = false
    override fun skipNavigationExitAnimation(root: View?): Boolean {
        if (feedSelected && !DouyinSidebarPages.isVisible(root) &&
            !pageController.messageComposerVisible(root)) {
            resumeFeed = true
            if (!actionRow.retainingSeek() || pageController.fastForwardActive ||
                !pageAllowsNavigation(root)) actionRow.suspendForOverlay()
            return true
        }
        return pageController.messageComposerVisible(root) || commentSheetVisible(root) ||
            (nativeFeedRowHidden && pageAllowsNavigation(root))
    }

    override fun consumeImmediateNavigationEntrance(root: View?): Boolean {
        val fromChat = root?.let(DouyinChatInsets::consumeImmediateEntrance) == true
        val resume = resumeFeed && feedSelected
        resumeFeed = false
        return fromChat || resume
    }

    override fun onImmediateNavigationEntrance(host: GlassHostLayout) {
        if (feedSelected && pageAllowsNavigation(host.rootView)) updateActions(host)
    }

    private fun updateActions(host: GlassHostLayout,
                              covered: Boolean = DouyinListPages.coversFeed(host.rootView, actionBounds)) {
        if (!host.config.horizontalFeedActions) return actionRow.clear()
        val root = host.rootView
        if (covered) return actionRow.suspendForOverlay()
        actionRow.update(host, true, pager = DouyinFeedViewport.actionPager(root, actionBounds))
    }

    override fun drawForeground(
        canvas: Canvas,
        frame: AdapterNavigationFrame,
        selectionPath: Path,
        drawSource: () -> Unit,
    ): Boolean {
        renderer.drawForeground(canvas, frame, selectionPath, drawSource)
        return true
    }

    override fun forceNavigationBarImmersed(host: io.github.offlineglass.hook.GlassHostLayout) =
        !pageController.requiresNativeNavigationFit(host.rootView)

    private var dwellSampleAt = -200L
    private var sampledHomeChannel: String? = null
    private var topBinding: DouyinTopBarBinding? = null
    private var collapsePage: FeedCollapsePage? = null
    private var gestureContent: java.lang.ref.WeakReference<View> = java.lang.ref.WeakReference(null)

    override fun feedCollapsePage(host: GlassHostLayout): FeedCollapsePage? {
        val root = host.rootView
        if (nativeFeedRowHidden || pageController.fastForwardActive || !pageAllowsNavigation(root)) return null
        val tab = host.adapterSelectedIndex
        if (tab != 0) return collapsePage(tab, null, videoFeed = tab == 1)
        val now = android.os.SystemClock.uptimeMillis()
        if (now - dwellSampleAt >= 200L) {
            dwellSampleAt = now
            sampledHomeChannel = runCatching {
                val binding = topBinding ?: DouyinTopBarBinding.shared(host.context.classLoader).also { topBinding = it }
                binding.state()?.current
            }.getOrNull() ?: sampledHomeChannel
        }
        return collapsePage(sampledHomeChannel ?: tab,
            host.config.douyinCollapseSeconds.coerceIn(15, 120) * 1_000L, videoFeed = true)
    }

    private fun collapsePage(key: Any, dwellMs: Long?, videoFeed: Boolean): FeedCollapsePage {
        val cached = collapsePage
        if (cached?.key == key && cached.dwellMs == dwellMs) return cached
        return FeedCollapsePage(key, dwellMs, collapseOnScroll = true, retainOnHide = videoFeed,
            expandOnScroll = false)
            .also { collapsePage = it }
    }

    override fun feedCollapseGestureScene(): View? = gestureContent.get()

    override fun onHostFrame(host: View) {
        val panel = host as? GlassHostLayout ?: return
        if (panel.config.enabled && !commentSheetVisible(host.rootView)) {
            pageController.updateMessageViewport(panel)
        }
    }

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        if (index != DouyinTopBar.SEARCH_INDEX || host !is GlassHostLayout ||
            !host.config.enabled || !host.config.douyinDetachedSearch) return false
        return when (host.adapterSelectedIndex) {
            0, 1 -> DouyinTopBar.openSearch(host.rootView)
            3 -> DouyinPageSearch.open(host.rootView, messages = true)
            4 -> DouyinPageSearch.open(host.rootView, messages = false) || DouyinTopBar.openSearch(host.rootView)
            else -> false
        }
    }

    private val videoFill = TallVideoFill()

    override fun onHostPreDraw(
        host: View,
        source: ViewGroup?,
        selected: () -> Int,
        enabled: Boolean,
        
        density: Float,
        barHeightPx: Int,
        surfaceColor: () -> Int,
    ) {
        // Freeze homepage reservations while the native drawer owns the
        // viewport. Visibility still uses the shared animated exit/entry path.
        val root = host.rootView
        renderer.badges.sync(if (enabled) source else null, host)
        val selectedTab = selected()
        // Use the existing native row visibility signal on the feed.
        nativeFeedRowHidden = source != null && source.isAttachedToWindow &&
            source.rootView === root && !source.isShown && selectedTab == 0
        if (chromeRoot.get() !== root) {
            actionPage.reset()
            chromeRoot = java.lang.ref.WeakReference(root)
            (host as? GlassHostLayout)?.let(pageController::bindMessageHandoff)
            gestureContent = java.lang.ref.WeakReference(root.findViewById(android.R.id.content))
            sampledHomeChannel = null
            dwellSampleAt = -200L
            DouyinCommentLayoutHooks.markHome(root)
        }
        feedSelected = enabled && selectedTab in 0..1
        if (!feedSelected) resumeFeed = false
        val comment = commentSheetVisible(root)
        val fill = feedSelected && !comment && host is GlassHostLayout && host.config.enabled && host.config.tallVideoFill
        if (fill) videoFill.sync(DouyinPlayerTextureHooks.detailTexture(host), root, true)
        else videoFill.clear()
        val listVisible = feedSelected && !comment && DouyinListPages.coversFeed(root, actionBounds)
        if (feedSelected && !comment)
            pageController.observeFeedHandoff(root, listVisible, listVisible && actionBounds.width() < root.width)
        if (feedSelected && (comment || ((nativeFeedRowHidden || (!host.isShown && resumeFeed)) &&
                (pageController.fastForwardActive || !actionRow.retainingSeek())) ||
                !pageAllowsNavigation(root))) {
            if (host is GlassHostLayout && host.config.horizontalFeedActions) actionRow.suspendForOverlay()
            else actionRow.clear()
        } else if (host is GlassHostLayout) {
            updateInk(host, selectedTab)
            if (feedSelected) updateActions(host, listVisible) else actionRow.clear()
        }
        if (comment) {
            if (host is GlassHostLayout) feedEdges.update(host, feedSelected, covered = true)
            return
        }
        if (enabled) DouyinTopBar.recoverAttachedRow(root)
        (host as? io.github.offlineglass.hook.GlassHostLayout)?.let(DouyinTopBar::observeBottomHost)
        val drawer = DouyinSidebarPages.isVisible(root)
        if (!drawer) {
            pageController.update(host, barHeightPx, actionRow.expandedRise, actionRow.rowTop, actionRow.ownerRevision)
            renderer.lightMall = selectedTab == 0 && pageController.shopPageActive &&
                (DouyinTopBar.lightContent(root) ?: (host is GlassHostLayout && !host.isDarkGlass()))
        }
        if (host is GlassHostLayout) {
            feedEdges.update(host, feedSelected, drawer || nativeFeedRowHidden ||
                pageController.fastForwardActive || pageController.profilePageActive())
        }
    }

    override fun onHostDetached() {
        renderer.badges.clear()
        videoFill.clear()
        inkFade?.cancel()
        inkFade = null
        dimmed = false
        inkOpacity = 1f
        actionRow.setArtworkAlpha(1f)
        dimDelay.reset()
        resumeFeed = false
        feedSelected = false
        actionPage.reset()
        actionRow.clear()
        feedEdges.clear()
        nativeFeedRowHidden = false
        DouyinBottomDecorations.restore(chromeRoot.get())
        pageController.dispose()
        videoSampler.dispose()
    }
}



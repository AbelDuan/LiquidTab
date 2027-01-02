package io.github.offlineglass.hook.adapters.xhs

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.ViewGroup
import android.view.View
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.roundToInt
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay

/** Xiaohongshu's five fixed slots; middle publish action is drawn, not a page label. */
internal class XhsNavigationState(host: GlassHostLayout) : AppNavigationState {
    private var lastActionScan = Long.MIN_VALUE
    private val messageViewport = XhsMessageViewport()
    private val homeViewport = XhsHomeViewport()
    private val pageCommit = XhsPageCommit()
    private val bottomGradient = XhsBottomGradient()
    private val renderer = XhsNavigationRenderer()
    private val feedCollapse = XhsFeedCollapse(renderer, host)
    private val nativeTabs = XhsBottomTabs()

    internal val collapseProgress: Float get() = feedCollapse.progress
    internal fun expandNavigation() = feedCollapse.expand()

    internal fun glasmioArtwork(source: ViewGroup?) = nativeTabs.bind(source)?.artwork().orEmpty()

    override fun confirmCommittedSelection(source: ViewGroup?, slotCount: Int): Int? =
        if (slotCount == 5) pageCommit.visibleTab() ?: nativeTabs.bind(source)?.selectedPage() else null

    override fun animatedBarLayout(
        base: io.github.offlineglass.hook.adapters.AdapterBarLayout?, width: Int, height: Int,
    ) = feedCollapse.layout(base, width, height)

    override fun indicatorHorizontalGeometry(center: Float, width: Float) = feedCollapse.indicator(center, width)

    override fun onNavigationTabSwitched(index: Int, slotCount: Int, now: Long) = feedCollapse.pauseInput()

    override fun onHostDetached() {
        restoreFloatingActions()
        pageCommit.clear()
        messageViewport.restore()
        feedCollapse.detach(reset = false)
        nativeTabs.clear()
    }

    override fun onHostWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            pageCommit.cancel()
            feedCollapse.pauseInput()
        }
    }

    override fun pageAllowsNavigation(root: View?): Boolean? =
        if (XhsSidebar.progress(root) > 0f) false else null

    override fun interceptNavigationTouch(host: View, event: android.view.MotionEvent): Boolean? =
        if (XhsSidebar.progress(host) > 0f) true else feedCollapse.intercept(host, event)

    /**
     * Xiaohongshu swaps palettes through XYSkinManager instead of the window
     * theme, so theme and background probes report light on a dark feed and
     * the bottom bar would be the only light glass on the page. Its own skin
     * answers for every host of the app, not just the top bar.
     */
    override fun resolveAutoDarkMode(host: View) = XhsTopTheme.dark(host.context)

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int, surfaceColor: () -> Int,
    ) {
        if (enabled) homeViewport.update(host.rootView) else homeViewport.restore()
        pageCommit.bind(homeViewport.pages)
        val page = if (enabled) pageCommit.visibleTab() ?: selected() else -1
        val bar = host as? GlassHostLayout
        if (bar != null && page >= 0 && page != bar.selectedIndex && bar.config.hiddenMask and (1 shl page) == 0) {
            bar.invalidate()
        }
        feedCollapse.update(host, enabled, page)
        bottomGradient.update(host, enabled)
        if (page == 3 && bar != null) messageViewport.update(homeViewport.pages, bar)
        else messageViewport.restore()
    }

    private fun isRecyclerList(view: View): Boolean {
        return XhsTopBinding.isRecycler(view)
    }

    override fun dispose() {
        pageCommit.clear()
        feedCollapse.detach(reset = false)
        nativeTabs.clear()
        bottomGradient.clear()
        homeViewport.restore()
        messageViewport.restore()
        restoreFloatingActions()
    }

    private fun restoreFloatingActions() {
        lastActionScan = Long.MIN_VALUE
        for ((view, base) in xhsFloatingActionBaseTranslations) view.translationY = base
        xhsFloatingActionBaseTranslations.clear()
    }
    private val xhsFloatingActionBaseTranslations = java.util.WeakHashMap<View, Float>()
    private val actionHostPosition = IntArray(2)
    private val actionPosition = IntArray(2)
    private var diagnosticTapGeneration = 0

    private fun pagerIndex(view: View): Int? =
        runCatching { view.javaClass.getMethod("getCurrentItem").invoke(view) as? Int }.getOrNull()

    private fun pagerCount(view: View): Int? = runCatching {
        val adapter = view.javaClass.getMethod("getAdapter").invoke(view) ?: return null
        adapter.javaClass.getMethod("getCount").invoke(adapter) as? Int
    }.getOrNull()

    private fun diagnosticPager(host: View): View? {
        val queue = ArrayDeque<View>()
        queue.add(host.rootView)
        var result: View? = null
        repeat(600) {
            val view = queue.removeFirstOrNull() ?: return result
            if (view is ViewGroup && view.javaClass.name == SCROLLABLE_PAGER_CLASS &&
                view.isShown && (pagerCount(view) ?: -1) in 4..5 && pagerIndex(view) != null) {
                if (result != null) return null
                result = view
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) queue.add(view.getChildAt(i))
        }
        return null
    }

    private fun observePagerCommit(pager: View, index: Int, previous: Int) {
        val target = if (pagerCount(pager) == 4 && index > 2) index - 1 else index
        if (target == previous || !pager.isHardwareAccelerated) return
        val generation = ++diagnosticTapGeneration
        val observer = pager.viewTreeObserver
        if (!observer.isAlive) return
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (generation != diagnosticTapGeneration || pagerIndex(pager) == target) {
                    if (observer.isAlive) observer.removeOnPreDrawListener(this)
                    if (generation == diagnosticTapGeneration && pager.isShown && observer.isAlive) {
                        observer.registerFrameCommitCallback {
                            if (generation == diagnosticTapGeneration && pagerIndex(pager) == target &&
                                pager.isShown && android.os.Trace.isEnabled()) {
                                android.os.Trace.beginSection("LiquidTab.Xhs.PagerCommitCandidate.$index")
                                android.os.Trace.endSection()
                            }
                        }
                    }
                }
                return true
            }
        }
        observer.addOnPreDrawListener(listener)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        }, 1800L)
    }
    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        pageCommit.cancel()
        if (XhsSidebar.progress(host) > 0f) return false
        val tabs = nativeTabs.bind(source ?: (host as? ViewGroup)?.getChildAt(0) as? ViewGroup)
        if (index == XhsSearch.INDEX) {
            val page = pageCommit.visibleTab() ?: tabs?.selectedPage() ?: (host as? GlassHostLayout)?.selectedIndex
            XhsSearch.openFromBottomBar(host, page == XhsBottomTabs.STORE)
            return false
        }
        val tabBar = tabs?.bar ?: return false
        val target = tabs.entry(index) ?: return false
        pageCommit.bind(homeViewport.pages)
        val previous = pageCommit.beforeTap(index) ?: tabs.selectedPage()
        val pager = if (index != 2 && io.github.offlineglass.BuildConfig.DEBUG && android.os.Trace.isEnabled())
            diagnosticPager(host) else null
        val before = pager?.let(::pagerIndex)
        val clicked = if (index == 1 && target.parent === tabBar && target.isAttachedToWindow &&
            target.isEnabled && target.hasOnClickListeners()) target.performClick() else performClickThroughTab(target, tabBar)
        if (clicked && pager != null && before != null) observePagerCommit(pager, index, before)
        if (clicked && index != 2) pageCommit.afterTap(host, tabs, index, previous)
        if (clicked && index == 2) {
            // Publish opens a native action, not a page. This callback's true
            // result commits the page index in the host; keep the existing page.
            host.postInvalidateOnAnimation()
            return false
        }
        return clicked
    }
    override fun onTapSucceeded(requestRefresh: (Long) -> Unit) {
        requestRefresh(0L)
        requestRefresh(SELECTION_SETTLE_MS)
    }
    private fun performClickThroughTab(target: View, boundary: ViewGroup): Boolean {
        var current: View? = target
        repeat(6) {
            val view = current ?: return@repeat
            if (view.isShown && view.performClick()) return true
            if (view === boundary) return@repeat
            current = view.parent as? View
        }
        val stack = ArrayDeque<Pair<View, Int>>()
        stack += target to 0
        while (stack.isNotEmpty()) {
            val (view, depth) = stack.removeLast()
            if (view !== target && view.isShown && view.isClickable && view.performClick()) return true
            if (view is ViewGroup && depth < 4) {
                for (childIndex in 0 until view.childCount) stack += view.getChildAt(childIndex) to (depth + 1)
            }
        }
        return false
    }
    override fun suppressNativeChromeEarly(source: ViewGroup?) {
        if (source == null || !source.javaClass.name.endsWith(".TabBarView")) return
        if (source.alpha != 0f) source.alpha = 0f
        if (source.background != null) source.background = null
        val parent = source.parent as? ViewGroup ?: return
        val location = IntArray(2).also(parent::getLocationInWindow)
        val rootHeight = source.rootView.height.coerceAtLeast(1)
        val isBottomShell = parent.height in 1..(source.height * 2).coerceAtLeast(1) &&
            location[1] + parent.height >= rootHeight * 0.78f
        if (isBottomShell && parent.background != null) parent.background = null
    }
    override fun includeNavigationInIndicatorScene(surfaceActive: Boolean) = true

    override fun drawForeground(canvas: Canvas, frame: AdapterNavigationFrame,
        selectionPath: android.graphics.Path, drawSource: () -> Unit): Boolean {
        if (frame.detachedDirectSelection && !selectionPath.isEmpty) {
            val outside = canvas.save()
            try {
                canvas.clipOutPath(selectionPath)
                drawSource()
            } finally { canvas.restoreToCount(outside) }
            val inside = canvas.save()
            try {
                canvas.clipPath(selectionPath)
                renderer.draw(canvas, frame.copy(
                    extraScale = (frame.height / (64f * frame.density)).coerceIn(0.875f, 1f),
                    hideSelectedForOptics = true,
                ))
            } finally { canvas.restoreToCount(inside) }
            return true
        }
        val mix = frame.navigationOpticalMix.coerceIn(0f, 1f)
        if (mix <= 0f || selectionPath.isEmpty) { drawSource(); return true }
        // Match Spotify's live geometry mask: outside is always normal artwork;
        // inside comes from the selected-artwork scene refracted by the lens.
        val outside = canvas.save()
        canvas.clipOutPath(selectionPath)
        drawSource()
        canvas.restoreToCount(outside)
        if (mix < 1f) {
            val inside = canvas.save()
            canvas.clipPath(selectionPath)
            canvas.saveLayerAlpha(0f, 0f, frame.width.toFloat(), frame.height.toFloat(),
                ((1f - mix) * 255f).toInt())
            drawSource()
            canvas.restoreToCount(inside)
        }
        return true
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) = renderer.draw(canvas, frame)
    /**

     * XHS places transient circular actions (for example, back-to-top) against

     * the physical bottom inset, independently of TabBarView.  Once the tab row

     * becomes a floating glass panel those actions can sit underneath it.  Move

     * only compact, clickable, right-edge actions that actually intersect the

     * glass safety zone.  Their bottom gap above the glass mirrors the approved

     * glass-to-screen bottom gap.

     */

    override fun adjustFloatingActions(host: View, source: ViewGroup?) {
        if (!host.isAttachedToWindow || !host.isShown || host.windowVisibility != View.VISIBLE ||
            host.width <= 0 || host.height <= 0) {
            lastActionScan = Long.MIN_VALUE
            return
        }
        val now = SystemClock.uptimeMillis()
        if (lastActionScan != Long.MIN_VALUE && now - lastActionScan < 200L) return
        val root = host.rootView as? ViewGroup ?: return
        host.getLocationOnScreen(actionHostPosition)
        val hostTop = actionHostPosition[1]
        if (hostTop <= 0 || root.width <= 0) return
        lastActionScan = now

        val density = host.resources.displayMetrics.density
        val bottomGap = ((host.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
            .coerceAtLeast((12f * density).roundToInt())
        val desiredBottom = hostTop - bottomGap
        val minimumSize = (36f * density).roundToInt()
        val maximumSize = (92f * density).roundToInt()
        val rightEdge = root.width * 0.68f
        val touched = HashSet<View>()

        // Same forward child order, with no queue entries for each descendant.
        fun visit(view: View, depth: Int) {
            if (view === host || view === source || view is GlassHostLayout || view is AdapterOwnedOverlay ||
                view.visibility != View.VISIBLE || view.alpha <= 0f || XhsMessageViewport.isPage(view)) return
            if (view.isClickable && view.width in minimumSize..maximumSize &&
                view.height in minimumSize..maximumSize && view.isShown) {
                view.getLocationOnScreen(actionPosition)
                val base = xhsFloatingActionBaseTranslations[view] ?: view.translationY
                val originalBottom = actionPosition[1] + view.height - (view.translationY - base)
                if (actionPosition[0] + view.width / 2f >= rightEdge &&
                    originalBottom > desiredBottom && originalBottom - view.height < hostTop + host.height) {
                    // Leave unrelated controls and their native animations entirely alone.
                    if (!xhsFloatingActionBaseTranslations.containsKey(view)) {
                        xhsFloatingActionBaseTranslations[view] = base
                    }
                    val target = base - (originalBottom - desiredBottom)
                    if (abs(view.translationY - target) > 0.5f) view.translationY = target
                    touched += view
                    var ancestor = view.parent as? ViewGroup
                    for (i in 0 until 4) {
                        val group = ancestor ?: break
                        if (group.clipChildren) group.clipChildren = false
                        if (group.clipToPadding) group.clipToPadding = false
                        ancestor = group.parent as? ViewGroup
                    }
                }
            }
            // Feed cells are business content, never floating page chrome.
            if (view is ViewGroup && depth < 14 && !isRecyclerList(view)) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i), depth + 1)
            }
        }
        visit(root, 0)
        val iterator = xhsFloatingActionBaseTranslations.entries.iterator()
        while (iterator.hasNext()) {
            val (view, base) = iterator.next()
            if (view in touched) continue
            if (view.translationY != base) view.translationY = base
            iterator.remove()
        }
    }




    private companion object {
        const val SELECTION_SETTLE_MS = 96L
        const val SCROLLABLE_PAGER_CLASS = "com.xingin.redview.viewpage.ExploreScrollableViewPager"
    }
}

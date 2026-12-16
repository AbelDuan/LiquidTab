package io.github.offlineglass.hook.adapters.weibo

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RelativeLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.GlassInstaller
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.glassHostHeightPx
import io.github.offlineglass.hook.glassHostBottomMarginPx
import io.github.offlineglass.hook.bottomBarMarginIncreasePx
import io.github.offlineglass.hook.unifiedBarPitchPx
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** The detail footer draws native controls above two material-only panels. */
internal object WeiboDetailGlass {
    private val sessions = WeakHashMap<Activity, Session>()
    private var installed = false

    fun install(context: Context) {
        (context as? Activity)?.let(::observe)
        if (installed) return
        installed = true
        XposedBridge.hookAllMethods(Instrumentation::class.java, "callActivityOnResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.args.firstOrNull() as? Activity)?.let(::observe)
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onStop", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                sessions.remove(param.thisObject as Activity)?.close()
            }
        })
    }

    private fun observe(activity: Activity) {
        if (activity.componentName.className != "com.sina.weibo.feed.detailrefactor.DetailPageActivity") return
        val root = activity.findViewById<View>(android.R.id.content) as? FrameLayout ?: return
        root.post {
            if (!activity.isFinishing && !activity.isDestroyed && root.isAttachedToWindow) {
                sessions.getOrPut(activity) { Session(activity, root) }.update()
            }
        }
    }

    private fun chain(view: View): Sequence<View> = generateSequence(view) { it.parent as? View }

    private fun descendants(root: ViewGroup, limit: Int): List<View>? {
        val queue = ArrayDeque<View>()
        queue.add(root)
        val result = mutableListOf<View>()
        while (queue.isNotEmpty()) {
            if (result.size + queue.size > limit) return null
            val view = queue.removeFirst()
            result.add(view)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) queue.add(view.getChildAt(i))
            }
        }
        return result
    }

    private fun ViewGroup.directChild(name: String): ViewGroup? =
        (0 until childCount).map(::getChildAt)
            .singleOrNull { WeiboHomeTopBinding.name(it) == name } as? ViewGroup

    private data class Binding(
        val container: ViewGroup,
        val page: RelativeLayout,
        val viewport: ViewGroup,
        val pager: ViewGroup,
        val footer: ViewGroup,
        val assistant: View,
        val actionRow: View,
        val controls: List<View>,
        val chrome: List<View>,
    ) {
        fun isCurrent(root: ViewGroup): Boolean =
            container.parent === root && page.parent === container && viewport.parent === page &&
                pager.isAttachedToWindow && footer.parent === page &&
                controls.all { it.isAttachedToWindow && footer in chain(it) }
    }

    private fun resolve(root: FrameLayout): Binding? {
        val container = root.directChild("container") ?: return null
        val page = container.directChild("rootLayout") as? RelativeLayout ?: return null
        val viewport = page.directChild("secondFloorPullDownLayout") ?: return null
        val footer = page.directChild("footerLayout") ?: return null
        val pager = viewport.directChild("firstFloorLayout")?.directChild("refreshLayout")
            ?.directChild("coordinatorLayout")?.directChild("viewpager") ?: return null
        if (!footer.isShown || footer.width <= 0 || footer.height <= 0 ||
            page.indexOfChild(viewport) >= page.indexOfChild(footer)) return null

        val candidates = descendants(footer, 96) ?: return null
        val assistant = candidates.singleOrNull {
            it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailAiSearchView" &&
                it.isShown && it.width > 0 && it.height > 0
        } ?: return null
        val actions = candidates.filter {
            it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailBottomComponentView" &&
                it.isShown && it.width > 0 && it.height > 0
        }
        val row = actions.firstOrNull()?.parent as? ViewGroup ?: return null
        if (actions.size != 3 || actions.any { it.parent !== row }) return null
        val shell = row.parent as? ViewGroup ?: return null
        val left = chain(assistant).firstOrNull { it.parent === shell } ?: return null
        if (left === row || left.width <= 0 || left.height <= 0 || row.width < row.height * 2) return null
        val controls = listOf(assistant) + actions
        if (controls.any { control ->
                control !is ViewGroup || (0 until control.childCount).none { control.getChildAt(it) is ImageView }
            }) return null

        // Only wrappers on the verified paths and named bottom masks are chrome.
        val chrome = (listOf(assistant, row) + actions).flatMap { control ->
            chain(control).takeWhile { it !== page }.toList()
        } + candidates.filter { view ->
            WeiboHomeTopBinding.name(view) in bottomMaskNames && view.width == footer.width &&
                controls.none { view in chain(it) }
        }
        return Binding(container, page, viewport, pager, footer, left, row, controls, chrome.distinct())
    }

    private val bottomMaskNames = setOf("ai_comment_gradient_view", "bottom_mask", "bottomMaskView")

    private class Layer(activity: Activity) : FrameLayout(activity), AdapterOwnedOverlay {
        init {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
    }

    private data class Chrome(val background: Drawable?, val foreground: Drawable?) {
        fun restore(view: View) {
            if (view.background == null) view.background = background
            if (view.foreground == null) view.foreground = foreground
        }
    }

    private data class ListPadding(val bottom: Int, val clipToPadding: Boolean) {
        fun apply(view: ViewGroup, bottom: Int, clip: Boolean) {
            if (view.paddingBottom != bottom) {
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)
            }
            view.clipToPadding = clip
        }
    }

    private data class EdgeLayout(val bottomInset: Int, val nativeFooterMargin: Int, val height: Int)

    private class Session(val activity: Activity, val root: FrameLayout) {
        private val layer = Layer(activity)
        private var binding: Binding? = null
        private val chrome = mutableMapOf<View, Chrome>()
        private val listPadding = mutableMapOf<ViewGroup, ListPadding>()
        private var pagerChildren = emptyList<View>()
        private var missingListRetry = 0
        private var edgeLayout: EdgeLayout? = null
        private var config: GlassConfig? = null
        private var naturalRowWidth = 0
        private var closed = false
        private var logKey: String? = null
        private val origin = IntArray(2)
        private val location = IntArray(2)
        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { update() }
        private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (!closed) {
                val active = binding
                if (active != null && layer.parent === active.page &&
                    root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true) {
                    applyUnifiedBarGeometry(active)
                }
            }
            true
        }

        init {
            root.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            root.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        }

        fun update() {
            if (closed) return
            val active = binding?.takeIf { layer.parent === it.page && it.isCurrent(root) } ?: run {
                release()
                val found = resolve(root) ?: return
                val config = HookConfigReader.read(activity, activity.packageName)
                if (!config.enabled) return
                attach(found, config)
                found
            }
            val visible = active.footer.isShown && active.controls.all { it.isShown }
            layer.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (visible) active.chrome.forEach(::stripChrome)

            applyUnifiedBarGeometry(active)
            updateNavigationInset(active)
            updateListPadding(active, if (visible) root.height - bounds(active.footer).top else 0)
        }

        /**
         * Shared bottom-bar geometry for the detail footer: the capsule and
         * assistant circle are sized from the shared 48dp height / 74.4dp slot
         * pitch and anchored at the home bar's screen-bottom margin. The
         * footer's native actions keep their own (wider) layout but are scaled
         * uniformly so their visual width matches the capsule exactly; thus the
         * container always spans the content, in any window ratio.
         */
        private fun applyUnifiedBarGeometry(active: Binding) {
            val cfg = config ?: return
            val density = activity.resources.displayMetrics.density
            val barHeight = glassHostHeightPx(density, cfg, activity.packageName, 3)
            val pitch = unifiedBarPitchPx(density, cfg)
            val sideInset = (8f * density).roundToInt()
            val gap = (12f * density).toInt()
            val page = bounds(active.page)
            val footer = active.footer
            val row = active.actionRow as? ViewGroup ?: return
            val assistant = active.assistant
            if (footer.translationX != 0f || footer.translationY != 0f) {
                footer.translationX = 0f
                footer.translationY = 0f
            }
            val sideGap = io.github.offlineglass.hook.globalGlassBottomGapPx(root)
            val naturalPill = (8f * density + pitch * 3f).roundToInt().coerceAtLeast(barHeight) +
                sideInset * 2
            val available = (page.width() - sideGap * 2 - barHeight - gap)
                .coerceAtLeast(barHeight)
            val pillWidth = minOf(naturalPill, available)

            // Scale the native action row uniformly to the capsule width. Its
            // layout box stays at the app's size; only the visual content
            // shrinks proportionally (icons, counts and gaps together).
            val naturalRow = if (naturalRowWidth > 0) naturalRowWidth else row.width
            val rowScale = if (naturalRow > pillWidth) pillWidth.toFloat() / naturalRow else 1f
            row.scaleX = rowScale
            row.scaleY = rowScale

            val area = bounds(assistant)
            val circleScale = barHeight.toFloat() / area.height().coerceAtLeast(1)
            assistant.scaleX = circleScale
            assistant.scaleY = circleScale

            val rowRect = bounds(row)
            val margin = glassHostBottomMarginPx(root, cfg) + bottomBarMarginIncreasePx(root, cfg)
            val topRoot = root.height - margin - barHeight
            // Scale happens around the row's own centre, so the visible cells
            // are where the children's layout positions map to under that
            // scale, not the whole (padded) row box.
            val firstCell = bounds(row.getChildAt(0))
            val lastCell = bounds(row.getChildAt(row.childCount - 1))
            val rowCx = rowRect.exactCenterX()
            val cellLeft = rowCx + (firstCell.left - rowCx) * rowScale
            val cellRight = rowCx + (lastCell.right - rowCx) * rowScale
            val halfW = (cellRight - cellLeft) / 2f
            val cellCx = (cellLeft + cellRight) / 2f
            val circleCx = area.centerX()
            val circleHalf = barHeight / 2f
            val left = minOf(circleCx - circleHalf, cellLeft)
            val right = maxOf(circleCx + circleHalf, cellRight)
            footer.translationX = (page.left + page.width() / 2f) - (left + right) / 2f
            footer.translationY = topRoot - (area.centerY() - circleHalf)

            val dx = footer.translationX
            val dy = footer.translationY
            // Container and buttons move as one group: the glass hosts take
            // the native views' untouched layout boxes and the exact same
            // scale/pivot/translation, so they can never drift apart.
            placeGroupHost(0, area, circleScale, dx, dy)
            placeGroupHost(1, rowRect, rowScale, dx, dy)
            if (logKey != "$barHeight|$topRoot|$pillWidth|${rowScale}|$row") {
                logKey = "$barHeight|$topRoot|$pillWidth|${rowScale}|$row"
                android.util.Log.i("LiquidTabWbDetail", "barH=$barHeight topRoot=$topRoot pillW=$pillWidth " +
                    "rowScale=$rowScale rowW=$naturalRow rowH=${rowRect.height()} " +
                    "circleX=$circleCx circleY=${area.centerY()} " +
                    "tx=${footer.translationX} ty=${footer.translationY}")
            }
        }

        private fun placeHost(index: Int, x: Int, y: Int, width: Int, height: Int) {
            val host = layer.getChildAt(index) ?: return
            val lp = host.layoutParams as? FrameLayout.LayoutParams ?: return
            if (lp.leftMargin == x && lp.topMargin == y && lp.width == width && lp.height == height) return
            lp.width = width
            lp.height = height
            lp.leftMargin = x
            lp.topMargin = y
            host.layoutParams = lp
        }

        /** Puts a glass host over [rect] (root coords) and gives it the same
         *  scale-about-centre + translation as the native view it covers. */
        private fun placeGroupHost(index: Int, rect: Rect, scale: Float, dx: Float, dy: Float) {
            val host = layer.getChildAt(index) ?: return
            val layerRect = bounds(layer)
            val lp = host.layoutParams as? FrameLayout.LayoutParams ?: return
            val x = rect.left - layerRect.left
            val y = rect.top - layerRect.top
            if (lp.leftMargin != x || lp.topMargin != y || lp.width != rect.width() || lp.height != rect.height()) {
                lp.leftMargin = x
                lp.topMargin = y
                lp.width = rect.width()
                lp.height = rect.height()
                host.layoutParams = lp
            }
            if (host.scaleX != scale || host.scaleY != scale) {
                host.scaleX = scale
                host.scaleY = scale
            }
            host.translationX = dx
            host.translationY = dy
        }

        private fun place(view: View, x: Int, y: Int, width: Int, height: Int, parent: ViewGroup) {
            val parentRect = bounds(parent)
            val wantLeft = x - parentRect.left
            val wantTop = y - parentRect.top
            if (view.width == width && view.height == height &&
                view.left == wantLeft && view.top == wantTop) return
            view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            view.layout(wantLeft, wantTop, wantLeft + width, wantTop + height)
        }

        private fun attach(found: Binding, config: GlassConfig) {
            binding = found
            this.config = config
            naturalRowWidth = found.actionRow.width
            repeat(2) {
                layer.addView(GlassHostLayout(activity, config, 1, nativeSelectionReliable = false,
                    navigationSource = null, sliderEnabled = false, adapterOverride = Panel(found)),
                    FrameLayout.LayoutParams(1, 1))
            }

            // Draw above the feed and below the native toolbar, without moving its touch targets.
            layer.z = found.footer.z
            found.page.addView(layer, found.page.indexOfChild(found.footer),
                RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        private fun stripChrome(view: View) {
            val background = view.background
            val foreground = view.foreground
            if (background == null && foreground == null) return
            val saved = chrome[view]
            chrome[view] = Chrome(background ?: saved?.background, foreground ?: saved?.foreground)
            if (background != null) view.background = null
            if (foreground != null) view.foreground = null
        }

        private fun updateNavigationInset(active: Binding) {
            val insets = root.rootWindowInsets ?: return
            val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val container = active.container.layoutParams as? FrameLayout.LayoutParams ?: return
            val footer = active.footer.layoutParams as? RelativeLayout.LayoutParams ?: return
            val previous = edgeLayout
            if (insets.isVisible(WindowInsets.Type.ime()) || bottom <= 0 || container.bottomMargin != bottom ||
                footer.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0 ||
                (previous != null && previous.bottomInset != bottom)) {
                restoreEdgeLayout(active)
                return
            }
            if (previous == null && (container.height != ViewGroup.LayoutParams.MATCH_PARENT ||
                    root.height - root.paddingBottom - active.container.bottom != bottom)) return

            // Weibo reapplies its navigation margin during inset dispatch. Size the window's
            // content explicitly and keep the native margin available to its inset listener.
            val height = root.height - root.paddingBottom - active.container.top
            if (height <= 0) return
            val nativeFooterMargin = previous?.nativeFooterMargin ?: footer.bottomMargin
            edgeLayout = EdgeLayout(bottom, nativeFooterMargin, height)
            if (container.height != height) active.container.layoutParams = container.apply { this.height = height }
            val footerMargin = nativeFooterMargin + bottom
            if (footer.bottomMargin != footerMargin) active.footer.layoutParams = footer.apply { bottomMargin = footerMargin }
        }

        private fun restoreEdgeLayout(active: Binding) {
            val previous = edgeLayout ?: return
            edgeLayout = null
            val container = active.container.layoutParams as? FrameLayout.LayoutParams
            if (container?.height == previous.height) {
                active.container.layoutParams = container.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
            }
            val footer = active.footer.layoutParams as? RelativeLayout.LayoutParams
            if (footer?.bottomMargin == previous.nativeFooterMargin + previous.bottomInset) {
                active.footer.layoutParams = footer.apply { bottomMargin = previous.nativeFooterMargin }
            }
        }

        private fun bounds(view: View): Rect {
            // Screen coordinates: inside a parallel window getLocationInWindow
            // can disagree between the activity root and nested footer views.
            root.getLocationOnScreen(origin)
            view.getLocationOnScreen(location)
            val x = location[0] - origin[0]
            val y = location[1] - origin[1]
            return Rect(x, y, x + view.width, y + view.height)
        }

        private fun position(index: Int, source: View, circle: Boolean) {
            val host = layer.getChildAt(index) ?: return
            val area = bounds(source)
            val page = bounds(binding?.page ?: return)
            val height = area.height()
            val width = if (circle) height else area.width()
            val x = area.centerX() - page.left - width / 2
            val y = area.top - page.top
            val lp = host.layoutParams as FrameLayout.LayoutParams
            if (lp.width != width || lp.height != height || lp.leftMargin != x || lp.topMargin != y) {
                host.layoutParams = FrameLayout.LayoutParams(width, height).apply { leftMargin = x; topMargin = y }
            }
        }

        private fun updateListPadding(active: Binding, clearance: Int) {
            val pager = active.pager
            val changed = pagerChildren.size != pager.childCount ||
                pagerChildren.indices.any { pagerChildren[it] !== pager.getChildAt(it) }
            if (changed || listPadding.keys.any { !it.isAttachedToWindow } || missingListRetry > 0) {
                if (changed) missingListRetry = 3
                if (missingListRetry > 0) missingListRetry--
                pagerChildren = (0 until pager.childCount).map(pager::getChildAt)
                val lists = pagerChildren.mapNotNull { page ->
                    val flow = page as? ViewGroup ?: return@mapNotNull null
                    if (WeiboHomeTopBinding.name(flow) != "flow_stream_container") return@mapNotNull null
                    flow.directChild("flow_stream_pull_down")?.directChild("view_recycler")
                }.toSet()
                val stale = listPadding.keys.filter { it !in lists }
                stale.forEach { list -> listPadding.remove(list)?.let { it.apply(list, it.bottom, it.clipToPadding) } }
                lists.forEach { list -> listPadding.getOrPut(list) { ListPadding(list.paddingBottom, list.clipToPadding) } }
            }
            listPadding.forEach { (list, original) ->
                original.apply(list, maxOf(original.bottom, clearance), clearance <= 0 && original.clipToPadding)
            }
        }

        private fun release() {
            val active = binding ?: return
            binding = null
            active.footer.translationX = 0f
            active.footer.translationY = 0f
            (layer.parent as? ViewGroup)?.removeView(layer)
            layer.removeAllViews()
            listPadding.forEach { (list, padding) -> padding.apply(list, padding.bottom, padding.clipToPadding) }
            listPadding.clear()
            pagerChildren = emptyList()
            missingListRetry = 0
            chrome.forEach { (view, saved) -> saved.restore(view) }
            chrome.clear()
            restoreEdgeLayout(active)
            GlassInstaller.setNavigationBarImmersion(activity, false)
        }

        fun close() {
            closed = true
            if (root.viewTreeObserver.isAlive) {
                root.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
                root.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
            }
            release()
        }
    }

    private class Panel(private val binding: Binding) : TargetAdapter {
        override val key = "weibo-detail-actions"
        override val ownsHostLayout = true
        override val managesHostSiblingOrder = true
        override val disablePlatformForceDark = true
        override val hasPerFrameScene = true
        override val contentAncestorMaxDepth = 0
        override fun glassSurfaceFillBlendMode(dark: Boolean) = weiboGlassFillBlendMode(dark)
        override fun normalizeConfig(config: GlassConfig) =
            config.copy(cornerRadiusPercent = 50f, solidBarEnabled = false, detachedPublish = false)

        override fun createNavigationState(context: Context) = object : AppNavigationState {
            override val allowsSoftwareBackdropCapture = false
            override fun allowsOpticalSurfacePipeline() = false
            override fun resolveBackdropScene(host: View): View = binding.viewport
            override fun backdropSceneBaseColor(scene: View, fallback: Int): Int =
                (binding.page.background as? ColorDrawable)?.color ?: fallback
            override fun allowsHostTouch() = false
            override fun drawsNavigationContent() = false
            override fun retainNavigationWithoutNativeSource(selectedIndex: Int) = true
            override fun pauseBackdropWork(host: View) = !host.isShown || !host.hasWindowFocus()
        }
    }
}

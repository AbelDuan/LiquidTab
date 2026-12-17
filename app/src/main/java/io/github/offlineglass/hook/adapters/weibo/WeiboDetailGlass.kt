package io.github.offlineglass.hook.adapters.weibo

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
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
import io.github.offlineglass.hook.unifiedBarPitchPx
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * The detail footer is redrawn here as a module-owned bar: a three-slot glass
 * capsule carrying the native action glyphs, plus the 48dp round assistant
 * button when the post has one.
 * The native controls stay attached (and clickable through performClick) but
 * draw nothing themselves.
 */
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

    /**
     * The largest drawable-bearing ImageView inside a native compound control.
     * Some Weibo actions (the like envelope and the AI glyph) receive their
     * drawable after the first layout, so keep an ImageView candidate even when
     * its drawable is still null and re-resolve from the draw path.
     */
    private fun primaryIcon(view: View): ImageView? {
        val root = view as? ViewGroup ?: return view as? ImageView
        var best: ImageView? = null
        var bestArea = 0
        var fallback: ImageView? = null
        var fallbackArea = 0
        val queue = ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current is ImageView) {
                val drawable = current.drawable
                if (drawable != null) {
                    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: current.width
                    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: current.height
                    val area = width * height
                    if (area > bestArea) {
                        bestArea = area
                        best = current
                    }
                } else {
                    val area = current.width * current.height
                    if (area > fallbackArea) {
                        fallbackArea = area
                        fallback = current
                    }
                }
            }
            if (current is ViewGroup) for (i in 0 until current.childCount) queue.add(current.getChildAt(i))
        }
        return best ?: fallback
    }

    private data class Binding(
        val container: ViewGroup,
        val page: RelativeLayout,
        val viewport: ViewGroup,
        val pager: ViewGroup,
        val footer: ViewGroup,
        val assistant: View?,
        val actionRow: View,
        val actions: List<View>,
        val controls: List<View>,
        val assistantIcon: ImageView?,
        val actionIcons: List<ImageView?>,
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
        val pager = viewport.directChild("firstFloorLayout")?.directChild("refreshLayout")
            ?.directChild("coordinatorLayout")?.directChild("viewpager") ?: return null

        // Some post pages replace the base footer (the second-floor / full-screen
        // presentation keeps the real controls in another direct page child).
        // Find the visible native controls, then derive their owning container.
        val candidates = descendants(page, 2048) ?: return null
        val actions = candidates.filter {
            it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailBottomComponentView" &&
                it.isShown && it.width > 0 && it.height > 0
        }
        val row = actions.firstOrNull()?.parent as? ViewGroup ?: return null
        if (actions.size != 3 || actions.any { it.parent !== row }) return null
        val shell = row.parent as? ViewGroup ?: return null
        val footer = chain(row).firstOrNull { it.parent === page } as? ViewGroup ?: return null
        if (!footer.isShown || footer.width <= 0 || footer.height <= 0) return null
        val assistant = candidates.firstOrNull {
            it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailAiSearchView" &&
                it.isShown && it.width > 0 && it.height > 0 &&
                chain(it).any { ancestor -> ancestor === shell }
        }
        if (assistant != null) {
            val left = chain(assistant).firstOrNull { it.parent === shell } ?: return null
            if (left === row || left.width <= 0 || left.height <= 0) return null
        }
        if (row.width < row.height * 2) return null
        val controls = if (assistant != null) listOf(assistant) + actions else actions
        if (controls.any { control ->
                control !is ViewGroup || (0 until control.childCount).none { control.getChildAt(it) is ImageView }
            }) return null

        // Only wrappers on the verified paths and named bottom masks are chrome.
        val chrome = (listOfNotNull(assistant, row) + actions).flatMap { control ->
            chain(control).takeWhile { it !== page }.toList()
        } + candidates.filter { view ->
            WeiboHomeTopBinding.name(view) in bottomMaskNames && view.width == footer.width &&
                controls.none { view in chain(it) }
        }
        return Binding(
            container = container,
            page = page,
            viewport = viewport,
            pager = pager,
            footer = footer,
            assistant = assistant,
            actionRow = row,
            actions = actions,
            controls = controls,
            assistantIcon = assistant?.let(::primaryIcon),
            actionIcons = actions.map(::primaryIcon),
            chrome = chrome.distinct(),
        )
    }

    private fun missingReport(root: FrameLayout): String {
        val container = root.directChild("container")
        val page = container?.directChild("rootLayout") as? RelativeLayout
        val footer = page?.directChild("footerLayout")
        val pageKids = page?.let { parent ->
            (0 until parent.childCount).joinToString(",") { index ->
                val child = parent.getChildAt(index)
                WeiboHomeTopBinding.name(child) ?: child.javaClass.simpleName
            }
        }
        val footerKids = footer?.let { parent ->
            (0 until parent.childCount).joinToString(",") { index ->
                val child = parent.getChildAt(index)
                WeiboHomeTopBinding.name(child) ?: child.javaClass.simpleName
            }
        }
        val activeControls = descendants(root, 2048)?.filter {
            it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailBottomComponentView" ||
                it.javaClass.name == "com.sina.weibo.feed.detail.component.view.DetailAiSearchView"
        }?.take(8)?.joinToString("|") { view ->
            val owners = chain(view).take(5).joinToString(">") {
                WeiboHomeTopBinding.name(it) ?: it.javaClass.simpleName
            }
            "${view.javaClass.simpleName}:${view.width}x${view.height}:shown=${view.isShown}:$owners"
        }
        return "container=${container != null} page=${page != null} " +
            "pageKids=[$pageKids] footer=${footer?.javaClass?.name} " +
            "size=${footer?.width}x${footer?.height} footerKids=[$footerKids] " +
            "controls=[$activeControls]"
    }

    private val bottomMaskNames = setOf("ai_comment_gradient_view", "bottom_mask", "bottomMaskView")

    private class Layer(activity: Activity) : FrameLayout(activity), AdapterOwnedOverlay {
        init {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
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

    /**
     * Common backdrop, lifecycle and drawing support for both module-owned hosts.
     * Nothing here projects native rows: every glyph is drawn from the native
     * ImageView's current Drawable, so selection changes remain native-driven.
     */
    private abstract class HostState(protected val binding: Binding) : AppNavigationState {
        private var seenIcons = emptyList<Drawable?>()
        private val savedBounds = Rect()

        override val allowsSoftwareBackdropCapture = false
        override fun allowsOpticalSurfacePipeline() = false
        override fun resolveBackdropScene(host: View): View = binding.viewport
        override fun backdropSceneBaseColor(scene: View, fallback: Int): Int =
            (binding.page.background as? ColorDrawable)?.color ?: fallback
        override fun allowsHostTouch() = true
        override fun retainNavigationWithoutNativeSource(selectedIndex: Int) = true
        override fun pauseBackdropWork(host: View) = !host.isShown || !host.hasWindowFocus()

        protected fun invalidateIfIconsChanged(host: View, sources: List<ImageView?>) {
            val current = sources.map { it?.drawable }
            var changed = current.size != seenIcons.size
            if (!changed) {
                for (index in current.indices) {
                    if (current[index] !== seenIcons[index]) {
                        changed = true
                        break
                    }
                }
            }
            if (!changed) return
            seenIcons = current
            host.invalidate()
        }

        protected fun drawGlyph(canvas: Canvas, source: ImageView?, centerX: Float, centerY: Float, box: Float) {
            val view = source ?: return
            val drawable = view.drawable ?: return
            val intrinsicWidth = drawable.intrinsicWidth.takeIf { it > 0 } ?: view.width
            val intrinsicHeight = drawable.intrinsicHeight.takeIf { it > 0 } ?: view.height
            if (intrinsicWidth <= 0 || intrinsicHeight <= 0 || box <= 0f) return
            val scale = minOf(box / intrinsicWidth, box / intrinsicHeight)
            val width = (intrinsicWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (intrinsicHeight * scale).roundToInt().coerceAtLeast(1)
            savedBounds.set(drawable.bounds)
            drawable.setBounds(
                (centerX - width / 2f).roundToInt(),
                (centerY - height / 2f).roundToInt(),
                (centerX - width / 2f).roundToInt() + width,
                (centerY - height / 2f).roundToInt() + height,
            )
            drawable.draw(canvas)
            drawable.setBounds(savedBounds)
        }
    }

    private class ActionState(binding: Binding) : HostState(binding) {
        private val iconViews = arrayOfNulls<ImageView>(3).also { cache ->
            binding.actionIcons.forEachIndexed { index, view ->
                if (index < cache.size) cache[index] = view
            }
        }

        private fun iconAt(index: Int): ImageView? {
            val cached = iconViews[index]
            if (cached != null && cached.isAttachedToWindow && cached.drawable != null) return cached
            val found = primaryIcon(binding.actions[index]) ?: cached
            if (found != null && found !== cached) {
                iconViews[index] = found
                val drawable = found.drawable
                android.util.Log.i("LiquidTabWbDetail", "action$index icon=" +
                    "${found.javaClass.name} id=${found.id} view=${found.width}x${found.height} " +
                    "drawable=${drawable?.javaClass?.name} intrinsic=" +
                    "${drawable?.intrinsicWidth}x${drawable?.intrinsicHeight}")
            }
            return found
        }

        override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
            if (frame.slotCount != 3) return
            val box = minOf(24f * frame.density * frame.iconScale * frame.extraScale, frame.height * 0.56f)
            for (index in 0 until 3) {
                drawGlyph(
                    canvas,
                    iconAt(index),
                    frame.channelCenter(index),
                    frame.height / 2f,
                    box,
                )
            }
        }

        override fun onHostFrame(host: View) {
            val sources = (0 until 3).map(::iconAt)
            invalidateIfIconsChanged(host, sources)
        }

        override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
            if (slotCount != 3) return false
            val action = binding.actions.getOrNull(index) ?: return false
            if (!action.isAttachedToWindow) return false
            var handled = action.performClick()
            if (!handled) {
                handled = dispatchNativeTouch(action)
                android.util.Log.i("LiquidTabWbDetail", "tap action=$index click=false touch=$handled")
            } else {
                android.util.Log.i("LiquidTabWbDetail", "tap action=$index click=true")
            }
            if (!handled) android.util.Log.w("LiquidTabWbDetail", "action $index was not handled")
            host.invalidate()
            return handled
        }
    }

    /**
     * Weibo's like component owns an OnTouchListener (DetailLikeState) instead
     * of an OnClickListener, so performClick() cannot start the like service.
     * Deliver the same down/up pair to the still-attached native control.
     */
    private fun dispatchNativeTouch(view: View): Boolean {
        val now = SystemClock.uptimeMillis()
        val x = (view.width / 2f).coerceAtLeast(1f)
        val y = (view.height / 2f).coerceAtLeast(1f)
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 40L, MotionEvent.ACTION_UP, x, y, 0)
        return try {
            val downHandled = view.dispatchTouchEvent(down)
            val upHandled = view.dispatchTouchEvent(up)
            downHandled && upHandled
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private class AssistantState(binding: Binding) : HostState(binding) {
        private var iconView: ImageView? = binding.assistantIcon

        private fun icon(): ImageView? {
            val cached = iconView
            if (cached != null && cached.isAttachedToWindow && cached.drawable != null) return cached
            val found = binding.assistant?.let(::primaryIcon) ?: cached
            if (found != null && found !== cached) {
                iconView = found
                val drawable = found.drawable
                android.util.Log.i("LiquidTabWbDetail", "assistant icon=" +
                    "${found.javaClass.name} id=${found.id} view=${found.width}x${found.height} " +
                    "drawable=${drawable?.javaClass?.name} intrinsic=" +
                    "${drawable?.intrinsicWidth}x${drawable?.intrinsicHeight}")
            }
            return found
        }

        override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
            val box = minOf(26f * frame.density * frame.iconScale * frame.extraScale, frame.height * 0.6f)
            drawGlyph(canvas, icon(), frame.width / 2f, frame.height / 2f, box)
        }

        override fun onHostFrame(host: View) = invalidateIfIconsChanged(host, listOf(icon()))

        override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
            val assistant = binding.assistant ?: return false
            if (!assistant.isAttachedToWindow) return false
            val handled = assistant.performClick()
            android.util.Log.i("LiquidTabWbDetail", "tap assistant click=$handled")
            if (!handled) android.util.Log.w("LiquidTabWbDetail", "assistant performClick returned false")
            host.invalidate()
            return handled
        }
    }

    /** Module-owned bar: owns navigation drawing and tap routing for its host. */
    private class HostAdapter(
        private val binding: Binding,
        private val assistant: Boolean,
    ) : TargetAdapter {
        override val key = "weibo-detail-actions"
        override val ownsNavigationDrawing = true
        override val ownsNavigationTap = true
        override val ownsHostLayout = true
        override val managesHostSiblingOrder = true
        override val skipNavigationSnapshot = true
        override val hasPerFrameScene = true
        override val disablePlatformForceDark = true
        override val contentAncestorMaxDepth = 0
        override fun glassSurfaceFillBlendMode(dark: Boolean) = weiboGlassFillBlendMode(dark)
        override fun normalizeConfig(config: GlassConfig) =
            config.copy(cornerRadiusPercent = 50f, solidBarEnabled = false, detachedPublish = false)
        override fun createNavigationState(context: Context): AppNavigationState =
            if (assistant) AssistantState(binding) else ActionState(binding)
    }

    private class Session(val activity: Activity, val root: FrameLayout) {
        private val layer = Layer(activity)
        private var binding: Binding? = null
        private val chrome = mutableMapOf<View, Chrome>()
        private val listPadding = mutableMapOf<ViewGroup, ListPadding>()
        private val hiddenVisibility = mutableMapOf<View, Int>()
        private var pagerChildren = emptyList<View>()
        private var missingListRetry = 0
        private var config: GlassConfig? = null
        private var closed = false
        private var logKey: String? = null
        private var barTop = 0
        private var missingLogAt = 0L
        private var missingLogs = 0
        private val origin = IntArray(2)
        private val location = IntArray(2)
        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { update() }
        private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            if (!closed) {
                val active = binding
                if (active != null && layer.parent === active.page) {
                    if (active.footer.isShown) ensureNativeHidden(active)
                    applyGeometry(active)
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
                val found = resolve(root) ?: run {
                    val now = SystemClock.uptimeMillis()
                    if (root.height > 0 && missingLogs < 4 && now - missingLogAt > 3000L) {
                        missingLogAt = now
                        missingLogs++
                        android.util.Log.i("LiquidTabWbDetail", "missing " + missingReport(root))
                    }
                    return
                }
                val config = HookConfigReader.read(activity, activity.packageName)
                if (!config.enabled) return
                attach(found, config)
                found
            }
            val imeVisible = root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            val visible = active.footer.isShown && !imeVisible
            layer.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (visible) {
                active.chrome.forEach(::stripChrome)
                ensureNativeHidden(active)
            }
            applyGeometry(active)
            updateListPadding(active, if (visible) root.height - barTop else 0)
        }

        private fun density(): Float = activity.resources.displayMetrics.density

        private fun applyGeometry(active: Binding) {
            val cfg = config ?: return
            val density = density()
            val barHeight = glassHostHeightPx(density, cfg, activity.packageName, 3)
            val pitch = unifiedBarPitchPx(density, cfg)
            val sideInset = (4f * density).roundToInt()
            val naturalWidth = (pitch * 3f).roundToInt() + sideInset * 2
            val roundSize = (48f * density).roundToInt()
            val gap = (12f * density).roundToInt()
            val side = (8f * density).roundToInt()
            val width = layer.width.takeIf { it > 0 } ?: active.page.width
            val hasAssistant = active.assistant != null
            val availableBar = if (hasAssistant) width - side * 2 - gap - roundSize else width - side * 2
            val barWidth = if (availableBar >= barHeight) minOf(naturalWidth, availableBar) else naturalWidth
            val margin = glassHostBottomMarginPx(root, cfg)
            val mainTopRoot = root.height - margin - barHeight
            val roundTopRoot = mainTopRoot + (barHeight - roundSize) / 2
            val layerRect = bounds(layer)
            val mainTop = mainTopRoot - layerRect.top
            val roundTop = roundTopRoot - layerRect.top
            val left: Int
            if (hasAssistant) {
                left = ((width - (roundSize + gap + barWidth)) / 2).coerceAtLeast(side)
                place(layer.getChildAt(0), left, roundTop, roundSize, roundSize)
                place(layer.getChildAt(1), left + roundSize + gap, mainTop, barWidth, barHeight)
            } else {
                left = ((width - barWidth) / 2).coerceAtLeast(side)
                place(layer.getChildAt(0), left, mainTop, barWidth, barHeight)
            }
            barTop = mainTopRoot

            val key = "$barWidth|$barHeight|$roundSize|$left|$mainTop|$roundTop|$margin"
            if (logKey != key) {
                logKey = key
                android.util.Log.i("LiquidTabWbDetail", "selfDrawn bar=${barWidth}x$barHeight round=$roundSize " +
                    "left=$left mainTop=$mainTop roundTop=$roundTop margin=$margin pitch=$pitch")
            }
        }

        private fun place(host: View?, x: Int, y: Int, width: Int, height: Int) {
            if (host == null) return
            val lp = host.layoutParams as? FrameLayout.LayoutParams ?: return
            if (lp.width == width && lp.height == height && lp.leftMargin == x && lp.topMargin == y) return
            lp.width = width
            lp.height = height
            lp.leftMargin = x
            lp.topMargin = y
            host.layoutParams = lp
        }

        private fun attach(found: Binding, config: GlassConfig) {
            binding = found
            this.config = config
            fun addHost(assistant: Boolean) {
                val host = GlassHostLayout(
                    activity,
                    config,
                    if (assistant) 1 else 3,
                    nativeSelectionReliable = false,
                    navigationSource = null,
                    sliderEnabled = false,
                    adapterOverride = HostAdapter(found, assistant),
                ).apply {
                    isClickable = true
                    isFocusable = false
                    elevation = 0f
                    contentDescription = if (assistant) "微博AI搜索" else "微博转发、评论、点赞"
                }
                layer.addView(host, FrameLayout.LayoutParams(1, 1))
            }
            if (found.assistant != null) addHost(true)
            addHost(false)

            // Touch must reach the module-owned hosts before the native footer
            // (which keeps consuming touches even while its children are
            // invisible). Add the layer above its siblings; outside the hosts
            // the layer consumes nothing, so page content stays interactive.
            layer.z = found.footer.z
            found.page.addView(layer,
                RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        private fun ensureNativeHidden(active: Binding) {
            listOfNotNull(active.assistant, active.actionRow).forEach { view ->
                hiddenVisibility.getOrPut(view) { view.visibility }
                if (view.visibility != View.INVISIBLE) view.visibility = View.INVISIBLE
            }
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

        private fun bounds(view: View): Rect {
            // Screen coordinates: inside a parallel window getLocationInWindow
            // can disagree between the activity root and nested footer views.
            root.getLocationOnScreen(origin)
            view.getLocationOnScreen(location)
            val x = location[0] - origin[0]
            val y = location[1] - origin[1]
            return Rect(x, y, x + view.width, y + view.height)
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
            (layer.parent as? ViewGroup)?.removeView(layer)
            layer.removeAllViews()
            listPadding.forEach { (list, padding) -> padding.apply(list, padding.bottom, padding.clipToPadding) }
            listPadding.clear()
            pagerChildren = emptyList()
            missingListRetry = 0
            chrome.forEach { (view, saved) -> saved.restore(view) }
            chrome.clear()
            hiddenVisibility.forEach { (view, visibility) -> view.visibility = visibility }
            hiddenVisibility.clear()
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
}

package io.github.offlineglass.hook.adapters.systemui

import android.app.Application
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.offlineglass.config.*
import io.github.offlineglass.hook.glasmio.GlasmioContext
import io.github.offlineglass.ui.NativeControlEditor
import kotlinx.coroutines.*
import androidx.compose.ui.platform.AndroidUiDispatcher
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** A session belongs to one native EDIT interval, not to a recyclable divider holder. */
internal class SystemUiEditSession private constructor(
    private val app: Application,
    dispatcher: Any,
    private val initial: GlassConfig,
    initialPreview: ControlCenterBlueprint.Preview,
    val devices: List<SystemUiFusionLayout.EditorIcon>,
    private var keys: List<String>,
    removable: Set<String>,
    private val palettes: Lazy<SystemUiPanelPalette.Palettes>,
    private val chips: (Application, Set<String>) -> Map<String, SystemUiEditChip>,
    private val done: () -> Boolean,
    val remove: (String) -> Boolean,
) {
    companion object {
        private val writer by lazy { Executors.newSingleThreadExecutor { Thread(it, "LiquidTab-ControlEditor").apply { isDaemon = true } } }

        fun create(root: View, dispatcher: Any, addedKeys: List<String>, removable: Set<String>,
                   palettes: Lazy<SystemUiPanelPalette.Palettes>,
                   chips: (Application, Set<String>) -> Map<String, SystemUiEditChip>,
                   done: () -> Boolean,
                   remove: (String) -> Boolean): SystemUiEditSession? {
            val config = SystemUiGlass.config?.takeIf { it.controlsShade } ?: return null
            // The plugin's window can carry a package wrapper. Use the process
            // application for display metrics, secure settings and provider calls.
            val app = SystemUiControlArrangement.hostContext as? Application ?: return null
            if (app.packageName != SystemUiEditorStore.OWNER || addedKeys.size !in 1..SystemUiEditorPage.MAX_ADDED ||
                root.resources.configuration.layoutDirection != View.LAYOUT_DIRECTION_LTR ||
                app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false) return null
            val preview = ControlCenterBlueprint.read(app, addedKeys) ?: return null
            val saved = ControlCenterArrangement.decode(config.systemUiControlArrangement)
            if (saved != null && saved.board.width != preview.snapshot.width) return null
            val devices = runCatching { SystemUiFusionLayout.editorIcons(root) }.getOrDefault(emptyList())
            return SystemUiEditSession(app, dispatcher, config, preview, devices, addedKeys, removable, palettes, chips, done, remove)
        }
    }

    private val gestures = java.lang.ref.WeakReference(dispatcher)
    var preview by mutableStateOf(initialPreview)
        private set
    var config by mutableStateOf(initial)
        private set
    var removable by mutableStateOf(removable)
        private set
    val draft = mutableStateOf<ControlCenterArrangement?>(currentBoard())
    private val page = mutableStateOf<String?>(null)
    val stackPage: State<String?> get() = page
    private val inStack get() = page.value != null
    // The outgoing page still owns its viewport until Compose disposes it.
    val presentingStack get() = inStack || detailBack != null
    var headerHeight = 0
    private var detailStart by mutableIntStateOf(0)
    fun detailOffset() = detailStart
    var chipStates by mutableStateOf<Map<String, SystemUiEditChip>>(emptyMap())
        private set
    var panelColors by mutableStateOf(SystemUiPanelPalette.clear)
        private set

    // Sample the live QS records at page boundaries, never during drag or draw.
    // Keep only plain values, with no retained tile, view or controller.
    fun refreshBoardState() {
        if (closed) return
        if (config.rendersShadeGlass) panelColors = runCatching { palettes.value.current() }
            .onFailure { SystemUiGlass.diagnostic("editor palette: ${it.message}") }
            .getOrDefault(SystemUiPanelPalette.clear)
        chipStates = runCatching { chips(app, SystemUiEditorPage.stateKeys(keys)) }
            .onFailure { SystemUiGlass.diagnostic("editor state: ${it.message}") }
            .getOrDefault(emptyMap())
    }

    fun showStack(key: String?) {
        if (closed) return
        val group = key?.let { draft.value?.stack(it) }
        if (page.value == group?.key) return
        if (group == null) refreshBoardState() else {
            val members = group.members.mapTo(linkedSetOf()) { it.key }
            val latest = runCatching { chips(app, members) }
                .onFailure { SystemUiGlass.diagnostic("stack editor icons: ${it.message}") }.getOrNull()
            if (!latest.isNullOrEmpty()) chipStates = chipStates + latest
        }
        page.value = group?.key
        if (inStack || !presentingStack) publishPage()
    }

    private fun publishPage() {
        mount?.pageChanged()
        SystemUiEditBridge.pageChanged(this)
    }

    fun attachDetail(back: () -> Boolean) {
        detailBack = back
    }

    fun detachDetail(back: () -> Boolean) {
        if (detailBack !== back) return
        detailBack = null
        if (closed || inStack) return
        // Leave Compose disposal before requesting a native list layout.
        val current = mount
        app.mainExecutor.execute {
            if (!closed && !presentingStack && current === mount) publishPage()
        }
    }
    private var closed = false
    private var confirmingReload = false
    private var mount: Mount? = null
    var backAction: (() -> Boolean)? = null
    private var detailBack: (() -> Boolean)? = null
    var dismissConfirmation: (() -> Unit)? = null
    private var visibleEnd by mutableIntStateOf(Int.MAX_VALUE)
    private var homeHeight by mutableIntStateOf(Int.MAX_VALUE)
    private var visibleStart by mutableIntStateOf(0)
    private val fallback = mutableMapOf<String, ControlCenterBlueprint.TileIcon?>()

    fun icon(key: String) = SystemUiControlOrder.editorIcon(key) ?: fallback[key]
    fun needsIcon(key: String) = key !in fallback && SystemUiControlOrder.editorIcon(key) == null
    fun fallbackIcon(key: String, artwork: SystemUiEditArtwork?, record: Any) {
        fallback[key] = runCatching { artwork?.read(app, record) }.getOrNull()
    }

    private fun currentBoard(): ControlCenterArrangement =
        ControlCenterArrangement.decode(config.systemUiControlArrangement)
            ?.includeNativeTiles(keys) ?: ControlCenterArrangement(preview.snapshot)

    fun tilesChanged(addedKeys: List<String>, removable: Set<String>) {
        this.removable = removable
        if (keys == addedKeys || closed) return
        val live = ControlCenterBlueprint.read(app, addedKeys) ?: error("Missing edit grid")
        // The previous resize may still be settling visually. Merge against
        // its committed endpoint, even if the draft is still animating.
        val previous = currentBoard()
        val updated = previous.reconcileEditorTiles(keys, addedKeys, live.snapshot)
            ?: error("Cannot place native edit records")
        keys = addedKeys
        preview = live
        draft.value = updated
        config = config.copy(systemUiControlArrangement = updated.encode())
        if (inStack && updated.stack(page.value.orEmpty()) == null) showStack(null)
        else refreshBoardState()
        mount?.size()
    }

    fun save(value: GlassConfig) {
        if (closed) return
        config = value
        if (value.systemUiControlArrangement.isEmpty()) draft.value = ControlCenterArrangement(preview.snapshot)
    }

    fun back(): Boolean {
        dismissConfirmation?.let { it(); return true }
        if (inStack) {
            if (detailBack?.invoke() != true) showStack(null)
            return true
        }
        if (presentingStack) return true
        return backAction?.invoke() == true
    }

    fun disallowIntercept(active: Boolean) { mount?.hold(active) }
    fun visibleBottom(measured: Int) = minOf(measured, visibleEnd)
    fun homeBottom(measured: Int) = SystemUiEditorPage.homeBottom(homeHeight, measured, visibleEnd)
    fun topOffset() = visibleStart
    fun dragScroll(y: Float): Int {
        val frame = mount?.container ?: return 0
        val parent = frame.parent as? ViewGroup ?: return 0
        val edge = 48f * frame.resources.displayMetrics.density
        val local = y + frame.top
        val delta = when {
            local < edge * 2 -> (local - edge * 2).coerceAtLeast(-edge)
            local > parent.height - edge -> (local - parent.height + edge).coerceAtMost(edge)
            else -> return 0
        }
        val before = frame.top
        parent.scrollBy(0, (delta / 6f).roundToInt().coerceIn(frame.top.coerceAtMost(0),
            (frame.bottom - parent.height).coerceAtLeast(0)))
        return before - frame.top
    }

    val inset = (16f * app.resources.displayMetrics.density).roundToInt()
    val labelGap = (22f * app.resources.displayMetrics.density * app.resources.configuration.fontScale).roundToInt()
    val fusionHeight = SystemUiControlOrder.editorFusionHeight(app.resources.configuration.orientation)
    private var viewport: ControlCenterEditorViewport? = null
    private fun boardHeight(): Int {
        val board = draft.value ?: return 1
        val display = (fusionHeight?.let(board::previewFusionTwoRows) ?: board).displayLayout(
            alignTallControls = config.systemUiControlArrangement.isNotEmpty()).withLabels(labelGap)
        val height = display.controls.filterNot { it.key == "edit" }.maxOf { it.y + it.height } - board.top + inset * 3
        return viewport?.hostHeight(height) ?: height
    }

    fun refreshSize(projection: ControlCenterEditorViewport) {
        viewport = projection
        mount?.size()
    }
    fun bind(container: FrameLayout) {
        check(!closed)
        if (mount?.container !== container) {
            mount?.release()
            mount = Mount(container)
            mount?.install()
        }
        mount?.size()
    }
    fun unbind(container: FrameLayout) {
        if (mount?.container !== container) return
        mount?.release()
        mount = null
    }
    // Called solely from the existing explicit restart confirmation. Leave
    // Compose input dispatch before asking the native host to finish the edit.
    fun confirmReload() {
        app.mainExecutor.execute {
            if (closed || confirmingReload) return@execute
            confirmingReload = true
            val completed = try { done() } finally { confirmingReload = false }
            if (closed) commit(completed)
            if (!completed) Toast.makeText(app, "当前无法完成编辑，未重启系统界面", Toast.LENGTH_SHORT).show()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        mount?.release()
        mount = null
        if (!confirmingReload) commit(false)
    }

    private fun commit(reload: Boolean) {
        val updated = config
        if (!updated.controlsShade || !reload && updated == initial || SystemUiGlass.config?.controlsShade != true) return
        val context = app
        val baseline = initial
        writer.execute {
            if (!SystemUiEditorStore.save(context, baseline, updated, reload)) context.mainExecutor.execute {
                Toast.makeText(context, "通控中心布局未保存，请重新打开编辑页面", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Native RecyclerView is the only vertical scroller. The editor has no
     * Activity, so keep both owners and the scheduler local to this holder. */
    private inner class Mount(val container: FrameLayout) : SavedStateRegistryOwner,
        android.view.ViewTreeObserver.OnScrollChangedListener, View.OnLayoutChangeListener,
        View.OnAttachStateChangeListener {
        private val original = container.layoutParams.height
        private val gesture = SystemUiEditorGesture(requireNotNull(gestures.get()))
        fun hold(active: Boolean) {
            if (gesture.hold(active)) container.requestDisallowInterceptTouchEvent(active)
        }
        private fun finishTouch() {
            if (gesture.finish()) container.requestDisallowInterceptTouchEvent(false)
        }
        private val editorContext = SystemUiEditorContext(container.context, app)
        private val view = ComposeView(GlasmioContext(editorContext))
        private var invalid = false
        private var tree: android.view.ViewTreeObserver? = null
        private fun fail(error: Throwable) {
            if (invalid) return
            invalid = true
            SystemUiGlass.diagnostic("control editor: ${error.javaClass.simpleName} ${error.message}")
            app.mainExecutor.execute {
                if (mount === this) SystemUiEditBridge.failed(this@SystemUiEditSession)
            }
        }

        // Holder measure, draw and input run outside the Xposed callback. Don't
        // propagate a failed editor traversal into the native window.
        private val content = object : FrameLayout(editorContext) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                if (view.parent == null) requestLayout()
            }

            override fun onDetachedFromWindow() {
                super.onDetachedFromWindow()
                if (view.parent === this) removeViewInLayout(view)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (!invalid) try {
                    // RecyclerView binds before attachment. Adding the child
                    // here keeps its initial AND recycled onAttach inside the
                    // guarded traversal, in the same frame as native measurement.
                    if (isAttachedToWindow && view.parent == null) {
                        check(addViewInLayout(view, -1, LayoutParams(-1, -1), true))
                    }
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    return
                } catch (error: Throwable) { fail(error) }
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (!invalid) try { super.onLayout(changed, l, t, r, b) }
                catch (error: Throwable) { fail(error) }
            }

            override fun dispatchDraw(canvas: Canvas) {
                if (invalid) return
                val level = canvas.save()
                try { super.dispatchDraw(canvas) }
                catch (error: Throwable) { fail(error) }
                finally { canvas.restoreToCount(level) }
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                val action = ev.actionMasked
                if (action == MotionEvent.ACTION_DOWN) gesture.begin(ev.downTime)
                return try { !invalid && super.dispatchTouchEvent(ev) }
                catch (error: Throwable) { fail(error); false }
                finally {
                    if (invalid || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) finishTouch()
                }
            }
        }
        private val state = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = state.savedStateRegistry
        override val lifecycle = LifecycleRegistry(this)
        private val scope = CoroutineScope(AndroidUiDispatcher.Main + SupervisorJob() +
            CoroutineExceptionHandler { _, error -> fail(error) })
        private val recomposer = Recomposer(scope.coroutineContext)

        fun install() {
            state.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            view.setViewTreeLifecycleOwner(this)
            view.setViewTreeSavedStateRegistryOwner(this)
            view.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy
                .DisposeOnLifecycleDestroyed(lifecycle))
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            view.setParentCompositionContext(recomposer)
            view.consumeWindowInsets = false
            view.setContent { NativeControlEditor(this@SystemUiEditSession) }
            view.createComposition()
            container.addOnLayoutChangeListener(this)
            container.addOnAttachStateChangeListener(this)
            if (container.isAttachedToWindow) onViewAttachedToWindow(container)
            container.addView(content, -1, -1)
        }

        override fun onViewAttachedToWindow(v: View) {
            tree = v.viewTreeObserver.also { it.addOnScrollChangedListener(this) }
            onScrollChanged()
            if (presentingStack) pageChanged()
            SystemUiEditBridge.pageChanged(this@SystemUiEditSession)
        }
        override fun onViewDetachedFromWindow(v: View) {
            finishTouch()
            tree?.takeIf { it.isAlive }?.removeOnScrollChangedListener(this)
            tree = null
        }

        private var homeTop: Int? = null
        private var detailHeader = 0
        fun pageChanged() {
            val parent = container.parent as? ViewGroup ?: return
            if (presentingStack) {
                if (homeTop == null) homeTop = container.top
                val location = IntArray(2)
                parent.getLocationInWindow(location)
                detailHeader = maxOf(parent.paddingTop, headerHeight - location[1], 0)
                onScrollChanged()
            }
            size()
            if (!presentingStack) {
                val restore = homeTop ?: return
                homeTop = null
                container.postOnAnimation {
                    if (!invalid && !presentingStack && mount === this && container.parent === parent &&
                        container.isAttachedToWindow && container.top != restore)
                        parent.scrollBy(0, container.top - restore)
                }
            }
        }

        fun size() {
            val parent = container.parent as? View
            homeHeight = boardHeight()
            val height = SystemUiEditorPage.height(homeHeight, parent?.height ?: 0, homeTop ?: container.top, presentingStack)
            if (container.layoutParams.height != height) {
                container.layoutParams = container.layoutParams.apply { this.height = height }
            }
        }

        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                    oldL: Int, oldT: Int, oldR: Int, oldB: Int) = onScrollChanged()
        override fun onScrollChanged() {
            val parent = container.parent as? View ?: return
            visibleStart = (-container.top).coerceAtLeast(0)
            if (presentingStack) detailStart = SystemUiEditorPage.contentStart(container.top, detailHeader)
            visibleEnd = (parent.height - container.top).coerceAtLeast(0)
        }

        fun release() {
            invalid = true
            container.removeOnLayoutChangeListener(this)
            container.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(container)
            runCatching { view.disposeComposition() }
            runCatching { lifecycle.currentState = Lifecycle.State.DESTROYED }
            recomposer.cancel()
            scope.cancel()
            container.removeView(content)
            container.layoutParams = container.layoutParams.apply { height = original }
            backAction = null
            detailBack = null
            dismissConfirmation = null
        }
    }
}

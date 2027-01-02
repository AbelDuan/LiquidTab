package io.github.offlineglass.hook.adapters.xhs

import android.content.Context
import android.content.res.Resources
import android.system.Os
import io.github.offlineglass.hook.glasmio.GlasmioContext
import io.github.offlineglass.hook.glasmio.GlasmioWindow
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.graphics.Canvas
import io.github.offlineglass.hook.glasmio.GlasmioScene
import io.github.offlineglass.hook.glasmio.GlasmioButtons
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.offset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.icons.SfSymbol
import androidx.compose.ui.graphics.ImageBitmap
import io.github.offlineglass.hook.adapters.xhs.glasmio.LocalXhsIconOnly
import io.github.offlineglass.hook.adapters.xhs.glasmio.LocalXhsIcon
import io.github.offlineglass.hook.adapters.xhs.glasmio.XhsNavigationBar
import io.github.offlineglass.hook.adapters.xhs.glasmio.XhsNavigationWithTrailingItem
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.glassHostHeightPx
import io.github.offlineglass.hook.scaleBottomBarMarginPx
import io.github.offlineglass.hook.adapters.xhs.glasmio.LocalXhsBarHeight
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.offlineglass.hook.compat.XposedBridge
import kotlin.math.roundToInt

private val SampleMargin = 20.dp
internal fun xhsDefaultSidePx(density: Float) = (SampleMargin.value * density).roundToInt()

// AndroidX in the hooked process may belong to a different class loader. Scope both
// the owners and composition to this one view, never replace the Activity's owners.
internal class XhsGlasmio(
    private val host: ViewGroup,
    private val drawScene: (Canvas) -> Unit,
    private val select: (Int) -> Unit,
    val buttons: GlasmioButtons? = null,
    private val channel: Boolean = false,
    private val topAction: View? = null,
    private val shared: io.github.offlineglass.hook.glasmio.GlasmioPanel? = null,
) : SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry
    private val window = GlasmioWindow.acquire(host.context)
    private var observer: ViewTreeObserver? = null
    private var disposed = false
    private var active = true
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!disposed && active != focused) {
            active = focused
            window.focusChanged(focused)
            lifecycle.currentState = if (focused) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
            if (focused) {
                val rebound = nativeScene.windowReady()
                restoreWindowScene()
                refreshTheme()
                if (!rebound) source.rebind()
            }
        }
    }
    // Shared surfaces and XHS buttons use this renderer too. Only the XHS
    // tab row needs page state, glyphs, insets and the two fold endpoints.
    private class HomeTabs(var geometryConfig: GlassConfig, initial: XhsGlasmioGeometry) {
        var geometry by mutableStateOf(initial)
        var measuredInsets: WindowInsets? = null
        var measuredDensity = 0f
        val collapseProgress = mutableFloatStateOf(0f)
        var selected by mutableIntStateOf(0)
        var pendingPage by mutableStateOf<Int?>(null)
        val selectionTimeout = Runnable { pendingPage = null }
        var icons by mutableStateOf<Map<Int, ImageBitmap>>(emptyMap())
        var iconOnly by mutableStateOf(false)
        var entryOrder by mutableStateOf("")
        var hiddenPages by mutableIntStateOf(0)
        var detachedPublish by mutableStateOf(false)
        var detachedSearch by mutableStateOf(false)
        val publish = GlasmioTabItem(2, "发布", SfSymbol.Sparkles)
        val pages = listOf(
            GlasmioTabItem(0, "首页", SfSymbol.House),
            GlasmioTabItem(1, "市集", SfSymbol.Safari),
            publish,
            GlasmioTabItem(3, "消息", SfSymbol.Heart),
            GlasmioTabItem(4, "我", SfSymbol.PersonFilled),
        )
        val searchItem = GlasmioTabItem(XhsSearch.INDEX, "搜索", SfSymbol.Search)
    }

    private val tabs = if (shared == null && buttons == null && topAction == null && !channel) {
        val config = (host as? io.github.offlineglass.hook.GlassHostLayout)?.config ?: GlassConfig()
        HomeTabs(config, measureGeometry(config))
    } else null
    private val lens = if (channel && shared == null) mutableStateOf(ChannelLens(0f, 1f, 0f)) else null

    internal fun enableLensOverscan() {
        nativeScene.isolateInput((18f * host.resources.displayMetrics.density).roundToInt())
        nativeScene.invalidateInput()
        source.rebind()
    }

    fun channelLens(target: ChannelLens) {
        lens?.value = target
    }

    private fun choose(index: Int) {
        val row = tabs ?: return
        clearPendingPage()
        if (index != 2 && index != XhsSearch.INDEX && index != row.selected) {
            row.pendingPage = index
        }
        select(index)
        if ((host as? io.github.offlineglass.hook.GlassHostLayout)?.glasmioColdRequest?.value == null)
            awaitPageConfirmation()
    }

    fun awaitPageConfirmation() {
        val row = tabs ?: return
        if (row.pendingPage != null) view.postDelayed(row.selectionTimeout, 300L)
    }

    fun clearPendingPage() {
        val row = tabs ?: return
        view.removeCallbacks(row.selectionTimeout)
        row.pendingPage = null
    }

    // Video controls have a dedicated plate. For the home and note chrome only
    // the existing native draw pass may paint glass or determine layout.
    private val canvasLayer = if (host is XhsNoteButtons) null else XhsCanvasLayer(host)

    private val source = SceneRefresh(host, canvasLayer)
    private val nativeScene = GlasmioScene(host, drawScene) { source.rebind() }
    private var darkTheme by mutableStateOf(shared?.dark ?: XhsTopTheme.dark(host.context))
    val isDarkTheme get() = darkTheme
    private val themeChanged = Runnable(::refreshTheme)

    fun refreshTheme() {
        // The Compose context exposes module resources for icons. The native
        // window owns theme selection, including XHS's in-app skin override.
        val dark = shared?.dark ?: XhsTopTheme.dark(host.context)
        if (darkTheme == dark) return
        darkTheme = dark
        source.refresh()
    }
    private var wasLive = false
    private var lastScene = Long.MIN_VALUE
    var expand: () -> Unit = {}

    fun setCollapseProgress(progress: Float) {
        tabs?.collapseProgress?.floatValue = progress
    }

    fun setGeometry(config: GlassConfig) {
        val row = tabs ?: return
        row.measuredDensity = 0f
        row.geometryConfig = config
        row.layoutHost()
    }

    private val scroll = ViewTreeObserver.OnScrollChangedListener {
        if (active && host.isShown && host.windowVisibility == android.view.View.VISIBLE && nativeScene.onScroll()) {
            val inputOnly = shared != null && wasLive && nativeScene.canRefreshInput() &&
                (host as? io.github.offlineglass.hook.GlassHostLayout)?.hasLiveSharedInput() == true
            if (shared != null) nativeScene.invalidateInput(inputOnly)
            source.refresh(inputOnly)
        }
    }
    val view = ComposeView(GlasmioContext(host.context))
    private fun restoreWindowScene() {
        val plate = host as? io.github.offlineglass.hook.GlassHostLayout ?: return
        plate.invalidateLiveSceneOnReturn()
        // Focus return already rebinds the live source. Retain the mounted
        // material and gesture state when the bar itself was never hidden.
        if (plate.sharedNavigation && wasLive) shared?.invalidateArtwork()
    }

    fun drawMaterial(canvas: Canvas) {
        if (!disposed && canvas.isHardwareAccelerated) {
            nativeScene.beforePaint()
            try {
                canvasLayer?.paintInto(canvas)
            } finally {
                nativeScene.afterPaint()
            }
        }
    }

    init {
        if (shared != null || channel) {
            // Only tab lenses grow beyond both edges while pressed. Other controls
            // keep their small original offscreen allocation.
            val navigation = (host as? io.github.offlineglass.hook.GlassHostLayout)?.sharedNavigation == true
            nativeScene.isolateInput(if (navigation || channel) (18f * host.resources.displayMetrics.density).roundToInt() else 0)
        }
        XhsGlassFace.listen(host.context)
        XhsGlasmioOptics.prepare(host.context)
        controller.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setParentCompositionContext(window.recomposer)
        if (topAction != null) view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.setContent { Navigation() }
        if (canvasLayer != null) {
            canvasLayer.mount(view)
        } else host.addView(view, FrameLayout.LayoutParams(-1, -1))
        if (host.isAttachedToWindow) observeWindow()
        view.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) = observeWindow()
            override fun onViewDetachedFromWindow(v: android.view.View) {
                unobserveWindow()
                focus.onWindowFocusChanged(false)
            }
        })
        if (shared == null) XhsTopTheme.watch(view, themeChanged)
        nativeScene.attach()
    }

    private fun observeWindow() {
        val next = host.viewTreeObserver
        if (disposed || next === observer) return
        unobserveWindow()
        observer = next
        canvasLayer?.let { next.addOnPreDrawListener(it) }
        next.addOnScrollChangedListener(scroll)
        next.addOnWindowFocusChangeListener(focus)
        if (!active && host.hasWindowFocus()) focus.onWindowFocusChanged(true)
    }

    private fun unobserveWindow() {
        observer?.takeIf { it.isAlive }?.let {
            canvasLayer?.let { layer -> it.removeOnPreDrawListener(layer) }
            it.removeOnScrollChangedListener(scroll)
            it.removeOnWindowFocusChangeListener(focus)
        }
        observer = null
    }

    @Composable
    private fun Navigation() {
        val request = (host as? io.github.offlineglass.hook.GlassHostLayout)?.glasmioColdRequest?.value
        CompositionLocalProvider(
            io.github.offlineglass.hook.adapters.xhs.glasmio.LocalXhsColdRequest provides request
        ) {
            // A hidden plate may retain a compact capture and a full-width lens.
            // Replace both together, only on re-entry.
            androidx.compose.runtime.key(shared?.sceneGeneration) { NavigationContent() }
        }
    }

    @Composable
    private fun NavigationContent() {
        GlasmioTheme(isDark = darkTheme) {
            val capture = rememberLayerBackdrop {
                nativeScene.draw(drawContext.canvas.nativeCanvas)
            }
            // Invalidate Glasmio's backdrop-keyed material recipes without replacing
            // the recorded layer, press/selection state or navigation composition.
            val scene = remember(capture, XhsGlassFace.transparency, XhsGlassFace.face) {
                object : Backdrop by capture {
                    override fun observeSourceChanges(observer: () -> Unit): () -> Unit {
                        val stop = capture.observeSourceChanges(observer)
                        source.observers.add(observer)
                        return { source.observers.remove(observer); stop() }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                // Record the unfiltered scene only into the source layer, never over the page.
                Box(Modifier.fillMaxSize().graphicsLayer().then(source).layerBackdrop(capture))
                GlasmioBackdropProvider(scene) {
                    if (shared != null) {
                        shared.Content(scene)
                        return@GlasmioBackdropProvider
                    }
                    buttons?.let {
                        it.Content()
                        return@GlasmioBackdropProvider
                    }
                    topAction?.let { target ->
                        io.github.neoruaa.glasmio.ui.GlasmioIconButton(
                            onClick = {
                                if (target.isShown && target.isClickable && target.isEnabled) target.performClick()
                            },
                            modifier = Modifier.fillMaxSize(),
                            backdrop = scene,
                            style = io.github.neoruaa.glasmio.glass.GlassSurfaceStyle.Navigation,
                            nativeNavigationFlex = true,
                        ) {}
                        return@GlasmioBackdropProvider
                    }
                    if (lens != null) {
                        XhsChannelGlass(scene, lens)
                        return@GlasmioBackdropProvider
                    }
                    val row = tabs ?: return@GlasmioBackdropProvider
                    val localDensity = LocalDensity.current
                    val barHeight = with(localDensity) { row.geometry.height.toDp() }
                    val layout = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .offset {
                            IntOffset(0, row.geometry.hostGap - row.geometry.bottomAt(row.collapseProgress.floatValue))
                        }
                        .layout { measurable, constraints ->
                            val margin = row.geometry.sideAt(row.collapseProgress.floatValue)
                                .coerceIn(0, (constraints.maxWidth - 1).coerceAtLeast(0) / 2)
                            val child = measurable.measure(constraints.offset(horizontal = -margin * 2))
                            layout(child.width + margin * 2, child.height) { child.placeRelative(margin, 0) }
                        }
                    val visible = remember(row.hiddenPages, row.entryOrder) {
                        val ids = row.pages.indices.filter { row.hiddenPages and (1 shl row.pages[it].key) == 0 }
                        io.github.offlineglass.config.orderedEntries(ids, row.entryOrder).map(row.pages::get)
                    }
                    val shortcut = when {
                        row.detachedSearch -> row.searchItem
                        row.detachedPublish && row.publish in visible -> row.publish
                        else -> null
                    }
                    val entries = if (shortcut == row.publish) visible - row.publish else visible
                    if (entries.none { it != row.publish }) return@GlasmioBackdropProvider
                    CompositionLocalProvider(
                        LocalXhsIcon provides { row.icons[it] },
                        LocalXhsIconOnly provides row.iconOnly,
                        LocalXhsBarHeight provides barHeight,
                    ) {
                        if (shortcut != null) {
                            XhsNavigationWithTrailingItem(
                                items = entries, trailingItem = shortcut, selectedKey = row.pendingPage ?: row.selected,
                                onSelected = ::choose, onReselect = ::choose, onExpand = expand,
                                compactProgress = row.collapseProgress, modifier = layout,
                            )
                        } else {
                            XhsNavigationBar(
                                items = entries, selectedKey = row.pendingPage ?: row.selected, onSelected = ::choose,
                                onReselect = ::choose, onExpand = expand,
                                compactProgress = row.collapseProgress,
                                compactSize = io.github.neoruaa.glasmio.ui.CompactBottomControlSize,
                                modifier = layout,
                            )
                        }
                    }
                }
            }
        }
    }

    fun update(page: Int, artwork: Map<Int, ImageBitmap>, config: GlassConfig) {
        val row = tabs ?: return
        row.iconOnly = config.bottomBarIconOnly
        row.entryOrder = config.entryOrder
        row.hiddenPages = config.hiddenMask
        row.detachedPublish = config.detachedPublish
        row.detachedSearch = config.xhsDetachedSearch && XhsSearch.available
        row.pendingPage?.let { if (row.hiddenPages and (1 shl it) != 0) clearPendingPage() }
        row.icons = artwork
        if (row.pendingPage == page) clearPendingPage()
        if (row.selected != page) {
            row.selected = page
            source.refresh()
        }
        row.layoutHost()
    }

    // Called after capture. A retained node can change pixels without changing
    // identity, and software captures can overwrite the same bitmap in place.
    val presentingSnapshot: Boolean get() = active && !disposed && nativeScene.presentingSnapshot
    fun refreshTexture() {
        if (active && !disposed) source.refresh()
    }

    fun sceneReady(live: Boolean, signature: Long, changed: Boolean, retained: Boolean = false,
                   inputOnly: Boolean = false) {
        if (!active || disposed) return
        val rebound = live != wasLive || signature != lastScene
        if (rebound || changed) {
            val reuse = retained && !rebound
            val bridge = !rebound && inputOnly && shared != null && nativeScene.canRefreshInput()
            if (!reuse && shared != null) nativeScene.invalidateInput(bridge)
            source.refresh(reuse || bridge)
        }
        wasLive = live
        lastScene = signature
    }

    private fun measureGeometry(config: GlassConfig): XhsGlasmioGeometry {
        val density = host.resources.displayMetrics.density
        val side = xhsDefaultSidePx(density)
        val bottomInset = host.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars() or
            WindowInsets.Type.displayCutout())?.bottom ?: 0
        val bottom = maxOf(bottomInset, side)
        return XhsGlasmioGeometry(
            height = glassHostHeightPx(density, config),
            defaultSide = side,
            defaultBottom = bottom,
            expandedSide = scaleBottomBarMarginPx(side, config.fullBarSideMarginPercent),
            expandedBottom = scaleBottomBarMarginPx(bottom, config.bottomBarMarginPercent),
        )
    }

    private fun HomeTabs.layoutHost() {
        val lp = host.layoutParams as? FrameLayout.LayoutParams ?: return
        val density = host.resources.displayMetrics.density
        val insets = host.rootWindowInsets
        if (measuredDensity != density || measuredInsets != insets) {
            measuredDensity = density
            measuredInsets = insets
            geometry = measureGeometry(geometryConfig)
        }
        val next = geometry
        // Reserve both endpoints once. The bar and its glass layers move together
        // inside these bounds without requesting an Android layout on every frame.
        if (lp.width != -1 || lp.height != next.hostHeight || lp.bottomMargin != next.hostGap) {
            lp.width = -1
            lp.height = next.hostHeight
            lp.bottomMargin = next.hostGap
            host.layoutParams = lp
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        unobserveWindow()
        nativeScene.release()
        if (shared == null) XhsTopTheme.unwatch(view)
        clearPendingPage()
        view.disposeComposition()
        if (canvasLayer != null) canvasLayer.unmount(view) else host.removeView(view)
        lifecycle.currentState = Lifecycle.State.DESTROYED
        window.release(host.context, active)
    }
}

internal data class XhsGlasmioGeometry(
    val height: Int,
    val defaultSide: Int,
    val defaultBottom: Int,
    val expandedSide: Int,
    val expandedBottom: Int,
) {
    val hostGap: Int get() = minOf(defaultBottom, expandedBottom)
    val hostHeight: Int get() = height + maxOf(defaultBottom, expandedBottom) - hostGap

    fun sideAt(progress: Float) = marginAt(expandedSide, defaultSide, progress)
    fun bottomAt(progress: Float) = marginAt(expandedBottom, defaultBottom, progress)

    private fun marginAt(expanded: Int, folded: Int, progress: Float): Int =
        (expanded + (folded - expanded) * progress.coerceIn(0f, 1f)).roundToInt()
}

// Invalidate just the source layer during pre-draw. Glasmio notifies all its
// consumers when layerBackdrop records, including the detached control and lens.
// A snapshot write here would defer the notification to another frame.
private class SceneRefresh(private val owner: android.view.View, private val layer: XhsCanvasLayer?) : ModifierNodeElement<SceneRefresh.Node>() {
    private var attached: Node? = null
    val observers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private var queued = false
    private var notifiedAt = Long.MIN_VALUE
    // A traversal queued before pause may never draw. Re-arm both the source
    // and its lens observers even if the returning page has identical bounds.
    fun rebind() {
        queued = false
        notifiedAt = Long.MIN_VALUE
        refresh()
        owner.invalidate()
    }
    fun refresh(retained: Boolean = false) {
        val node = attached ?: return
        if (queued) return
        // This layer already points at the same live Android display list. Only
        // the consumers' optical input caches need to be dropped. Never do this
        // for bitmaps, video, geometry changes or transition snapshots.
        if (retained && observers.isNotEmpty() && owner.isShown) {
            val now = owner.drawingTime
            if (now > 0L && now == notifiedAt) return
            notifiedAt = now
            notifyLayer(null)
            return
        }
        queued = true
        notifyLayer(node)
    }

    // Every observer must drop its own optical cache. Only identical synchronous
    // invalidations at the boundary of the single Compose child can be merged.
    private fun notifyLayer(source: Node?) {
        layer?.beginRefresh()
        try {
            source?.invalidateDraw()
            if (source == null || owner.isShown) observers.forEach { it() }
        } finally {
            layer?.endRefresh()
        }
    }
    override fun create() = Node()
    override fun update(node: Node) = Unit
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)

    inner class Node : Modifier.Node(), DrawModifierNode {
        override fun onAttach() {
            attached = this
            queued = false
            notifiedAt = Long.MIN_VALUE
        }
        override fun onDetach() {
            if (attached === this) {
                attached = null
                queued = false
            }
        }
        override fun ContentDrawScope.draw() {
            queued = false
            drawContent()
        }
    }
}

// Glasmio checks its library once, on first use. A module loaded from DEX can
// have no native search directory even though its installed APK contains the
// matching contour solver. Only extend the module loader, never the app loader.
internal object XhsGlasmioOptics {
    private const val LIB = "glasmio_liquid_menu_sdf"
    private val checked = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var prefetchedDirectory: String? = null

    private fun supportedAbis() = if (android.os.Process.is64Bit()) android.os.Build.SUPPORTED_64_BIT_ABIS
        else android.os.Build.SUPPORTED_32_BIT_ABIS

    // The resource manager already opened the APK. openNonAssetFd accepts
    // uncompressed entries only. Verify the descriptor belongs to the exact
    // module APK, since an AssetManager can also contain splits and overlays.
    fun prefetch(context: Context, resources: Resources) {
        if (checked.get()) return
        runCatching {
            val loader = XhsGlasmioOptics::class.java.classLoader
            if (loader !is dalvik.system.BaseDexClassLoader || loader === context.classLoader ||
                loader.findLibrary(LIB) != null) return
            val apk = XposedBridge.framework().moduleApplicationInfo.sourceDir
            val source = Os.stat(apk)
            for (abi in supportedAbis()) {
                if (checked.get()) return
                val descriptor = try {
                    resources.assets.openNonAssetFd("lib/$abi/${System.mapLibraryName(LIB)}")
                } catch (_: java.io.IOException) { continue }
                descriptor.use {
                    val file = Os.fstat(it.fileDescriptor)
                    if (file.st_dev == source.st_dev && file.st_ino == source.st_ino)
                        prefetchedDirectory = "$apk!/lib/$abi"
                }
                return
            }
        }
    }

    // Only the first real UI consumer may modify the module loader or initialize
    // the native solver. An unfinished or failed prefetch never delays that path.
    fun prepare(context: Context) {
        if (!checked.compareAndSet(false, true)) return
        val loader = io.github.neoruaa.glasmio.glass.LiquidMenuNativeField::class.java.classLoader
        if (loader !is dalvik.system.BaseDexClassLoader || loader === context.classLoader ||
            loader !== XhsGlasmio::class.java.classLoader) return
        runCatching {
            if (loader.findLibrary(LIB) == null) {
                val apk = runCatching { XposedBridge.framework().moduleApplicationInfo.sourceDir }
                    .getOrElse { context.packageManager.getApplicationInfo("io.github.offlineglass", 0).sourceDir }
                val directory = prefetchedDirectory?.takeIf { it.startsWith("$apk!/lib/") }
                    ?: java.util.zip.ZipFile(apk).use { zip ->
                        supportedAbis().firstOrNull {
                            zip.getEntry("lib/$it/${System.mapLibraryName(LIB)}")?.method == java.util.zip.ZipEntry.STORED
                        }?.let { "$apk!/lib/$it" }
                    } ?: return@runCatching false
                org.lsposed.hiddenapibypass.HiddenApiBypass.invoke(
                    dalvik.system.BaseDexClassLoader::class.java, loader, "addNativePath", listOf(directory),
                )
            }
            io.github.neoruaa.glasmio.glass.LiquidMenuNativeField.warmUp()
        }.onFailure {
            android.util.Log.w("LiquidTab", "Glasmio contour acceleration unavailable", it)
        }.onSuccess {
            android.util.Log.i("LiquidTab", "Glasmio native contours=$it")
        }
    }
}

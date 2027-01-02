package io.github.offlineglass.hook.adapters.reddit

import io.github.offlineglass.rendering.snapshotRenderNode
import android.app.Activity
import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.navigation.FeedCollapsePage
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.targets.TargetSpec
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal object RedditAdapter : TargetAdapter {
    override val key = "reddit"
    override val ownsNavigationFinding = true
    override val ownsNavigationDrawing = true
    override val ownsNavigationTap = true
    override val skipNavigationSnapshot = true
    override val nativeSelectionReliable = true
    override val usesContentDarkMode = true
    override val recheckNavigationBindingOnLayout = true
    override val drawsNavigationInOptics = true
    override val usesNavigationOpticalMix = true
    override val persistentNavigationOpticalMix = true
    override val foregroundNavigationOverSelection = true
    override val hasPerFrameScene = true
    override val glasmioLabelInlineActions = true
    // The host remains full-width during a fold. Only the current material
    // contour should cast a shadow, never the expanded Android outline.
    override val suppressPlatformElevation = true
    private var cachedLayout: io.github.offlineglass.hook.adapters.AdapterBarLayout? = null
    private var cachedWidth = 0
    private var cachedMask = 0
    private var cachedSlots = 0
    private var cachedDensity = 0f
    private var cachedPositions: IntArray? = null
    override fun isNavigationEntryDisabled(index: Int, slots: Int) = RedditRoles.nativeIndex(index) < 0
    override fun barLayout(config: io.github.offlineglass.config.GlassConfig, width: Int, height: Int,
                           density: Float, slots: Int): io.github.offlineglass.hook.adapters.AdapterBarLayout? {
        val create = RedditRoles.createIndex
        if (!config.detachedPublish || create !in 0 until slots || slots != RedditRoles.slots ||
            config.hiddenMask and (1 shl create) != 0 || height <= 0 || width <= height + 12f * density) return null
        cachedLayout?.let {
            if (cachedPositions === RedditRoles.positions && cachedWidth == width && cachedSlots == slots && it.actionSize == height.toFloat() &&
                cachedMask == config.hiddenMask && cachedDensity == density && it.actionIndex == create) return it
        }
        val pages = (0 until slots).filter { it != create && RedditRoles.nativeIndex(it) >= 0 && config.hiddenMask and (1 shl it) == 0 }
        if (pages.isEmpty()) return null
        cachedWidth = width
        cachedPositions = RedditRoles.positions
        cachedSlots = slots
        cachedMask = config.hiddenMask
        cachedDensity = density
        val left = width - height.toFloat()
        return io.github.offlineglass.hook.adapters.AdapterBarLayout(
            mainWidth = left - 12f * density, actionLeft = left, actionSize = height.toFloat(),
            actionIndex = create, navigationIndices = pages,
        ).also { cachedLayout = it }
    }
    override fun pageFeedCollapseEnabled(config: io.github.offlineglass.config.GlassConfig) = config.feedScrollCollapse
    private val sessions = WeakHashMap<Activity, Session>()
    private var expandedFraction = 1f
    private var expansion: RedditExpansion? = null
    private var paddingHookInstalled = false
    private var expansionScreen = java.lang.ref.WeakReference<Any>(null)
    private fun bindExpansion(screen: Any) {
        // Resolve once per screen, including failures. The scroll callback is hot.
        if (expansionScreen.get() === screen) return
        expansionScreen = java.lang.ref.WeakReference(screen)
        expansion = null
        expansion = runCatching { RedditExpansion.bind(screen) }
            .onFailure { XposedBridge.log("[LiquidTab][Reddit] expansion lookup failed: $it") }.getOrNull()
        if (expansion == null) {
            XposedBridge.log("[LiquidTab][Reddit] no unique navigation animation state on screen or transition controller")
        } else sampleExpansion()
    }
    private fun sampleExpansion() {
        expansion?.let { state -> runCatching { state.value() }.onSuccess { expandedFraction=it }
            .onFailure { XposedBridge.log("[LiquidTab][Reddit] expansion state rejected: $it"); expansion=null } }
    }
    override fun installHooks(lpparam: io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage.LoadPackageParam, spec: TargetSpec) {
        runCatching {
            val search = lpparam.classLoader.loadClass("com.reddit.typeahead.TypeaheadResultsScreen")
            val content = search.superclass!!.declaredMethods.single { method ->
                java.lang.reflect.Modifier.isAbstract(method.modifiers) && method.returnType == Void.TYPE &&
                    method.parameterCount == 2 && method.parameterTypes.first().isInterface &&
                    method.parameterTypes.last() == Integer.TYPE
            }
            XposedBridge.hookMethod(search.getDeclaredMethod(content.name, *content.parameterTypes), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!param.hasThrowable()) sessions.values.singleOrNull { it.content.hasWindowFocus() }?.onSearchComposed()
                }
            })
            fun observeHome(screen: String, feed: Boolean) {
                runCatching {
                    val home = lpparam.classLoader.loadClass(screen)
                    val compose = home.getDeclaredMethod(content.name, *content.parameterTypes)
                    XposedBridge.hookMethod(compose, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!param.hasThrowable()) sessions.values.singleOrNull { it.content.hasWindowFocus() }
                                ?.onHomeComposed(feed)
                        }
                    })
                }.onFailure { XposedBridge.log("[LiquidTab][Reddit] home composition unavailable: $it") }
            }
            observeHome("com.reddit.feedslegacy.switcher.impl.homepager.compose.HomePagerScreen", false)
            observeHome("com.reddit.feeds.home.impl.ui.HomeFeedScreen", true)
        }.onFailure { XposedBridge.log("[LiquidTab][Reddit] search composition unavailable: $it") }
        runCatching {
            val screen = lpparam.classLoader.loadClass("com.reddit.launch.bottomnav.BottomNavScreen")
            runCatching { RedditRoles.install(screen) }
                .onFailure { XposedBridge.log("[LiquidTab][Reddit] create role unavailable: $it") }
            // APK call-chain evidence: the screen's sole interface float callback
            // receives the feed's native expandedFraction and drives its Animatable.
            XposedBridge.hookAllConstructors(screen, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!param.hasThrowable()) bindExpansion(param.thisObject)
                }
            })
            val callback = screen.declaredMethods.filter { m ->
                m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType)) &&
                    screen.interfaces.any { api -> api.methods.any { it.name == m.name && it.parameterTypes.contentEquals(m.parameterTypes) } }
            }.singleOrNull() ?: error("native expanded-fraction callback ambiguous")
            XposedBridge.hookMethod(callback, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    bindExpansion(param.thisObject)
                    // HomePager has already consumed the real offset. Only the
                    // bottom screen drops its composable (including click actions)
                    // at exactly zero. Retain it at the same rounded offscreen
                    // pixel while the shared fold owns the verified home bar.
                    if (param.args[0] == 0f) {
                        sessions.values.singleOrNull { it.retainsFoldActions }?.nativeTravelHeight
                            ?.takeIf { it > 0 }?.let { param.args[0] = .25f / it }
                    }
                    sessions.values.forEach { it.requestVisibilityFrame() }
                }
            })
        }.onFailure { XposedBridge.log("[LiquidTab][Reddit] native visibility contract failed: $it") }
        runCatching {
            val pager = lpparam.classLoader.loadClass(
                "com.reddit.feedslegacy.switcher.impl.homepager.compose.HomePagerScreen",
            )
            // This provider feeds LazyColumn content padding in HomeFeedScreen.
            // Preserve the status-bar allowance at the list start after removing
            // the separate, fixed inset from the viewport.
            val padding = RedditReflection.homePadding(pager) ?: error("home padding provider missing or ambiguous")
            val activity = RedditReflection.method(pager) {
                it.returnType == Activity::class.java && it.parameterCount == 0 &&
                    it.declaringClass.name.startsWith("com.reddit.navstack.")
            } ?: error("home window owner missing or ambiguous")
            XposedBridge.hookMethod(padding, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val original = param.result as? Float ?: return
                    val owner = activity.invoke(param.thisObject) as? Activity ?: return
                    if (owner.isFinishing || owner.isDestroyed || !original.isFinite() || original < 0f) return
                    // HomeFeed can compose before the first window scan or before
                    // focus returns. Read this pager's own window, never a sibling.
                    val session = sessions[owner]
                    val inset = if (session != null && session.hasMeasuredFeed) session.homeContentTopInset else {
                        val decor = owner.window?.peekDecorView() ?: return
                        if (!HookConfigReader.read(owner, spec.packageName).enabled) return
                        val top = decor.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.statusBars())?.top ?: return
                        top / decor.resources.displayMetrics.density
                    }
                    if (inset > 0f) param.result = original + inset
                }
            })
            paddingHookInstalled = true
        }.onFailure { XposedBridge.log("[LiquidTab][Reddit] home content padding contract failed: $it") }
    }

    override fun beforeNavigationScan(activity: Activity) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        sessions.getOrPut(activity) { Session(content) }.refresh()
    }
    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? =
        sessions.values.filter { it.content.rootView === root.rootView && it.ready }
            .singleOrNull()?.let { NavigationCandidate(it.proxy, it.slotCount, 1000) }
    override fun acceptsNavigationSource(navigation: ViewGroup) = navigation is Source
    override fun navigationHostContainer(content: ViewGroup): ViewGroup =
        sessions.values.singleOrNull { it.content === content }?.drawerContent ?: content
    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int? =
        (group as? Source)?.session?.slotCount
    override fun createNavigationState(context: android.content.Context): AppNavigationState = State()

    private class Source(val session: Session) : FrameLayout(session.content.context) {
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; isClickable = false }
    }
    private class Artwork(val layout: Any, var node: RenderNode = RenderNode("reddit-native-tab")) {
        var pending = RenderNode("reddit-native-tab-pending")
        var image: android.graphics.Bitmap? = null
        var badgeImage: android.graphics.Bitmap? = null
        var recorded = false
        var requested = true
    }
    private class Session(val content: ViewGroup) {
        private fun reportBinding(name: String, message: String) {
            val app = content.context.applicationContext ?: return
            io.github.offlineglass.hook.HookConfigReader.onStartupWorker {
                app.getExternalFilesDir(null)?.resolve(name)?.writeText(message)
            }
        }
        val proxy = Source(this)
        private val proxyOrigin = IntArray(2)
        val slotCount get() = RedditRoles.positions?.size ?: binding?.tabs?.size ?: 0
        private val semantics = RedditSemantics()
        private val feedInsets = RedditFeedInsets()
        private val inbox = RedditInbox()
        private val search: RedditSearch = RedditSearch {
            onHomeComposed(false)
            if (topChrome.awaitingStrip) searchPending = true
        }
        private var searchPending = false
        private var returningHome = false
        private var homeReady = false
        private var homeRetries = 0
        private var feedComposed = false
        private var revealChecked = false
        fun onHomeComposed(feed: Boolean) {
            if (!search.active) return
            if (!returningHome) {
                returningHome = true
                homeRetries = 2
                feedComposed = false
                revealChecked = false
            } else if (!feed || feedComposed) return
            // The pager can publish the menu before the feed and tab strip.
            // Accept one later feed composition, coalesced into pre-draw.
            if (feed) feedComposed = true
            searchPending = true
            content.postInvalidateOnAnimation()
        }
        fun onSearchComposed() { if (!search.active) searchPending = true }
        private val topChrome = RedditTopChrome()
        private var drawer: RedditDrawer? = null
        val drawerContent get() = drawer?.content
        private var homeVisible = false
        val hasMeasuredFeed get() = feedInsets.hasFeed
        val homeContentTopInset get() = if (homeVisible) feedInsets.contentTopInsetDp else 0f
        private val homePage = FeedCollapsePage("reddit-home")
        private var folding = false
        val feedPage get() = homePage.takeIf { homeVisible && available && ready && drawer?.showing != true }
        val navigationFraction get() = when {
            search.active -> 0f // Home semantics can survive behind the editor and IME.
            folding && homeVisible -> 1f
            else -> expandedFraction
        }
        private val canDriveNavigation get() = expansion != null || (folding && homeVisible)
        fun updateFolding(enabled: Boolean) {
            folding = enabled && content.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        val drawerChromeFraction get() = drawer?.chromeFraction ?: 1f
        var binding: RedditSemantics.Binding? = null; private set
        var active = false
        private var ownsNativeVisuals = false
        private var available = true
        private var lastRefresh = 0L
        private var lastBindingCheck = 0L
        private var lastReport = ""
        private var artworkTheme = content.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        private var maskFailureReported=false
        private var maskStatus: Boolean? = null
        val nativeTravelHeight get() = binding?.bounds?.height()
        val retainsFoldActions get() = folding && homeVisible && active && ownsNativeVisuals &&
            content.hasWindowFocus() && binding?.owner?.isAttachedToWindow == true
        private fun ensureNativeMask(b: RedditSemantics.Binding): Boolean {
            val result=runCatching { RedditNativeLayer.bind(b.maskLayout,b.root.javaClass,b.draw.parameterTypes) }.getOrDefault(false)
            if(maskStatus!=result) {
                maskStatus=result
                reportBinding("liquidtab-reddit-layer.txt",
                    "pid=${android.os.Process.myPid()} bound=$result masked=${RedditNativeLayer.isMasked(b.maskLayout)}\n")
            }
            if(!result && !maskFailureReported) {
                maskFailureReported=true
                XposedBridge.log("[LiquidTab][Reddit] native composite layer contract unavailable")
            }
            return result
        }
        private var artworks = emptyList<Artwork>()
        private val hooks = ArrayList<XC_MethodHook.Unhook>()
        private var recording = false
        private val artworkSource = android.graphics.Rect()
        private val artworkDestination = android.graphics.RectF()
        private val artworkPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val labelPaint = io.github.offlineglass.hook.navigation.TextNavigationStyle.labelPaint()
        private var captureArtwork: (() -> Unit)? = null
        private var host: java.lang.ref.WeakReference<View>? = null
        val ready get() = canDriveNavigation && binding != null && proxy.isAttachedToWindow && binding!!.owner.isShown &&
            artworks.size == binding!!.tabs.size && artworks.all { it.recorded }
        private var firstFrame = true
        private val chromeFrame = android.view.ViewTreeObserver.OnPreDrawListener {
            if (returningHome && !revealChecked && search.homeReveal > 0f) {
                revealChecked = true
                if (!homeReady || topChrome.awaitingStrip) searchPending = true
            }
            if (searchPending || (search.active && search.detached())) {
                searchPending = false
                refresh(true)
                if (returningHome && (!homeReady || topChrome.awaitingStrip) && homeRetries > 0) {
                    homeRetries--
                    searchPending = true
                    content.postInvalidateOnAnimation()
                }
            }
            if (firstFrame) {
                firstFrame = false
                if (binding == null) refresh(true)
            }
            // The top controls and drawer have their own native positions. They
            // must advance even while the bottom host is awaiting installation.
            if (topChrome.ownsVisuals || ownsNativeVisuals) {
                drawer?.updateChrome()
                val reveal = if (returningHome && homeReady && search.active) search.homeReveal else 0f
                val showHeader = homeReady && !search.active
                topChrome.frame(drawer, showHeader || reveal > 0f, if (showHeader) 1f else reveal,
                    search.sharedHomeDrawn)
            }
            true
        }
        init {
            proxy.visibility = View.INVISIBLE
            content.addView(proxy, FrameLayout.LayoutParams(1, 1))
            // The first scanner callback may run before Compose has completed
            // layout. Resolve once immediately before the first drawable frame,
            // rather than leaving native chrome visible until the delayed retry.
            content.viewTreeObserver.addOnPreDrawListener(chromeFrame)
            // The async home feed may publish semantics after the bottom bar is ready.
            for (delay in listOf(500L, 1500L, 3500L)) {
                content.postDelayed({
                    if (content.isAttachedToWindow && (!feedInsets.hasFeed || !topChrome.ownsVisuals)) refresh(force = true)
                }, delay)
            }
            content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnPreDrawListener(chromeFrame)
                    drawer?.dispose()
                    topChrome.clear()
                    inbox.clear()
                    search.clear()
                    feedInsets.clear()
                    clear(); (proxy.parent as? ViewGroup)?.removeView(proxy)
                    sessions.entries.removeAll { it.value === this@Session }
                }
            })
        }
        // Window-scoped positive and negative capability cache. The live View
        // tree remains authoritative when Compose replaces or detaches a root.
        private val semanticsTypes = java.util.IdentityHashMap<Class<*>, Boolean>()
        private fun hasSemanticsOwner(type: Class<*>): Boolean {
            semanticsTypes[type]?.let { return it }
            val result = runCatching {
                val getter = type.getMethod("getSemanticsOwner")
                !java.lang.reflect.Modifier.isStatic(getter.modifiers) && !getter.returnType.isPrimitive
            }.getOrDefault(false)
            if (semanticsTypes.size < 256) semanticsTypes[type] = result
            return result
        }

        fun refresh(force: Boolean = false) {
            val now = SystemClock.uptimeMillis()
            if (!force && now - lastRefresh < 350L) return
            if (!force && binding?.owner?.let { !it.isDirty && !it.isLayoutRequested } == true && now-lastRefresh < 2000L) return
            if (!content.isAttachedToWindow || content.width <= 0 || content.height <= 0) return
            lastRefresh = now
            val config = HookConfigReader.read(content.context, "com.reddit.frontpage")
            if (!config.enabled) { deactivate(); return }
            if (!active) updateFolding(config.feedScrollCollapse)
            if (drawer == null) drawer = RedditDrawer.find(content)
            // Native alpha/height change without changing tab identities or artwork.
            // Clipped accessibility bounds during that animation are not a rebind.
            val bottomAnimating = ownsNativeVisuals && expandedFraction < .999f && binding?.owner?.isAttachedToWindow == true
            if (!force && !search.active && bottomAnimating && (!folding || now - lastBindingCheck < 1500L)) return
            lastBindingCheck = now
            val owners = ArrayList<View>()
            var visited = 0
            fun visit(view: View, depth: Int) {
                if (depth > 20 || visited++ >= 1600 || view === proxy || view is GlassHostLayout || !view.isShown) return
                if (hasSemanticsOwner(view.javaClass)) owners += view
                if (view is ViewGroup) for (i in 0 until view.childCount) {
                    if (visited >= 1600) break
                    visit(view.getChildAt(i), depth + 1)
                }
            }
            visit(content, 0)
            val feeds = ArrayList<Any>()
            val headers = ArrayList<List<RedditSemantics.TopControl>>()
            var strip: RedditSemantics.Channels? = null
            var stripStatus = "no channels"
            val matches = owners.mapNotNull { owner ->
                semantics.read(owner).also {
                    semantics.homeFeedLayout?.let(feeds::add)
                    if (semantics.topControls.isNotEmpty()) {
                        headers += semantics.topControls
                        strip = semantics.channels
                        stripStatus = semantics.channelStatus
                    }
                }
            }
            val next = matches.singleOrNull()
            search.bind(semantics.expandedSearch.takeIf { owners.size == 1 }, owners.singleOrNull(), drawer, config)
            if (!search.active) returningHome = false
            inbox.bind(semantics.notificationList, next?.takeIf { it.owner === owners.singleOrNull() && ownsNativeVisuals })
            if (next != null && !bottomAnimating) RedditRoles.sync(next.owner, next.labels)
            // Keep native safe insets if the list provider cannot be verified.
            if (paddingHookInstalled) feedInsets.bind(feeds.singleOrNull(), next ?: binding)
            homeVisible = feeds.size == 1 && !search.active
            val renderer = (next ?: binding)?.takeIf { it.owner === owners.singleOrNull() }
            val selected = renderer?.tabs?.singleOrNull { it.entry.selected == true }
            val homeSlot = RedditRoles.positions?.firstOrNull()
            val homeSelected = homeSlot != null && selected != null && renderer?.tabs?.getOrNull(homeSlot) === selected
            val row = headers.singleOrNull().takeIf { renderer != null && (feeds.size == 1 || homeSelected) }.orEmpty()
            if (search.active && row.size == 2) search.bindHome(row.last().entry.layout)
            if (!search.active || returningHome || (row.isNotEmpty() && !topChrome.matches(row))) {
                topChrome.bind(row, renderer, drawer, config, strip)
            }
            homeReady = topChrome.matches(row)
            feedInsets.clearToolbarBackground = topChrome.ownsVisuals
            val report = if (next == null) "native fallback: ${if (matches.size > 1) "multiple bottom bars" else semantics.failure}" else "verified ${next.tabs.size} native tabs"
            val diagnostic = "$report\n${feedInsets.status}\n${topChrome.status}\nexpansionBound=${expansion != null}" +
                "\npaddingHook=$paddingHookInstalled folding=$folding iconOnly=${config.bottomBarIconOnly} labels=${next?.labels?.size}" +
                "\n$stripStatus glass=${topChrome.channelStatus} gradient=${config.topGradientBlurEnabled} header=$homeReady" +
                "\ncreate=${RedditRoles.createIndex} detached=${config.detachedPublish} hidden=${config.hiddenMask} inbox=${inbox.status}" +
                "\nsearch=${search.status} synced=${RedditRoles.synced} mapping=${RedditRoles.positions?.contentToString()}"
            if (diagnostic != lastReport) {
                lastReport = diagnostic
                XposedBridge.log("[LiquidTab][Reddit] $report")
                reportBinding("liquidtab-reddit-binding.txt",
                    "pid=${android.os.Process.myPid()} owners=${owners.size} matches=${matches.size} feeds=${feeds.size}\n$diagnostic\n")
            }
            if (bottomAnimating) {
                // Native bounds disappear while collapsed. Keep the verified
                // expanded geometry, but never route a click to a retired tab.
                if (folding) {
                    val old = binding ?: return
                    if (next != null && next.owner === old.owner && next.bar.layout === old.bar.layout &&
                        next.tabs.size == old.tabs.size && next.tabs.indices.all {
                            next.tabs[it].entry.layout === old.tabs[it].entry.layout
                        }) {
                        available = true
                        binding = old.copy(tabs = next.tabs.mapIndexed { i, tab -> tab.copy(bounds = old.tabs[i].bounds) })
                    } else if (!homeVisible) available = false
                }
                return
            }
            // Do not suppress an unclaimed native bar when the animation
            // contract is missing. Keep existing ownership across a rebind.
            if (!canDriveNavigation) return
            if (next == null) {
                // A native scroll collapse can temporarily remove semantics/bounds.
                // Keep the already-verified native draw mask through that transition.
                if (binding?.owner?.isAttachedToWindow == true && ownsNativeVisuals) {
                    available=false
                    return
                }
                clear(); return
            }
            available=true
            val previous = binding
            val unchanged = previous != null && previous.owner === next.owner && previous.bar.layout === next.bar.layout &&
                previous.maskLayout === next.maskLayout &&
                previous.tabs.size == next.tabs.size &&
                previous.tabs.indices.all { previous.tabs[it].entry.layout == next.tabs[it].entry.layout }
            if (!unchanged) {
                // Acquire the new native visual branch before releasing any old
                // binding. Artwork/host readiness must never expose native pixels.
                if(!ensureNativeMask(next))return
                clear(restoreNative=false)
                binding = next
                ownsNativeVisuals=true
                artworks = next.tabs.map { Artwork(it.entry.layout) }
                if (!install(next)) { clear(); return }
                captureArtwork?.invoke()
                next.invalidateLayers.invoke(null, next.root)
                next.owner.invalidate()
            } else {
                val theme=content.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                val changed = previous.bounds != next.bounds || artworkTheme != theme
                val resized = previous.bounds.width() != next.bounds.width() || previous.bounds.height() != next.bounds.height()
                next.tabs.forEachIndexed { i, tab ->
                    if (changed || previous.tabs[i].revision != tab.revision) artworks[i].requested = true
                    if (resized) artworks[i].recorded = false
                }
                binding = next
                if(ownsNativeVisuals) ensureNativeMask(next)
                artworkTheme=theme
                if (artworks.any { it.requested }) {
                    captureArtwork?.invoke()
                }
            }
            val pos = proxyOrigin.also(content::getLocationOnScreen)
            val b = next.bounds
            val lp = proxy.layoutParams as FrameLayout.LayoutParams
            if (lp.width != b.width() || lp.height != b.height() || lp.leftMargin != b.left-pos[0] || lp.topMargin != b.top-pos[1]) {
                lp.width=b.width();lp.height=b.height();lp.leftMargin=b.left-pos[0];lp.topMargin=b.top-pos[1]
                proxy.layoutParams=lp
            }
            proxy.visibility = if (artworks.all { it.recorded }) View.VISIBLE else View.INVISIBLE
        }
        fun attach(host: View) {
            if (active && this.host?.get() === host) return
            if(binding?.let(::ensureNativeMask)!=true)return
            this.host = java.lang.ref.WeakReference(host); active = true; ownsNativeVisuals=true
            binding?.let { it.invalidateLayers.invoke(null,it.root); it.owner.invalidate() }
        }
        fun requestVisibilityFrame() { host?.get()?.postInvalidateOnAnimation(); content.invalidate() }
        fun releaseHost() {
            active=false;host=null
            // Host recreation is not permission to display native chrome. Only
            // an explicit disabled config or the window teardown releases it.
            if(!HookConfigReader.read(content.context,"com.reddit.frontpage").enabled)deactivate()
        }
        fun deactivate() {
            inbox.clear()
            search.clear()
            drawer?.dispose()
            topChrome.clear()
            feedInsets.clearToolbarBackground = false
            feedInsets.clear()
            if (!active && host == null && !ownsNativeVisuals) return
            active = false; ownsNativeVisuals=false; host = null
            binding?.let { RedditNativeLayer.clear(it.maskLayout) }
            RedditNativeLayer.restoreRetired()
            binding?.let { it.invalidateLayers.invoke(null,it.root);it.owner.invalidate() }
        }
        fun allowsNavigation() = available && ready && navigationFraction > 0f && drawerChromeFraction > 0f
        private fun clear(restoreNative: Boolean = true) {
            binding?.let { if(restoreNative) RedditNativeLayer.clear(it.maskLayout) else RedditNativeLayer.retire(it.maskLayout) }
            if(restoreNative)RedditNativeLayer.restoreRetired()
            active = false
            ownsNativeVisuals=false
            hooks.forEach { it.unhook() }; hooks.clear()
            captureArtwork=null
            artworks.forEach { it.node.discardDisplayList();it.pending.discardDisplayList();it.image=null }; artworks = emptyList()
            binding?.owner?.invalidate(); binding = null
            proxy.visibility = View.INVISIBLE
        }
        private fun install(b: RedditSemantics.Binding): Boolean = runCatching {
            val nativeCanvasField = b.canvasField
            val wrapper = b.canvasType.getConstructor().newInstance()
            var normalizeFirstTranslation = false
            val normalize=object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (recording && normalizeFirstTranslation && param.thisObject === wrapper) {
                        // LayoutNode.draw starts with its parent's placement offset.
                        // The retained image is local to this native tab, independent
                        // of which ancestor Compose graphics layer is recording it.
                        normalizeFirstTranslation = false
                        param.result = null
                    }
                }
            }
            captureArtwork = capture@ {
                val current=binding ?: return@capture
                val normalizeHandle=XposedBridge.hookMethod(b.translate,normalize)
                try {
                for ((index,art) in artworks.withIndex()) {
                    if(!art.requested)continue
                    val tab = current.tabs[index]
                    val rect = tab.bounds
                    val badge = tab.badge
                    val parents = ArrayList<Any>()
                    if (badge != null) {
                        val type = current.root.javaClass
                        val parent = RedditReflection.method(type) { it.parameterCount == 0 && it.returnType == type }
                        var cursor: Any? = badge
                        repeat(12) {
                            val node = cursor ?: return@repeat
                            parents += node
                            cursor = if (node === art.layout) null else parent?.invoke(node)
                        }
                    }
                    var badgeOnly = false
                    var insideBadge = false
                    var sawBadge = false
                    val badgeHook = if (badge != null && badge !== art.layout && parents.lastOrNull() === art.layout) {
                        XposedBridge.hookMethod(current.draw, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!recording || param.args[0] !== wrapper) return
                                val node = param.thisObject
                                if (node === badge) {
                                    sawBadge = true
                                    if (badgeOnly) insideBadge = true else param.result = null
                                } else if (badgeOnly && !insideBadge && parents.none { it === node }) {
                                    param.result = null
                                }
                            }
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (param.args[0] === wrapper && param.thisObject === badge) insideBadge = false
                            }
                        })
                    } else null
                    fun record(): android.graphics.Bitmap? {
                    art.pending.setPosition(0,0,rect.width(),rect.height())
                    val canvas=art.pending.beginRecording(rect.width(),rect.height())
                    var success=false
                    recording=true;normalizeFirstTranslation=true
                    try {
                        nativeCanvasField.set(wrapper,canvas)
                        current.draw.invoke(art.layout,wrapper,null)
                        success=true
                    } catch(error: Throwable) {
                        XposedBridge.log("[LiquidTab][Reddit] independent artwork contract failed: $error")
                    } finally {
                        nativeCanvasField.set(wrapper,Canvas())
                        recording=false;art.pending.endRecording()
                    }
                    return if (success) runCatching {
                        snapshotRenderNode(art.pending,rect.width(),rect.height())
                    }.getOrNull() else null
                    }
                    try {
                        val image = record() ?: continue
                        badgeOnly = true
                        val badgeImage = if (sawBadge) record() ?: continue else null
                        art.image = image
                        art.badgeImage = badgeImage
                    } finally {
                        badgeHook?.unhook()
                    }
                    val old=art.node;art.node=art.pending;art.pending=old
                    art.recorded=true;art.requested=false
                }
                } finally { normalizeHandle.unhook() }
                host?.get()?.invalidate()
            }
            true
        }.onFailure { XposedBridge.log("[LiquidTab][Reddit] draw binding rejected: $it") }.getOrDefault(false)
        fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
            val b = binding ?: return
            if (!ready || !canvas.isHardwareAccelerated) return
            val density = frame.density
            val iconHeight = (24f * density).roundToInt().coerceAtLeast(1)
            val split = (8f * density).roundToInt() + iconHeight
            val slotWidth = frame.artworkSlotWidth
            val iconSize = minOf(frame.glasmioIconPx, slotWidth) *
                (if (frame.glasmio) 1f else frame.iconScale)
            val scale = iconSize / iconHeight
            val line = 12f * frame.scaledDensity
            val gap = density
            frame.enabledIndices.forEachIndexed { visual, index ->
                val native = RedditRoles.nativeIndex(index)
                val tab = b.tabs.getOrNull(native) ?: return@forEachIndexed
                val art = artworks.getOrNull(native) ?: return@forEachIndexed
                val image = art.image ?: return@forEachIndexed
                val cx = (visual + .5f) * slotWidth + 4f * density
                frame.drawFeedArtwork(canvas, visual, index, cx) {
                    // Glasmio requests just the glyph when it owns the XHS label
                    // column. Other materials use the same centered 28/58 geometry.
                    val caption = if (frame.iconOnly) 0f else frame.labelFraction(index)
                    val iconY = (frame.height - (line + gap) * caption) * .5f
                    val half = image.width * scale * .5f
                    val bottom = iconY + iconSize * .5f
                    val end = split.coerceAtMost(image.height)
                    artworkSource.set(0, 0, image.width, end)
                    artworkDestination.set(cx - half, bottom - end * scale, cx + half, bottom)
                    canvas.drawBitmap(image, artworkSource, artworkDestination, artworkPaint)
                    if (caption > 0f) {
                        val label = tab.label
                        if (label != null) {
                            labelPaint.textSize = 10f * frame.scaledDensity * frame.height / (58f * density)
                            labelPaint.color = if (frame.darkGlass) android.graphics.Color.WHITE else android.graphics.Color.BLACK
                            labelPaint.alpha = (255 * caption).roundToInt()
                            val baseline = bottom + gap + (line - labelPaint.ascent() - labelPaint.descent()) * .5f
                            canvas.drawText(label, cx, baseline, labelPaint)
                        } else {
                            // Preserve the native caption when its semantics are merged.
                            val top = end + (2f * density).roundToInt()
                            val last = image.height - (2f * density).roundToInt()
                            if (last > top) {
                                val w = minOf(slotWidth, image.width * line / (last - top))
                                artworkSource.set(0, top, image.width, last)
                                artworkDestination.set(cx - w / 2f, bottom + gap, cx + w / 2f, bottom + gap + line)
                                artworkPaint.alpha = (255 * caption).roundToInt()
                                canvas.drawBitmap(image, artworkSource, artworkDestination, artworkPaint)
                                artworkPaint.alpha = 255
                            }
                        }
                    }
                    // Keep the independently recorded count on its native icon anchor.
                    art.badgeImage?.let { badge ->
                        val save = canvas.save()
                        canvas.translate(cx - half, bottom - split * scale)
                        canvas.scale(scale, scale)
                        canvas.drawBitmap(badge, 0f, 0f, artworkPaint)
                        canvas.restoreToCount(save)
                    }
                }
            }
        }
        fun click(index: Int, detached: Boolean): Boolean {
            val previous = binding
            refresh(true) // Never dispatch a callback retained across native screen reconstruction.
            if (detached && (index != RedditRoles.createIndex || previous?.labels != binding?.labels)) return false
            if (folding && expandedFraction < .999f && previous === binding) return false
            if (!available || !ready || navigationFraction <= 0f ||
                drawer?.showing == true || drawerChromeFraction <= 0f) return false
            val tab = binding?.tabs?.getOrNull(RedditRoles.nativeIndex(index)) ?: return false
            return semantics.click(tab).also { if (it) {
                if (index == RedditRoles.createIndex) {
                    available = false
                    host?.get()?.alpha = 0f
                    content.postDelayed({ if (content.isAttachedToWindow) refresh(true) }, 420L)
                } else content.post { refresh(true) }
                lastRefresh = 0
            } }
        }
    }
    private class State : AppNavigationState {
        private var session: Session? = null
        override val glasmioTabLabels get() = RedditRoles.titles
        override fun feedCollapsePage(host: GlassHostLayout) = session?.feedPage
        override fun feedCollapseGestureScene(): View? = session?.binding?.owner
        override fun resolveBackdropScene(host: View): View? = session?.binding?.owner
        override fun backdropSceneViews(content: ViewGroup, hostIndex: Int): List<View>? =
            session?.binding?.owner?.let(::listOf)
        override fun pauseBackdropWork(host: View): Boolean =
            session?.drawerChromeFraction == 0f || !host.hasWindowFocus()
        override val readyForDrawing get() = session?.ready == true
        override fun prepare(source: ViewGroup?, schedule: (Long, () -> Unit) -> Unit) { session=(source as? Source)?.session }
        override fun onHostPreDraw(host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
                                   density: Float, barHeightPx: Int, surfaceColor: () -> Int) {
            // prepare() runs on the draw path. Bind before the visibility decision so a
            // newly created, initially hidden host can reach its first draw at all.
            session = (source as? Source)?.session ?: session
            sampleExpansion()
            session?.let { s ->
                s.updateFolding((host as? GlassHostLayout)?.config?.feedScrollCollapse == true)
                s.refresh()
                if (!enabled) s.deactivate() else if (s.ready) s.attach(host)
            }
            val fraction = (session?.navigationFraction ?: expandedFraction) * (session?.drawerChromeFraction ?: 1f)
            host.alpha=fraction
            // Native placement uses round((1-fraction) * native measured height),
            // not the reconstructed capsule's different height (verified fallback DEX).
            host.translationY=((1f-fraction)*(session?.nativeTravelHeight ?: host.height)).roundToInt().toFloat()
        }
        override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int? =
            session?.binding?.tabs?.indexOfFirst { it.entry.selected == true }?.let(RedditRoles::slot)?.takeIf { it >= 0 }
        override fun pageAllowsNavigation(root: View?): Boolean = session?.allowsNavigation() == true
        override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) { session?.draw(canvas,frame) }
        override fun drawForeground(canvas: Canvas, frame: AdapterNavigationFrame,
                                    selectionPath: android.graphics.Path, drawSource: () -> Unit): Boolean {
            val mix=frame.navigationOpticalMix.coerceIn(0f,1f)
            if(mix<=0f || selectionPath.isEmpty) { drawSource();return true }
            val outside=canvas.save()
            canvas.clipOutPath(selectionPath)
            drawSource()
            canvas.restoreToCount(outside)
            if(mix<1f) {
                val inside=canvas.save()
                canvas.clipPath(selectionPath)
                canvas.saveLayerAlpha(0f,0f,frame.width.toFloat(),frame.height.toFloat(),((1f-mix)*255f).toInt())
                drawSource()
                canvas.restoreToCount(inside)
            }
            return true
        }
        private val plus = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        override fun drawAppBadgeOverlay(canvas: Canvas, host: View, contentScale: Float) {
            val glass = host as? GlassHostLayout ?: return
            val layout = glass.animatedNavigationLayout() ?: return
            if (layout.actionSize <= 0 || layout.actionIndex != RedditRoles.createIndex) return
            val cx = layout.actionLeft + layout.actionSize * .5f
            val cy = layout.actionCenterY(host.height.toFloat())
            val arm = layout.actionSize * .19f
            plus.color = if (glass.isDarkGlass()) 0xffeeeeee.toInt() else 0xff242424.toInt()
            plus.strokeWidth = layout.actionSize * .043f
            canvas.drawLine(cx - arm, cy, cx + arm, cy, plus)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, plus)
        }
        override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int) =
            session?.click(index, (host as? GlassHostLayout)?.animatedNavigationLayout()?.actionIndex == index) == true
        override fun includeNavigationInIndicatorScene(surfaceActive: Boolean) = true
        override fun onHostDetached() { session?.releaseHost() }
        override fun dispose() { session?.releaseHost(); session=null }
    }
}


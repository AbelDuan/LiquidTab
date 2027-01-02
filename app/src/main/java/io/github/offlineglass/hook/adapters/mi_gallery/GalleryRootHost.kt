package io.github.offlineglass.hook.adapters.mi_gallery

import android.app.UiAutomation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.*
import android.view.View
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.hook.BloomTiltTracker
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.glassHostHeightPx
import io.github.offlineglass.hook.symmetricGlassHostWidthPx
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Box
import io.github.offlineglass.rendering.BottomBarIndicatorStyle
import io.github.offlineglass.rendering.LiquidMotion
import io.github.offlineglass.rendering.PostureGlass
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.RandomAccessFile
import java.lang.invoke.VarHandle
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.*
import kotlin.math.roundToInt
import kotlin.system.exitProcess

private const val TARGET = "com.miui.gallery"
private const val ROOT = "/data/local/tmp/liquidtab-gallery"
private const val AUTHORITY = "io.github.offlineglass.settings"
// Independent of the linked home pair. Both can draw during a media change.
private const val VIEWER_PROOF = 0x20000000
// The live photo actions were verified under this same home window.
private const val PHOTO_ACTIONS_SEEN = 0x10000000
private const val CHECK_HOME = 0x08000000
private const val ROTATION_LIMIT_MS = 2400L
private const val RESIZE_ARTWORK = 0x04000000
private const val VIDEO_ACTIONS = 0x02000000
private const val VIDEO_PROBE = 0x01000000
// Word 836 has its own namespace, separate from route/frame tickets.
private const val MENU_PROOF = 0x10000000

/** Runs the shared navigation host and publishes its two panel rectangles
 * to Gallery's live backdrop renderer. No screen capture or page bitmap. */
object GalleryRootHost {
    // Package replacement and the manager's resume can both arrive
    // before app_process has set its name. Own the version marker for
    // this process lifetime, before connecting or touching shared state.
    private var sessionLock: java.nio.channels.FileLock? = null
    private val token = Binder()
    private val attribution by lazy { AttributionSource.Builder(0).setPackageName("android").build() }
    private val manager by lazy { HiddenApiBypass.invoke(Class.forName("android.app.ActivityManager"), null, "getService") }

    private fun providerHolder(authority: String): Any =
        checkNotNull(HiddenApiBypass.invoke(Class.forName("android.app.IActivityManager"), manager,
            "getContentProviderExternal", authority, 0, token, "LiquidTab Gallery material"))

    @JvmStatic fun main(args: Array<String>) {
        check(Process.myUid() == 0)
        val marker=RandomAccessFile("$ROOT/manager-version","rw")
        sessionLock=marker.channel.tryLock()
        if (sessionLock==null) {
            marker.close()
            return
        }
        io.github.offlineglass.hook.glasmio.ExternalGlassScene.external = true
        HiddenApiBypass.addHiddenApiExemptions("")
        HiddenApiBypass.invoke(Typeface::class.java, null, "loadPreinstalledSystemFontMap")
        HiddenApiBypass.invoke(Process::class.java, null, "setArgV0", "liquidtab-gallery-host")
        Looper.prepareMainLooper()
        try {
            // app_process has no bindApplication bootstrap on Android 17.
            val shared = Class.forName("com.android.internal.os.ApplicationSharedMemory")
            if (runCatching { HiddenApiBypass.invoke(shared, null, "getInstance") }.getOrNull() == null)
                HiddenApiBypass.invoke(shared, null, "setInstance", HiddenApiBypass.invoke(shared, null, "create"))
            val cls = Class.forName("android.app.ActivityThread")
            val thread = HiddenApiBypass.invoke(cls, null, "systemMain")
            val system = HiddenApiBypass.invoke(cls, thread, "getSystemContext") as Context
            val platform = providerHolder("settings")
            HiddenApiBypass.invoke(cls, thread, "installProvider", system, platform,
                platform.javaClass.getField("info").get(platform), false, true, true)
            val display = system.getSystemService(DisplayManager::class.java).getDisplay(0)
            val windowContext = system.createPackageContext("io.github.offlineglass",Context.CONTEXT_IGNORE_SECURITY)
                .createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,null)
            // The package loaded by app_process only supplies resources. It has
            // no bound Application. Compose registers component callbacks through
            // the application context, so give it the attached process owner
            // while preserving the module's window, display and resources.
            val callbacks = windowContext.applicationContext ?: checkNotNull(system.applicationContext) {
                "Gallery host has no attached process application"
            }
            val context = object : ContextWrapper(windowContext) {
                override fun getApplicationContext(): Context = callbacks
            }
            // The vendor normally initializes its process-local renderer from
            // bindApplication. app_process skips that callback, so a second
            // hardware-accelerated ViewRoot in night mode can dereference an
            // uninitialized resource context. Only use the framework contract.
            val helper = runCatching { Class.forName("android.view.ForceDarkHelperStub") }.getOrNull()
            if (helper != null) runCatching {
                val instance = checkNotNull(HiddenApiBypass.invoke(helper, null, "getInstance"))
                HiddenApiBypass.invoke(helper, instance, "initialize", context)
            }.onFailure { println("gallery-navigation night mode initialization unavailable $it") }
            val main = Handler(Looper.getMainLooper())
            lateinit var publisher: FooterPublisher
            val preview = GalleryFacePreview(windowContext.applicationInfo.uid, main) { time, face ->
                publisher.preview(time,face)
            }
            val settings = GallerySettingsLink(
                acquire = { providerHolder(AUTHORITY) },
                release = {
                    HiddenApiBypass.invoke(Class.forName("android.app.IActivityManager"), manager,
                        "removeContentProviderExternal", AUTHORITY, token)
                },
                query = { holder, fresh ->
                    val endpoint = checkNotNull(holder.javaClass.getField("provider").get(holder))
                    fun call(method: String, arg: String?, extras: Bundle? = null) = HiddenApiBypass.invoke(
                        Class.forName("android.content.IContentProvider"), endpoint,
                        "call", attribution, AUTHORITY, method, arg, extras) as Bundle
                    val reply = call(ConfigContract.METHOD_GET,TARGET)
                    check(reply.getString(ConfigContract.KEY_PACKAGE)==TARGET && reply.containsKey(ConfigContract.KEY_ENABLED))
                    val config = GlassConfig.fromBundle(reply)
                    if (fresh && config.enabled) {
                        val session = call(GalleryWindowSession.METHOD,null,preview.extras())
                        check(session.getBinder("session")?.isBinderAlive == true)
                        // FIFO on the same looper as all window creation.
                        main.post { GalleryWindowSession.attach(session) }
                    }
                    config
                })
            println("gallery-footer host started pid=${Process.myPid()} apk=${java.io.File(context.applicationInfo.sourceDir).length()}")
            publisher = FooterPublisher(context,settings)
            publisher.start()
            Looper.loop()
        } catch (error: Throwable) { error.printStackTrace(); exitProcess(1) }
    }
}

private object GalleryFramePulse {
    @JvmStatic external fun prepareEngine(path: String): Boolean
    @JvmStatic external fun wake(lease: java.nio.ByteBuffer): Int
    @JvmStatic external fun awaitDraw(lease: java.nio.ByteBuffer, viewer: Boolean): Int
    @JvmStatic external fun awaitSelection(lease: java.nio.ByteBuffer): Int
    @JvmStatic external fun watchSelection(lease: java.nio.ByteBuffer, probe: Int)
    @JvmStatic external fun rearm(lease: java.nio.ByteBuffer, ticket: Int)
}

private class FooterPublisher(private val context: Context, private val settings: GallerySettingsLink<Any,GlassConfig>) {
    private val worker = Handler(HandlerThread("Gallery-footer").apply { start() }.looper)
    private val main = Handler(Looper.getMainLooper())
    private val queries = ThreadPoolExecutor(1,2,10,TimeUnit.SECONDS,SynchronousQueue<Runnable>(),
        ThreadFactory { task -> Thread(task,"Gallery-actions").apply { isDaemon=true } })
    private val automation = HiddenApiBypass.newInstance(UiAutomation::class.java, worker.looper,
        HiddenApiBypass.newInstance(Class.forName("android.app.UiAutomationConnection"))) as UiAutomation
    private val lease = RandomAccessFile("$ROOT/footer-v6.bin", "rw").use {
        it.channel.map(FileChannel.MapMode.READ_WRITE, 0, 864).order(ByteOrder.nativeOrder())
    }
    private var canWake = runCatching { System.load("$ROOT/libliquidtab_gallery.so") }
        .onFailure { println("gallery-frame unavailable $it") }.isSuccess
    private var signalled = false
    private var frameNumber = 0
    private val window = GalleryWindow(context,::tap,::onMotion) {
        worker.post { schedule(0) }
    }
    private var actions = emptyMap<Box,AccessibilityNodeInfo>()
    private var activeWindow = -1
    private var searchDeadline = 0L
    private var searchOrigin: GalleryFooterBinding? = null
    private var searchWindow = -1
    private var searchRotation = -1
    private val tabs = GalleryFooterBinding.Requests()
    private var unsent: GalleryFooterBinding.Unsent? = null
    private var unsentOwner: (() -> Boolean)? = null
    @Volatile private var tapSerial = 0L // newest gesture, including a reversal waiting for a frame
    @Volatile private var selectionWatch = 0
    private var selectionSequence = 0
    private var watchStage = 0
    private var watchRequest = 0L
    private var armedSelection = 0 // main, last committed watch
    private var paintProbe = 0
    private val returnTab = GalleryFooterBinding.ReturnTab() // worker, no node retained
    private var modalVisible = false
    private var lastHome: GalleryFooterBinding? = null
    private var viewerVisible = false
    private var actionRow = emptyList<Box>() // worker
    private var videoRow = false
    private var playerControls = emptyList<GalleryFooterBinding.Node>()
    private var videoFrame: Box? = null // worker, in the same window coordinates as the five keys
    private var headerRow = emptyList<Box>() // worker, same full scan as the tab pair
    private var slidingRow: GalleryFooterBinding? = null // worker, geometry only
    private var headerButtons = emptyList<Box>() // main, paint only
    private data class MenuOwner(val window: Int, val pid: Int, val orientation: Int,
        val token: IBinder, val pair: GalleryFooterBinding, val header: List<Box>,
        val frame: Box, val menu: GalleryMenuSemantics.Menu? = null,
        val rowWait: RowWait? = null, val paintOnly: Boolean = false) {
        fun albumMatch(process: Int, id: Int, rotation: Int, parent: IBinder?,
                       row: GalleryFooterBinding?, viewport: Box?): Boolean =
            token===parent && token.isBinderAlive && pid==process && window==id && orientation==rotation &&
                frame==viewport && header.size==1 && pair.selected()==1 && row?.selected()==1 &&
                row.sameControls(pair) && row.centeredIn(frame.width().roundToInt(),frame.height().roundToInt())
    }
    // Keep geometry only. Never lend the departing child a click target.
    private var albumSource: MenuOwner? = null
    // A drawing receipt can bridge the Flutter semantics blackout. Only
    // the native primary backdrop may acknowledge this particular wait.
    // Repeated blank roots, settings updates and tab draws cannot renew it.
    private class RowWait(val start: Long, val leavingPanel: Boolean = false) {
        @Volatile var drawn = false
        // The album carousel can keep the root empty for a whole tab
        // confirmation interval. Only a verified panel can borrow that
        // budget. An unproved opening still gets just the initial probe.
        fun live(at: Long) = at-start in 0L until
            (if (drawn || leavingPanel) GalleryNavigation.CONFIRM_MS else 240L)
        fun interval(at: Long) = when {
            !drawn && !leavingPanel -> 32L
            at-start < 750L -> 80L
            else -> 160L
        }
    }
    private var menuSequence = 0
    private var submittedMenu = 0
    @Volatile private var menuOwner: MenuOwner? = null // written on main, immutable, no native actions
        set(value) {
            val kind = value?.menu?.kind()
            if (kind != null && field?.menu?.kind() != kind ||
                value?.rowWait!=null && value.rowWait!==field?.rowWait) {
                // Both old and new native readers map probe % 31 to a
                // futex bit. Keep 15..30 for menus, 0..14 for the tabs.
                do {
                    menuSequence = menuSequence % 0x03fffffe + 1
                } while ((MENU_PROOF or (menuSequence shl 2)) % 31 !in 15..27)
                submittedMenu = 0
            }
            field = value
        }
    private var menuRead: MenuOwner? = null // worker
    private var artworkOnly = false
    private var missingRoot = false
    private var incompleteScan = false
    private val viewerAnchor = GalleryFooterBinding.ViewerAnchor() // main
    private var drawingOnly = false
    private var awaitingProof = false
    private var viewerButtons = emptyList<Box>() // main, no AccessibilityNodeInfo
    private var viewerVideo = false
    private val handoff = GalleryFooterBinding.PlaybackHandoff()
    private var probingVideo = false
    private var earlyPlayer = emptyList<Box>() // two measured controls, never a touch target
    private var coveredHomePair: GalleryFooterBinding? = null // worker
    private var backgroundScan = false // worker
    private var behindPopup = false // main
    private var videoViewport: Box? = null
    private var videoRotation = -1
    private var viewerEpoch = 0
    private var clickRoute = 0
    private var clickSlot = -1
    private var clickTime = 0L
    private var viewerPoseX = 0f
    private var viewerPoseY = 0f
    private var viewerMoving = false
    private val pendingTab get() = tabs.pending()
    private var tabDeadline = 0L
    private var nextStructure = 0L
    private var lastScan = 0L
    private val refreshTask = Runnable { refresh() }
    private var scheduled = Long.MAX_VALUE
    private val contours = lease.duplicate().order(ByteOrder.nativeOrder()).apply { position(192) }.asFloatBuffer()
    private var contourWidth = Float.NaN
    private var contourHeight = Float.NaN
    private var contourSmoothing = Float.NaN
    private val optics = GalleryOptics()
    private var shapes: FloatArray? = null
    private var generation = 0
    private val poseOwner by lazy { View(context) } // shared tracker identity only, never attached
    private var dynamics = LiquidMotion.State()
    private var lastRotation = -1
    private var tracking = false
    private var sequence = 0
    private var pid = 0
    private var attemptedPid = 0
    private var boundPid = 0
    private var nextPidCheck = 0L
    private var nextSettings = 0L
    private var nextScan = 0L
    private var binding: GalleryFooterBinding? = null
    private var config = GlassConfig(enabled = false)
    private var published: GalleryFooterBinding? = null
    private var backdrop: GalleryFooterBinding? = null
    private var coveredByViewer = false
    private var checkingHome = false
    private var armedTicket = 0
    private var quickScanUntil = 0L
    private var openingUntil = 0L
    private var openingWindow = -1
    private var startingWindow = -1
    private var openedAt = 0L
    private var aligningWindow = -1
    private var alignUntil = 0L
    // A task can reattach this same Gallery window after an independent
    // player task. Use the original arrival time, never a rolling timeout.
    private var arrivedAt = -1L
    private var arrivalGuardUntil = 0L // main
    private var readFrame: Box? = null
    private val viewport = android.graphics.Point()
    private var viewportRotation = -1
    private var scanRotation = -1
    private var rotationUntil = 0L // worker, limited to a display change
    private var rotationWindow = -1
    private var rotationDrawing = false
    private var displayRotation = context.display.rotation // main
    private var resizingUntil = 0L
    private var inlineResize = false
    private var inlineStartup = false
    private val resizingScreen = android.graphics.Point()
    private var viewportDensity = 0
    private var stableArtwork: GalleryFooterBinding? = null
    private var firstSettings = true
    private var warmSurface: SurfaceControlViewHost? = null

    // A completely unparented surface pays Compose and shader initialization
    // once in the module host. Never publish its surface package, subscribe
    // to geometry, or give it access to a real route or action.
    @Suppress("DEPRECATION")
    private fun warmLayout(cfg: GlassConfig) {
        if (published != null || backdrop != null || warmSurface != null) return
        runCatching {
            val preview = GalleryNavigation {}.also { it.dark = cfg.systemDark }
            val view = GlassHostLayout(context,cfg,2,adapterOverride=preview,primaryNavigationHost=true,
                managesWindowNavigationInsets=false,externalNavigationConfig=true)
            val d = context.resources.displayMetrics.density
            val height = glassHostHeightPx(d,cfg,slots=2)
            val width = symmetricGlassHostWidthPx(view,d,cfg,2)+height+Math.round(12*d)
            val surface = SurfaceControlViewHost(context,context.display,null as IBinder?)
            warmSurface = surface
            surface.setView(view,width,height)
            view.postOnAnimation { view.postOnAnimation { finishWarmup() } }
            main.postDelayed(::finishWarmup,500L)
        }.onFailure {
            finishWarmup()
            println("gallery-footer layout preparation unavailable $it")
        }
    }

    private fun finishWarmup() {
        val surface = warmSurface ?: return
        warmSurface = null
        runCatching { surface.release() }
    }

    // A window-state event can precede Flutter's first semantic tree.
    // Never turn continuous content changes into a continuous fast scan.
    private fun opening(id: Int, now: Long) {
        if (id < 0 || id == openingWindow || searchOrigin != null || binding != null) return
        openingWindow = id
        openedAt = now
        openingUntil = now + 650
    }
    private var homeToken: IBinder? = null
    private val photoReturn = GalleryFooterBinding.PhotoReturn() // main, no input
    @Volatile private var routeRevision = 0
    private var waitForViewerUntil = 0L
    private var enteringWindow = -1
    private var enteringUntil = 0L
    private var current = GlassConfig(enabled = false)
    private var owner = 0
    @Volatile private var renderedWindow = -1
    private var parked = false
    private var returningAt = 0L
    private var verifiedAt = 0L

    private val rotations = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            val display = context.display
            if (id != display.displayId || displayRotation == display.rotation) return
            displayRotation = display.rotation
            val now = SystemClock.elapsedRealtime()
            val expected = if (!coveredByViewer && !parked &&
                (published != null || now < resizingUntil)) renderedWindow else -1
            worker.postAtFrontOfQueue {
                if (expected >= 0 || activeWindow >= 0 || binding != null) {
                    rotationWindow = expected
                    rotationUntil = now + ROTATION_LIMIT_MS
                    nextScan = 0L
                    nextStructure = 0L
                    returnTab.clear()
                    tabs.clear()
                    schedule(0)
                }
            }
            val token = homeToken ?: return
            val pair = published ?: backdrop?.takeIf { now < resizingUntil } ?: return
            if (parked || coveredByViewer || now - verifiedAt >= 1500L ||
                window.ownerToken(renderedWindow) !== token) return
            main.removeCallbacks(motion)
            published = null
            resizingUntil = now + ROTATION_LIMIT_MS
            val staged = window.stageRotation(renderedWindow,token,pair.selected())
            println("gallery-footer t=$now rotation=$displayRotation staged=${staged!=null}")
            // The old surface still draws while the system rotates it. On
            // first rotation keep its matched pair intact until Flutter
            // publishes the new pair. Do not guess the other orientation.
            if (window.resizing(renderedWindow)) {
                if (staged != null) backdrop = staged
                if (window.stillOwnedBy(renderedWindow,token)) verifiedAt = now
                inlineResize = true
                ++generation
                publish()
                wakeRenderer()
            }
        }
    }

    fun start() {
        HiddenApiBypass.invoke(UiAutomation::class.java, automation, "connect", 1)
        lease.putInt(0, 0)
        Runtime.getRuntime().addShutdownHook(Thread { lease.putInt(0, 0) })
        window.connect(automation)
        context.getSystemService(DisplayManager::class.java).registerDisplayListener(rotations,main)
        if (canWake) Thread({
            runCatching {
                val app = context.packageManager.getApplicationInfo(TARGET,0)
                val engine = java.io.File(app.nativeLibraryDir,"libhyper_os_flutter.so")
                // HyperOS may supply the engine from the system extension
                // partition. This path is a preload hint only. The consumer
                // compares the actual loaded image's entire debug section.
                val platform = java.io.File(System.getenv("SYSTEMEXT_ROOT") ?: "/system_ext",
                    "lib64/libhyper_os_flutter.so")
                val path = when {
                    engine.isFile -> engine.absolutePath
                    platform.isFile -> platform.absolutePath
                    else -> app.sourceDir + "!/lib/arm64-v8a/libhyper_os_flutter.so"
                }
                println("gallery-footer engine metadata prepared=${GalleryFramePulse.prepareEngine(path)}")
            }.onFailure { println("gallery-footer metadata unavailable ${it.javaClass.simpleName}") }
        }, "Gallery-metadata").apply { isDaemon=true; start() }
        if (canWake) {
            observeDraws(viewer = false)
            observeSelection()
        }
        listenForActions()
        worker.post { schedule(0) }
    }

    private fun menuSubmitted(proof: Int) {
        val kind = proof and 3
        val owner=menuOwner ?: return
        if (proof != armedSelection || submittedMenu == proof ||
            lease.getInt(0) == 0 || lease.getInt(832) != kind || lease.getInt(836) != proof) return
        if (kind==0) {
            val wait=owner.rowWait ?: return
            wait.drawn=true
        } else if (owner.menu?.kind()!=kind) return
        submittedMenu = proof
        println("gallery-header material submitted kind=$kind")
    }

    // The native highlight is drawn before its accessibility node changes.
    // A signal can only settle one verified endpoint, never dispatch input.
    private fun observeSelection() {
        Thread({
            runCatching {
                while (true) {
                    val proof = GalleryFramePulse.awaitSelection(lease)
                    if (proof < 0) break
                    if (proof == 0) continue
                    if ((proof and MENU_PROOF) != 0) {
                        main.post { menuSubmitted(proof) }
                        continue
                    }
                    val revision = routeRevision
                    worker.post {
                        val row = binding ?: return@post
                        if (selectionWatch != proof || revision != routeRevision ||
                            activeWindow != renderedWindow || pid != boundPid || pid <= 0 ||
                            modalVisible || searchOrigin != null || viewerVisible || backgroundScan ||
                            lease.getInt(0)==0 || lease.getInt(836)!=proof) return@post
                        selectionWatch = 0
                        val actual = proof and 1
                        tabs.drawn(actual)
                        if (row.selected()!=actual) alignUntil=SystemClock.elapsedRealtime()+360L
                        tabDeadline = SystemClock.elapsedRealtime()+GalleryNavigation.CONFIRM_MS
                        val token=window.viewerToken(activeWindow)
                        returnTab.sent(row.withSelection(actual),pid,activeWindow,scanRotation,token,tabDeadline)
                        showSelection(row,actual,watchRequest,revision,token)
                        releaseWaitingTap()
                        println("gallery-navigation t=${SystemClock.elapsedRealtime()} painted=$actual")
                        nextStructure=0L
                        nextScan=0L
                        schedule(0)
                    }
                }
            }.onFailure { println("gallery-navigation draw signal unavailable ${it.javaClass.simpleName}") }
        }, "Gallery-selection").apply { isDaemon=true; start() }
    }

    private fun watchFor(row: GalleryFooterBinding?, now: Long, request: Long): Int {
        if (row == null || !canWake) { selectionWatch=0; return 0 }
        val age=now-(tabDeadline-GalleryNavigation.CONFIRM_MS)
        // A successful ACTION_CLICK is not a page change. If the first
        // endpoint was missed, rearm once, then verify the opposite slot
        // with one redraw after settling. Never replay a click on a timer.
        val stage=if (pendingTab<0) 0 else when {
            age < 100L -> 0
            age < 440L -> 1
            age < 700L -> 2
            else -> 3
        }
        val target=if (stage==2) 1-pendingTab else tabs.watch(row.selected())
        if (selectionWatch==0 || (selectionWatch and 1)!=target || stage!=watchStage) {
            watchStage=stage
            watchRequest=request
            do {
                selectionSequence=selectionSequence%0x07fffffe+1
            } while ((selectionSequence shl 1)%31 > 13)
            selectionWatch=(selectionSequence shl 1) or target
        }
        return selectionWatch
    }

    // Two independent, blocking signals. A real toolbar draw can renew its
    // geometry but must never confirm a return to the grid (or vice versa).
    private var observingViewer = false
    private fun observeDraws(viewer: Boolean) {
        Thread({
            runCatching {
                while (true) {
                    val ticket = GalleryFramePulse.awaitDraw(lease,viewer)
                    if (ticket == -1) break
                    if (ticket != 0) main.postAtFrontOfQueue {
                        if (parked || inlineStartup || inlineResize || resizingUntil != 0L || ticket != armedTicket || lease.getInt(0) == 0 ||
                            SystemClock.elapsedRealtime() - verifiedAt >= 1500L) return@postAtFrontOfQueue
                        if (viewer) {
                            if (ticket and VIEWER_PROOF != 0 && awaitingProof && coveredByViewer && drawingOnly)
                                viewerAnchor.drawn(SystemClock.elapsedRealtime())
                            return@postAtFrontOfQueue
                        }
                        if (backdrop == null) return@postAtFrontOfQueue
                        if (coveredByViewer) {
                            checkPhotoReturn()
                        } else if (published != null || parked || window.preparing(renderedWindow)) {
                            println("gallery-footer t=${SystemClock.elapsedRealtime()} viewer or album transition")
                            coverViewer(rendered=true)
                        }
                    }
                }
            }.onFailure { println("gallery-footer viewer signal unavailable $it") }
        }, if (viewer) "Gallery-toolbar" else "Gallery-route").apply { isDaemon = true; start() }
    }

    private fun listenForActions() {
        automation.setOnAccessibilityEventListener { event ->
            val type = event.eventType
            val gallery = event.packageName?.toString() == TARGET
            val structural = type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            val clicked = gallery && type == AccessibilityEvent.TYPE_VIEW_CLICKED
            val id = event.windowId
            // Do not make a synchronous call into a possibly dying window
            // from the event queue. The compositor independently detects entry.
            val media = clicked && GalleryFooterBinding.isMediaItem(
                (event.contentDescription ?: event.text.singleOrNull())?.toString().orEmpty())
            if (clicked && !media) {
                val action = GalleryFooterBinding.viewerActionIndex(
                    (event.contentDescription ?: event.text.singleOrNull())?.toString().orEmpty())
                val time = event.eventTime
                if (action >= 0) main.post {
                    if (!parked && !behindPopup && coveredByViewer && !drawingOnly && renderedWindow == id && viewerButtons.size == 5 &&
                        SystemClock.uptimeMillis() - time in 0L..160L) {
                        clickSlot = action
                        clickRoute = generation
                        clickTime = time
                        main.removeCallbacks(motion)
                        publish()
                        wakeRenderer()
                    }
                }
            }
            if (structural || clicked || gallery && (type == AccessibilityEvent.TYPE_VIEW_SELECTED ||
                    type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) {
                worker.post {
                    val now = SystemClock.elapsedRealtime()
                    if (gallery && structural) opening(id,now)
                    // Photo viewer, grid and search share one Flutter window.
                    // On content changes revalidate the three live actions;
                    // full walks are reserved for clicks, invalid slots and
                    // the bounded structural check, not every scroll frame.
                    if (media && activeWindow == id && searchOrigin == null && !modalVisible && !backgroundScan) {
                        // An album already covers the grid. There is no
                        // published child left to call coverViewer() on.
                        // Do not leave this click on the 650 ms idle scan.
                        enteringWindow = id
                        enteringUntil = now + 480L
                        if (binding != null) main.post {
                            if (renderedWindow == id && published != null) coverViewer(rendered=false)
                        }
                    }
                    if (structural || clicked) nextStructure = 0
                    val interval = when {
                        clicked || structural -> 0L
                        now < openingUntil || now < enteringUntil -> 16L
                        binding == null -> 64L
                        else -> 40L
                    }
                    nextScan = minOf(nextScan, maxOf(now, lastScan + interval))
                    schedule((nextScan - now).coerceAtLeast(0L))
                }
            }
        }
    }

    // A full grid can be painted behind a still-open photo. Never expose
    // its child, change the five actions or enable touch from a draw alone.
    private fun checkPhotoReturn() {
        val token = homeToken ?: return
        if (context.display.rotation != lastRotation || window.ownerToken(renderedWindow) !== token ||
            !window.stillOwnedBy(renderedWindow,token)) return
        val now = SystemClock.elapsedRealtime()
        val reference = photoReturn.reference()
        val process = owner
        val id = renderedWindow
        val rotation = displayRotation
        println("gallery-footer t=$now home pair, checking actions")
        photoReturn.pairDrawn(now)
        // The native panel/search pair has reached rest. Flutter can expose
        // the More popup *before* publishing a single home action. Keep the
        // return inside those filters until the actions independently bind.
        val source = albumSource
        if (source != null && photoReturn.albumPaint(now,GalleryNavigation.CONFIRM_MS) &&
            !behindPopup && viewerButtons.isEmpty() && earlyPlayer.isEmpty() &&
            source.albumMatch(process,id,rotation,token,reference,videoViewport) &&
            window.holdMenu(coveredAlbum=true)) {
            if (menuOwner?.paintOnly!=true) {
                menuOwner=source
                headerButtons=source.header
                publish()
                if (lease.getInt(0)!=0) wakeRenderer()
            }
        }
        val revision = ++routeRevision
        worker.postAtFrontOfQueue {
            if (revision != routeRevision) return@postAtFrontOfQueue
            if (process == boundPid && activeWindow == id && rotation == context.display.rotation)
                returnTab.arm(reference, process, id, rotation, token, now)
            if (reference?.selected()==1 && activeWindow==id) {
                aligningWindow=id
                alignUntil=now+650L
            }
            waitForViewerUntil = 0
            quickScanUntil = now + 650
            nextScan = 0
            nextStructure = 0
            schedule(0)
        }
    }

    // Either a real thumbnail click or the first viewer backdrop can beat
    // the accessibility update. Invalidate already queued home publications.
    private fun coverViewer(rendered: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val id = renderedWindow
        val revision = ++routeRevision
        menuOwner=null
        paintProbe=0
        published = null
        parked = false
        main.removeCallbacks(motion)
        if (!window.coverPhoto()) window.hide()
        checkingHome = false
        coveredByViewer = true
        photoReturn.viewer(now,rendered)
        generation++
        publish()
        worker.postAtFrontOfQueue {
            if (revision != routeRevision || activeWindow != id) return@postAtFrontOfQueue
            tabs.clear()
            actions = emptyMap()
            binding = null
            enteringWindow = id
            enteringUntil = now + 480L
            // Only an unconfirmed click has a deadline. A paired draw
            // cannot expire into the stale home nodes behind the photo.
            waitForViewerUntil = if (rendered) 0L else now + 1000L
            nextScan = 0L
            nextStructure = 0L
            schedule(0)
        }
    }

    private fun schedule(delay: Long) {
        val whenDue = SystemClock.uptimeMillis() + delay
        if (whenDue >= scheduled) return
        scheduled = whenDue
        worker.removeCallbacks(refreshTask)
        worker.postAtTime(refreshTask, whenDue)
    }

    // System transitions transform screen coordinates. Both the app's
    // drawing canvas and its child panel use the pre-transform window.
    // Flutter virtual nodes sometimes only provide screen bounds. In that
    // case invert the root's own screen-to-window mapping for this scan.
    private class LocalBounds(root: AccessibilityNodeInfo) {
        private val screen = Rect().also(root::getBoundsInScreen)
        private val local = Rect().also(root::getBoundsInWindow)
        private val screenFrame = screen.takeUnless { it.isEmpty }?.let {
            Box(it.left.toFloat(),it.top.toFloat(),it.right.toFloat(),it.bottom.toFloat())
        }
        private val localFrame = local.takeUnless { it.isEmpty }?.let {
            Box(it.left.toFloat(),it.top.toFloat(),it.right.toFloat(),it.bottom.toFloat())
        } ?: screenFrame
        fun frame() = screenFrame
        fun windowFrame() = localFrame
        // One traversal owns this scratch. Callers convert it to value
        // coordinates before reading another node or descending into children.
        private val scratch = Rect()
        fun read(node: AccessibilityNodeInfo): Rect {
            val r = scratch
            r.setEmpty()
            node.getBoundsInWindow(r)
            if (!r.isEmpty) return r
            node.getBoundsInScreen(r)
            if (r.isEmpty || screen.isEmpty || local.isEmpty || local == screen) return r
            fun x(v: Int) = local.left + Math.round((v-screen.left) * (local.width().toFloat()/screen.width()))
            fun y(v: Int) = local.top + Math.round((v-screen.top) * (local.height().toFloat()/screen.height()))
            r.set(x(r.left),y(r.top),x(r.right),y(r.bottom))
            return r
        }
    }

    // Worker only. Keep one settled drawing reference. Revalidate both
    // live slots and the independent search action before using it.
    @Suppress("DEPRECATION")
    private fun artworkFor(live: GalleryFooterBinding, at: Long): GalleryFooterBinding {
        val rotation = context.display.rotation
        val metrics = context.resources.displayMetrics
        val w = viewport.x
        val h = viewport.y
        context.display.getRealSize(viewport)
        if (live.transposedDisplay(viewport.x,viewport.y,readFrame)) viewport.set(viewport.y,viewport.x)
        if (rotation != viewportRotation || viewportDensity != metrics.densityDpi ||
            w != viewport.x || h != viewport.y) {
            stableArtwork = null
            viewportRotation = rotation
            viewportDensity = metrics.densityDpi
        }
        val resolved = if (at < alignUntil && aligningWindow == activeWindow)
            live.openingArtwork(viewport.x,viewport.y,readFrame,stableArtwork) else live
        if (resolved.centeredIn(viewport.x,viewport.y)) stableArtwork = resolved
        return resolved
    }

    // A disconnected window can take five seconds to answer an Android
    // accessibility query. Give only a complete, current result ownership.
    // At most one replacement reader can run beside a stale request.
    private fun readHome(previous: GalleryFooterBinding?,
                         rotatingParent: Int = -1, actionOnly: Boolean = false): GalleryFooterBinding? {
        slidingRow = null
        val read = HomeRead(lastHome,actions,activeWindow,rotatingParent,backgroundScan || missingRoot,
            if (searchOrigin == null && rotatingParent < 0 && pid > 0 && pid == boundPid)
                renderedWindow else -1)
        rotationDrawing = false
        backgroundScan = false
        coveredHomePair = null
        val result = try {
            val job = queries.submit<GalleryFooterBinding?> {
                val cached = previous?.let(read::refreshSlots)
                // Slot coordinates are identical across both tabs. The
                // actual header changes from two actions to one and must
                // come from the very same traversal as a changed selection.
                if (cached!=null && (actionOnly || cached.selected()==previous.selected())) cached else read.resolve()
            }
            try { job.get(170L,TimeUnit.MILLISECONDS) }
            catch (timeout: TimeoutException) {
                job.cancel(true)
                println("gallery-footer discarded late window=$activeWindow")
                throw timeout
            }
        } catch (failure: Exception) {
            if (failure !is TimeoutException && failure !is RejectedExecutionException)
                println("gallery-footer query failed ${failure.cause?.javaClass?.simpleName}")
            actions = emptyMap()
            readFrame = null
            headerRow = emptyList()
            menuRead = null
            activeWindow = -1
            viewerVisible = false
            actionRow = emptyList()
            videoRow = false
            playerControls = emptyList()
            videoFrame = null
            missingRoot = true
            incompleteScan = false
            artworkOnly = false
            modalVisible = false
            nextStructure = 0
            quickScanUntil = SystemClock.elapsedRealtime()+450L
            return null
        }
        readFrame = read.frame
        slidingRow = read.sliding
        rotationDrawing = read.drawingOnly
        backgroundScan = read.behind
        coveredHomePair = read.homeBehind
        missingRoot = read.missingRoot
        incompleteScan = read.incompleteScan
        if (previous == null || read.scanned) {
            nextStructure = SystemClock.elapsedRealtime()+1200L
            modalVisible = read.modalVisible
            viewerVisible = read.viewerVisible
            actionRow = read.row
            videoRow = read.video
            playerControls = read.player
            videoFrame = read.videoFrame
            headerRow = read.header
            menuRead = read.popover
            artworkOnly = read.artworkOnly
            actions = read.actions
            activeWindow = read.activeWindow
        }
        return result
    }

    private inner class HomeRead(val lastHome: GalleryFooterBinding?,
        var actions: Map<Box,AccessibilityNodeInfo>, var activeWindow: Int, val rotatingParent: Int,
        val preferOriginal: Boolean, val original: Int) {
        var behind = false
        var homeBehind: GalleryFooterBinding? = null
        var drawingOnly = false
        var scanned=false
        var frame: Box? = null
        var modalVisible=false
        var viewerVisible=false
        var row=emptyList<Box>()
        var video=false
        var player=emptyList<GalleryFooterBinding.Node>()
        var videoFrame: Box? = null
        var header=emptyList<Box>()
        private val requestedHeader=lastHome?.let { tabs.display(it.selected()) }
        var sliding: GalleryFooterBinding?=null
        var popover: MenuOwner?=null
        var artworkOnly=false
        var missingRoot=false
        var incompleteScan=false

        // Keep both slots, including the currently selected, non-clickable one.
        // Refresh the live nodes, never infer a page change from a successful tap.
        fun refreshSlots(previous: GalleryFooterBinding): GalleryFooterBinding? {
            val root = automation.rootInActiveWindow ?: return null
            if (root.windowId != activeWindow || root.packageName?.toString() != TARGET) return null
            val bounds = LocalBounds(root)
            frame = bounds.frame()
            val nodes = ArrayList<GalleryFooterBinding.Node>(3)
            for ((box,node) in actions) {
                if (!node.refresh() || node.windowId != activeWindow || !node.isVisibleToUser ||
                    node.packageName?.toString() != TARGET) return null
                val r = bounds.read(node)
                if (r.isEmpty) return null
                if (box.left() != r.left.toFloat() || box.top() != r.top.toFloat() ||
                    box.right() != r.right.toFloat() || box.bottom() != r.bottom.toFloat()) return null
                val label = node.contentDescription?.toString()?.trim() ?: return null
                if (label.length !in 1..32) return null
                nodes.add(GalleryFooterBinding.Node(label,box,node.isSelected,node.isClickable))
            }
            return GalleryFooterBinding.resolve(nodes)?.takeIf {
                it.leftSlot() == previous.leftSlot() && it.rightSlot() == previous.rightSlot() &&
                    it.search() == previous.search()
            }
        }

        // Only the previously rendered application, still exposed beneath
        // a floating task or a small system banner. A banner above some
        // other foreground app must not make a hidden Gallery visible.
        private fun exposedRoot(focusedId: Int?): AccessibilityNodeInfo? {
            if (original < 0 || focusedId == original) return null
            val windows = automation.windows
            val own = windows.singleOrNull { it.id == original &&
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
            val front = windows.singleOrNull { (if (focusedId != null) it.id == focusedId else it.isFocused) &&
                it.displayId == own.displayId &&
                (it.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    it.type == AccessibilityWindowInfo.TYPE_SYSTEM) && it.layer > own.layer } ?: return null
            if (own.displayId != context.display.displayId) return null
            if (front.type == AccessibilityWindowInfo.TYPE_SYSTEM && windows.any {
                    it.displayId == own.displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        it.layer > own.layer }) return null
            val top = android.graphics.Region().also(front::getRegionInScreen).bounds
            if (top.isEmpty) return null
            val cover = Box(top.left.toFloat(),top.top.toFloat(),top.right.toFloat(),top.bottom.toFloat())
            val candidate = own.root?.takeIf { it.windowId == original && it.packageName?.toString() == TARGET &&
                it.isVisibleToUser } ?: return null
            val bounds = LocalBounds(candidate)
            if (bounds.frame() != bounds.windowFrame() ||
                !GalleryFooterBinding.partiallyCovered(bounds.frame(),cover)) return null
            return candidate.also { behind = true }
        }

        fun resolve(): GalleryFooterBinding? {
            if (Thread.currentThread().isInterrupted) return null
            scanned = true
            actions = emptyMap()
            activeWindow = -1
            modalVisible = false
            viewerVisible = false
            automation.clearCache()
            // During a freeform drag its task can take longer to answer
            // than our whole scan budget. Window metadata is enough to
            // establish visibility without querying the floating process.
            val exposed = if (preferOriginal) exposedRoot(null) else null
            val focused = exposed ?: automation.rootInActiveWindow
            // System rotation overlays can take focus while the original
            // Gallery window is still rendering. Only inspect that exact
            // application's window. It can supply geometry, never clicks.
            val root = if (rotatingParent >= 0 && focused?.packageName?.toString() != TARGET) {
                drawingOnly = true
                automation.windows.singleOrNull { it.id == rotatingParent }?.root
                    ?.takeIf { it.windowId == rotatingParent }
            } else if (!preferOriginal && focused?.packageName?.toString() != TARGET)
                exposedRoot(focused?.windowId) ?: focused
            else focused
            if (root == null) { missingRoot=true; return null }
            if (root.packageName?.toString() != TARGET) return null
            activeWindow = root.windowId
            val bounds = LocalBounds(root)
            frame = bounds.frame()
            val viewerFrame = bounds.windowFrame()
            val candidates = ArrayList<GalleryFooterBinding.Node>()
            val routes = HashMap<Box,AccessibilityNodeInfo>()
            val anchor = menuOwner?.takeIf { !drawingOnly && it.window==activeWindow &&
                it.pid==boundPid && it.orientation==context.display.rotation && it.frame==viewerFrame }
            var hasMenuLabel = false
            var remaining = 192
            fun visit(node: AccessibilityNodeInfo, depth: Int) {
                if (Thread.currentThread().isInterrupted) { remaining = -1; return }
                if (--remaining < 0 || depth > 20) { remaining = -1; return }
                val label = (node.contentDescription?.takeUnless { it.isBlank() } ?: node.text)
                    ?.toString()?.trim().orEmpty()
                val container = if (GalleryFooterBinding.isMediaItem(label)) {
                    // Only a full-screen media parent can own playback controls.
                    if (node.childCount == 0 || viewerFrame == null) return
                    bounds.read(node).also {
                        if (it.width() < .75f*viewerFrame.width() || it.height() < .5f*viewerFrame.height()) return
                    }
                } else null
                if (node.isVisibleToUser && label.length in 1..(if (anchor != null) 80 else 32) && (node.isClickable || node.isSelected ||
                        GalleryFooterBinding.viewerActionIndex(label)>=0 || GalleryFooterBinding.playbackControl(label))) {
                    val r = container ?: bounds.read(node)
                    if (!hasMenuLabel && node.isClickable && GalleryMenuSemantics.label(label)!=null) hasMenuLabel=true
                    if (!r.isEmpty) {
                        val box = Box(r.left.toFloat(),r.top.toFloat(),r.right.toFloat(),r.bottom.toFloat())
                        candidates.add(GalleryFooterBinding.Node(label,box,node.isSelected,node.isClickable))
                        if (GalleryFooterBinding.isFooterLabel(label)) routes[box]=node
                    }
                }
                if (node.childCount > remaining) { remaining = -1; return }
                for (i in 0 until node.childCount) {
                    if (remaining < 0) return
                    node.getChild(i)?.let { visit(it, depth + 1) }
                }
            }
            visit(root, 0)
            if (remaining >= 0 && anchor!=null && (hasMenuLabel || anchor.menu!=null)) {
                val menu=GalleryMenuSemantics.resolve(candidates,anchor.header,viewerFrame,anchor.menu?.kind() ?: 0)
                if ((menu!=null || hasMenuLabel && GalleryMenuSemantics.revealing(candidates,anchor.header,viewerFrame)) &&
                    window.viewerToken(activeWindow)===anchor.token) {
                    popover=anchor.copy(menu=menu,rowWait=null)
                    modalVisible=true
                    return null
                }
            }
            // Flutter can withdraw the tabs one traversal before publishing
            // the modal semantics. Do not turn that empty traversal into a
            // photo and lose the only pair that can verify the incoming rows.
            // Keep only this parent's suspended child, without claiming a
            // menu type or extending the deadline on successive empty reads.
            if (anchor!=null && !behind && remaining>=0 && rotatingParent<0 &&
                (!anchor.paintOnly || candidates.isNotEmpty() || anchor.menu!=null || anchor.rowWait!=null) &&
                searchOrigin==null && waitForViewerUntil==0L && enteringUntil==0L &&
                GalleryMenuSemantics.awaitingRows(candidates,anchor.header,viewerFrame)) {
                val at=SystemClock.elapsedRealtime()
                // On dismissal the last verified rows leave first. A
                // contracting filter is not proof of another opening.
                val wait=anchor.rowWait ?: RowWait(at,anchor.menu!=null)
                if (wait.live(at) && window.viewerToken(activeWindow)===anchor.token) {
                    popover=anchor.copy(menu=null,rowWait=wait)
                    modalVisible=true
                    return null
                }
                if (!wait.live(at)) println("gallery-header row wait expired window=$activeWindow candidates=${candidates.size} drawn=${wait.drawn}")
            }
            // A complete native row wins over a coincidental menu label. The
            // candidate list is fixed for the rest of this traversal.
            val checkMenu = hasMenuLabel || (anchor?.rowWait!=null && candidates.size in 1..8)
            val homeRow = if (checkMenu) GalleryFooterBinding.resolve(candidates) else null
            if (anchor!=null && candidates.size in 1..8 && checkMenu && homeRow==null) {
                // Only closed-vocabulary roles and layout, never user text.
                println("gallery-header unmatched window=$activeWindow rows="+candidates.joinToString(";") {
                    val role=GalleryMenuSemantics.label(it.label()) ?: "?"
                    "$role/${it.selected()}/${it.clickable()}/${it.bounds()}"
                })
            }
            // A page can itself offer Settings or Recently Deleted. Do not
            // let one such label evict a complete, unique home row.
            val modal = hasMenuLabel && homeRow==null
            incompleteScan = !modal && remaining < 0 && !GalleryFooterBinding.competingRows(candidates,viewerFrame)
            modalVisible = modal || remaining < 0
            if (modalVisible) return null
            row = GalleryFooterBinding.viewerActions(candidates,viewerFrame)
            if (row.isEmpty()) {
                row = GalleryFooterBinding.viewerArtwork(candidates,viewerFrame)
                artworkOnly = row.isNotEmpty()
                if (row.isEmpty() && GalleryFooterBinding.competingRows(candidates,viewerFrame)) {
                    modalVisible = true
                    return null
                }
            }
            video = GalleryFooterBinding.videoViewer(candidates,row)
            // The player subtree may be published before the editor. Only
            // carry its semantics for this scan, never a node or a command.
            if (row.isEmpty()) player=candidates.filter { GalleryFooterBinding.playbackControl(it.label()) }
            // A player backdrop can arrive before Play/Mute or the editor.
            // Preserve only the verified coordinate system, never a media node.
            if (!drawingOnly && frame == viewerFrame) videoFrame = viewerFrame
            viewerVisible = row.isNotEmpty() || lastHome?.let { GalleryFooterBinding.viewerCovers(candidates,it.tabs()) } == true
            if (viewerVisible) return null
            val match=(if (checkMenu) homeRow else GalleryFooterBinding.resolve(candidates)) ?: return null
            // A translated, otherwise complete Flutter row is still inside
            // the page transition. Keep the centred drawing reference, and
            // don't expose its old or moving slots to the input window.
            if (!drawingOnly && original==activeWindow && match.albumSlideFrom(lastHome,viewerFrame)) {
                sliding=match
                return null
            }
            if (!drawingOnly) {
                header=match.headerActions(candidates,viewerFrame)
                // Flutter can replace the toolbar one frame before the tab
                // semantics. Accept only a complete, unique incoming pair.
                if (header.isEmpty() && match.selected()==1 && requestedHeader==0)
                    header=match.withSelection(0).headerActions(candidates,viewerFrame)
            }
            if (behind) { homeBehind=match; return null }
            if (!drawingOnly)
                actions=routes.filterKeys { it==match.leftSlot() || it==match.rightSlot() || it==match.search() }
            return match
        }
    }

    // Worker only. Flutter can accept ACTION_CLICK before replacing the two
    // slots. Let the last *undispatched* reversal follow the first paint,
    // without putting clicks in a FIFO or replaying a delivered action.
    private var waitingTap: Runnable? = null
    private var deferScanUntil = 0L
    private fun releaseWaitingTap() {
        val latest = waitingTap ?: return
        worker.removeCallbacks(latest)
        waitingTap = null
        worker.postAtFrontOfQueue(latest)
    }
    private fun queueTap(request: Long, index: Int, attempt: Runnable) {
        worker.postAtFrontOfQueue {
            if (request != tapSerial) return@postAtFrontOfQueue
            waitingTap?.let { worker.removeCallbacks(it) }
            val age = SystemClock.elapsedRealtime() - (tabDeadline - GalleryNavigation.CONFIRM_MS)
            val delay = tabs.reversalDelay(index, age)
            if (delay == 0L) {
                waitingTap = null
                deferScanUntil = 0L
                attempt.run()
            } else {
                val turn = Runnable {
                    if (request == tapSerial) {
                        waitingTap = null
                        deferScanUntil = 0L
                        attempt.run()
                    }
                }
                waitingTap = turn
                deferScanUntil = SystemClock.uptimeMillis() + delay
                worker.postAtTime(turn, deferScanUntil)
            }
        }
    }

    private fun tap(index: Int) {
        val request=++tapSerial
        val expected=published
        val orientation = displayRotation
        val process=owner
        val windowId=renderedWindow
        val revision=routeRevision
        val token=homeToken
        if (expected == null || token == null || parked || coveredByViewer || behindPopup || menuOwner?.menu!=null) {
            if (index in 0..1) window.cancelRequest(index)
            return
        }
        queueTap(request,index) post@{
            fun reject() {
                if (index in 0..1) main.post {
                    if (request==tapSerial && renderedWindow==windowId && homeToken===token &&
                        revision==routeRevision) window.cancelRequest(index)
                }
                nextStructure=0L
                nextScan=0L
                schedule(0)
            }
            if (orientation != context.display.rotation || process != boundPid || revision!=routeRevision ||
                searchOrigin != null || activeWindow != windowId || modalVisible || viewerVisible || backgroundScan ||
                !token.isBinderAlive) {
                reject()
                return@post
            }
            val live = readHome(expected,actionOnly=index in 0..1)
            if (request!=tapSerial || live==null || backgroundScan || activeWindow != windowId || revision!=routeRevision ||
                orientation!=context.display.rotation || window.viewerToken(windowId)!==token ||
                !live.sameControls(expected)) {
                reject()
                return@post
            }
            if (index in 0..1) {
                val dispatch = tabs.request(index, live.selected())
                if (dispatch >= 0) clickTab(live,dispatch,request,token)
                else {
                    showSelection(live,index,request,revision,token)
                    nextStructure=0L
                    nextScan=0L
                    schedule(0)
                }
                return@post
            }
            if (index != 2) return@post
            val node=actions[live.search() ?: return@post] ?: return@post
            if (node.windowId!=activeWindow || node.packageName?.toString()!=TARGET) return@post
            val ok=node.isVisibleToUser && node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            println("gallery-navigation t=${SystemClock.elapsedRealtime()} action=$index accepted=$ok")
            if (ok) {
                // A completed reversal can precede the first tab's delayed
                // semantics acknowledgement. Resume the user's last choice.
                searchOrigin = live.withSelection(tabs.display(live.selected()))
                tabs.clear()
                returnTab.clear()
                searchWindow = activeWindow
                searchRotation = context.display.rotation
                searchDeadline=SystemClock.elapsedRealtime()+4500
                main.post { published=null; window.hide(); main.removeCallbacks(motion) }
            }
            nextScan=0
            schedule(24)
        }
    }

    private fun showSelection(row: GalleryFooterBinding, index: Int, request: Long, revision: Int,
                              token: IBinder?, proof: Int = 0) {
        val id=activeWindow
        val process=boundPid
        main.post {
            if (token==null || homeToken!==token || request!=tapSerial || revision!=routeRevision ||
                renderedWindow!=id || owner!=process || parked || coveredByViewer || behindPopup ||
                menuOwner?.menu!=null || published?.sameControls(row)!=true) return@post
            window.acceptRequest(index)
            if (proof!=0 && proof==selectionWatch && proof!=armedSelection) {
                paintProbe=proof
                ++frameNumber
                publish()
                if (lease.getInt(0)!=0) wakeRenderer()
            }
        }
    }

    private fun dispatched(live: GalleryFooterBinding, index: Int, token: IBinder, request: Long) {
        selectionWatch=0
        tabs.sent(index,live.selected())
        val now=SystemClock.elapsedRealtime()
        tabDeadline=now+GalleryNavigation.CONFIRM_MS
        returnTab.sent(live.withSelection(index),boundPid,activeWindow,context.display.rotation,token,tabDeadline)
        showSelection(live,index,request,routeRevision,token,watchFor(live,now,request))
        nextStructure=0L
        nextScan=0L
        schedule(0)
    }

    private fun failedTap(index: Int, request: Long, token: IBinder) {
        if (request!=tapSerial) return
        // No new selection has been committed. Do not discard the last
        // delivered request, nor let the speculative UI block the next tap.
        main.post { if (request==tapSerial && homeToken===token) window.cancelRequest(index) }
        nextStructure=0L
        nextScan=0L
        schedule(0)
    }

    private fun clickTab(live: GalleryFooterBinding, index: Int, request: Long, token: IBinder) {
        val node=actions[if (index==0) live.leftSlot() else live.rightSlot()]
        if (live.selected()==index) {
            // The new destination is still the old selected, non-clickable
            // node. Verify again after the input region actually commits.
            forwardReversal(live,index,request,token)
            return
        }
        val ok = node != null && node.windowId==activeWindow && node.packageName?.toString()==TARGET &&
            node.isVisibleToUser && node.isEnabled && node.isClickable &&
            runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        println("gallery-navigation t=${SystemClock.elapsedRealtime()} action=$index accepted=$ok")
        if (ok) dispatched(live,index,token,request) else failedTap(index,request,token)
    }

    // Consumed only by an ordinary foreground observation. No repeated
    // input injection, timer clicks or extra accessibility tree polling.
    private fun resumeUnsent(row: GalleryFooterBinding?) {
        val turn=unsent ?: return
        val index=turn.resolve(row,tapSerial,SystemClock.elapsedRealtime())
        val token=homeToken
        val owned=index!=GalleryFooterBinding.Unsent.CANCEL && token!=null && unsentOwner?.invoke()==true
        if (owned && index==GalleryFooterBinding.Unsent.WAIT) return
        unsent=null
        unsentOwner=null
        if (owned && index>=0 && turn.serial()==tapSerial && row!=null && token!=null)
            clickTab(row,index,turn.serial(),token)
    }

    private val targetUid by lazy { runCatching {
        val pm = context.packageManager
        pm.getPackageUid(TARGET,0).takeIf { it > 0 && pm.getPackagesForUid(it)?.singleOrNull()==TARGET }
    }.getOrNull() }
    private val input by lazy { runCatching {
        val cls = Class.forName("android.hardware.input.IInputManager")
        val service = HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"), null,
            "getService", Context.INPUT_SERVICE)
        val instance = checkNotNull(HiddenApiBypass.invoke(Class.forName(cls.name+"\$Stub"), null,
            "asInterface", service))
        cls to instance
    }.getOrNull() }

    private fun forwardReversal(live: GalleryFooterBinding, index: Int, request: Long, token: IBinder) {
        val id=activeWindow
        val process=boundPid
        val revision=routeRevision
        val orientation=scanRotation
        val slot=if (index==0) live.leftSlot() else live.rightSlot()
        val x=slot.centerX().toInt()
        val y=slot.centerY().toInt()
        val deadline=SystemClock.uptimeMillis()+200
        // A routine full traversal can take up to 170 ms. Do not put it
        // between opening the slot and validating the committed input frame.
        deferScanUntil = deadline
        fun sameRoute() = request==tapSerial && revision==routeRevision && context.display.rotation==orientation
        fun current() = sameRoute() && SystemClock.uptimeMillis()<=deadline
        fun ownsHome() = sameRoute() && activeWindow==id && boundPid==process && pid==process &&
            !backgroundScan && !rotationDrawing && !missingRoot && searchOrigin==null && !modalVisible &&
            !viewerVisible && homeToken===token && window.viewerToken(id)===token
        fun valid() = current() && ownsHome()
        fun undelivered() {
            if (!ownsHome()) return
            unsent=GalleryFooterBinding.Unsent(live,request,SystemClock.elapsedRealtime()+1650L)
            unsentOwner=::ownsHome
            nextStructure=0L
            nextScan=0L
            schedule(0)
        }
        main.post {
            fun reject() { worker.post {
                if (request==tapSerial) deferScanUntil = 0L
                if (revision==routeRevision) failedTap(index,request,token)
            } }
            if (!current() || published==null || renderedWindow!=id || owner!=process ||
                parked || behindPopup || coveredByViewer || homeToken!==token || menuOwner?.menu!=null) {
                reject()
                return@post
            }
            var close: (() -> Unit)?=null
            close=window.openSlot(id,x,y) { committed ->
                if (!committed) worker.post {
                    if (request==tapSerial) deferScanUntil=0L
                    undelivered()
                } else worker.postAtFrontOfQueue dispatch@{
                    if (request==tapSerial) deferScanUntil = 0L
                    var delivered=false
                    var refusedDown=false
                    var before=live
                    try {
                        if (!valid()) return@dispatch
                        // After a reversal the old selected node can survive
                        // even after Flutter has rebuilt the clickable tab.
                        val fresh=readHome(live,actionOnly=true) ?: return@dispatch
                        before=fresh
                        if (!valid() || !fresh.sameControls(live)) return@dispatch
                        val node=actions[slot] ?: return@dispatch
                        if (!node.isEnabled || !node.isVisibleToUser || node.windowId!=id ||
                            node.packageName?.toString()!=TARGET) return@dispatch
                        // Flutter may have caught up during the commit. The
                        // newly clickable, verified semantic node is preferable.
                        if (fresh.selected()!=index) {
                            delivered=node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            return@dispatch
                        }
                        if (tabs.display(fresh.selected())==index && pendingTab<0) return@dispatch
                        val r=Rect().also(node::getBoundsInScreen)
                        if (!node.isSelected || !r.contains(x,y) || kotlin.math.abs(r.centerX()-x)>1 ||
                            kotlin.math.abs(r.centerY()-y)>1) return@dispatch
                        val uid=targetUid ?: return@dispatch
                        val (api,service)=input ?: return@dispatch
                        if (!current()) return@dispatch
                        val down=SystemClock.uptimeMillis()
                        fun send(action: Int): Boolean {
                            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x+.5f,y+.5f,0)
                            return try {
                                event.source=InputDevice.SOURCE_TOUCHSCREEN
                                HiddenApiBypass.invoke(api,service,"injectInputEventToTarget",event,1,uid)==true
                            } finally { event.recycle() }
                        }
                        refusedDown=true
                        if (send(MotionEvent.ACTION_DOWN)) {
                            refusedDown=false
                            try { delivered=send(MotionEvent.ACTION_UP) }
                            finally { if (!delivered) runCatching { send(MotionEvent.ACTION_CANCEL) } }
                        }
                    } catch (e: Exception) {
                        println("gallery-navigation reverse unavailable ${(e.cause ?: e).javaClass.simpleName}")
                    } finally {
                        main.post { close?.invoke() }
                        println("gallery-navigation t=${SystemClock.elapsedRealtime()} reverse=$index delivered=$delivered")
                        if (revision==routeRevision && id==activeWindow && process==boundPid) {
                            if (delivered) dispatched(before,index,token,request)
                            else if (refusedDown) undelivered()
                            else failedTap(index,request,token)
                        }
                    }
                }
            }
            if (close==null) reject()
        }
    }

    private fun leaveSearch() {
        searchOrigin = null
        searchDeadline = 0L
    }

    private fun checkReturn(now: Long) {
        val home = searchOrigin ?: return
        if (searchRotation != context.display.rotation || pid != boundPid || modalVisible ||
            activeWindow != searchWindow && activeWindow >= 0) {
            leaveSearch()
            tabs.clear()
            return
        }
        // During search Flutter continues to paint the entire home route
        // underneath the foreground route. Draws alone cannot prove a return.
        // Wait for the active accessibility pair to disappear and be rebuilt.
        if (searchDeadline != 0L) {
            if (binding == null && activeWindow == searchWindow) {
                searchDeadline = 0L
            } else if (now < searchDeadline) {
                binding = null
                return
            } else {
                leaveSearch()
                return
            }
        }
        val rebound = binding ?: return
        if (rebound.isRestoring(home)) {
            tabs.drawn(home.selected())
            tabDeadline = now + GalleryNavigation.CONFIRM_MS
        }
        leaveSearch()
    }

    private fun disconnectSettings() {
        leaveSearch()
        menuRead=null
        tabs.clear()
        returnTab.clear()
        actions = emptyMap()
        actionRow = emptyList()
        videoRow = false
        playerControls = emptyList()
        headerRow = emptyList()
        binding = null
        lastHome = null
        activeWindow = -1
        nextPidCheck = 0L
        arrivedAt = -1L
        nextStructure = 0L
        nextScan = 0L
        waitForViewerUntil = 0L
        enteringWindow = -1
        enteringUntil = 0L
        backgroundScan = false
        coveredHomePair = null
        main.post {
            ++routeRevision
            main.removeCallbacks(motion)
            finishWarmup()
            window.hide()
            published = null
            albumSource = null
            menuOwner = null
            backdrop = null
            resizingUntil = 0L
            inlineResize = false
            inlineStartup = false
            homeToken = null
            photoReturn.clear()
            verifiedAt = 0L
            coveredByViewer = false
            checkingHome = false
            viewerButtons = emptyList()
            earlyPlayer = emptyList()
            behindPopup = false
            pendingFace = null
            main.removeCallbacks(endPreview)
            viewerVideo = false
            handoff.clear()
            probingVideo = false
            videoViewport = null
            videoRotation = -1
            viewerAnchor.clear()
            drawingOnly = false
            awaitingProof = false
            renderedWindow = -1
            parked = false
            lease.putInt(0,0)
            if (tracking) {
                BloomTiltTracker.unregister(poseOwner)
                tracking = false
            }
        }
    }

    // The first composition can be laid out while the renderer starts.
    // Until a second scan confirms live actions only the paired native
    // filters can show artwork. Do not expose the child or any touch area.
    private fun drawStartup(pair: GalleryFooterBinding, cfg: GlassConfig, id: Int,
                            process: Int, observedAt: Long) {
        if (pair.search() == null || cfg.activeGlasmioFace == null || !cfg.liquidGlassEnabled ||
            cfg.solidBarEnabled || coveredByViewer || published != null ||
            SystemClock.elapsedRealtime() - observedAt !in 0L..500L) return
        val token = window.startupToken(id) ?: return
        main.removeCallbacks(motion)
        inlineStartup = true
        inlineResize = false
        resizingUntil = 0L
        parked = false
        photoReturn.clear()
        homeToken = token
        renderedWindow = id
        backdrop = pair
        current = cfg
        owner = process
        verifiedAt = observedAt
        ++generation
        publish()
        if (lease.getInt(0) != 0) {
            wakeRenderer()
            println("gallery-footer t=${SystemClock.elapsedRealtime()} startup artwork window=$id")
        }
    }

    private fun refresh() {
        scheduled = Long.MAX_VALUE
        val defer = deferScanUntil - SystemClock.uptimeMillis()
        if (defer > 0L) { schedule(defer); return }
        val scanRequest=tapSerial
        val now = SystemClock.elapsedRealtime()
        val revision = routeRevision
        try {
            if (now >= nextSettings) {
                val wasOffline = settings.disconnected
                val reply = settings.read(now)
                if (reply == null) {
                    if (!wasOffline) disconnectSettings()
                    // On package replacement retire the obsolete host. Only
                    // the installed module's receiver may start its successor.
                    if (!java.io.File(context.applicationInfo.sourceDir).isFile) {
                        main.post { exitProcess(0) }
                        return
                    }
                    schedule((settings.retryAt-SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                    return
                }
                config = reply.galleryAppearance()
                nextSettings = now + 700
                if (!config.enabled) {
                    leaveSearch()
                    main.post { lease.putInt(0, 0); exitProcess(0) }
                    return
                }
                if (firstSettings) {
                    firstSettings = false
                    println("gallery-footer settings connected")
                    val appearance = config
                    main.post { warmLayout(appearance) }
                }
            }
            if (now >= nextScan || scanRotation != context.display.rotation) {
                val previous = binding
                val previousWindow = activeWindow
                val rotation = context.display.rotation
                val rotated = scanRotation != rotation
                if (rotated) {
                    if (scanRotation >= 0 && activeWindow >= 0 && now >= rotationUntil) {
                        rotationWindow = -1
                        rotationUntil = now + ROTATION_LIMIT_MS
                    }
                    scanRotation = rotation
                    tabs.clear()
                    nextStructure = 0L
                }
                val turning = now < rotationUntil
                val hadActions = actionRow.isNotEmpty()
                val hadPlayer = videoRow
                binding = readHome(previous?.takeIf { now < nextStructure && now >= enteringUntil },
                    rotatingParent = if (turning) rotationWindow else -1)
                lastScan = SystemClock.elapsedRealtime()
                if (rotation != context.display.rotation) {
                    nextScan = 0L
                    nextStructure = 0L
                    schedule(0)
                    return
                }
                // Flutter can keep a complete but old tree while its
                // surface has already swapped width and height.
                if (lastScan < rotationUntil) {
                    @Suppress("DEPRECATION")
                    context.display.getRealSize(viewport)
                    binding = binding?.takeIf {
                        it.fitsRotation(viewport.x,viewport.y) || (rotationWindow != activeWindow &&
                            it.transposedDisplay(viewport.x,viewport.y,readFrame))
                    }
                    if (binding == null || rotationDrawing || binding?.search() == null) nextStructure = 0L
                    if (!rotationDrawing && binding?.search() != null) {
                        // The first verified pair ends fast polling. Search
                        // may still move once more during insets settlement.
                        rotationUntil = 0L
                        rotationWindow = -1
                        quickScanUntil = lastScan + 300L
                        println("gallery-footer t=$lastScan rotation settled=$rotation window=$activeWindow")
                    }
                }
                if (previousWindow != activeWindow && activeWindow >= 0 && !rotationDrawing) {
                    // A warm task often has the same ID. HyperOS still
                    // transforms its virtual buttons through the resume zoom.
                    aligningWindow = activeWindow
                    arrivedAt = lastScan
                    alignUntil = lastScan + 650L
                    quickScanUntil = lastScan + 450L
                }
                if (activeWindow != previousWindow && activeWindow >= 0)
                    opening(activeWindow,lastScan)
                // Flutter can publish an empty root or the player before
                // any editor actions. Only a new entry starts a short burst.
                if (lastScan < enteringUntil && activeWindow == enteringWindow && actionRow.isEmpty() &&
                    !backgroundScan && !modalVisible &&
                    GalleryFooterBinding.openingPlayer(playerControls,videoFrame).size == 2) {
                    // Cached tabs below the incoming player are not the foreground.
                    binding = null
                    actions = emptyMap()
                }
                if (lastScan >= enteringUntil || activeWindow >= 0 && activeWindow != enteringWindow ||
                    modalVisible && !incompleteScan || actionRow.size == 5 || backgroundScan) {
                    enteringUntil = 0L
                    enteringWindow = -1
                }
                if (waitForViewerUntil > 0L) {
                    if (binding == null || previousWindow != activeWindow || lastScan >= waitForViewerUntil) {
                        waitForViewerUntil = 0L
                    } else binding = null
                }
                // Popup semantics replace the home tree. Carry only an
                // actual painted endpoint through the same live window.
                val menu=menuRead
                if (binding==null && menu!=null && !menu.paintOnly && modalVisible && !backgroundScan &&
                    activeWindow==previousWindow && menu.window==activeWindow && menu.pid==boundPid &&
                    menu.orientation==rotation && menu.token===window.viewerToken(activeWindow) &&
                    tabs.confirmed(menu.pair.selected())) {
                    returnTab.arm(menu.pair,boundPid,activeWindow,rotation,menu.token,lastScan)
                }
                if (binding == null || activeWindow != previousWindow || previous?.tabs() != binding?.tabs()) tabs.clear()
                checkReturn(lastScan)
                if (binding == null) tabs.clear()
                resumeUnsent(binding)
                if (actionRow.isNotEmpty() && (previousWindow != activeWindow || boundPid == 0)) nextPidCheck = 0
                if (binding != null && !turning) quickScanUntil = 0L
                // One short burst on the falling edge only. A hidden
                // toolbar must not turn into an unbounded full-tree poll.
                if ((hadActions && actionRow.isEmpty() || hadPlayer && !videoRow) && previousWindow == activeWindow &&
                    activeWindow >= 0 && searchOrigin == null && (!modalVisible || incompleteScan)) {
                    quickScanUntil = maxOf(quickScanUntil,lastScan+480L)
                    nextStructure = 0L
                }
                if (binding != null || modalVisible || viewerVisible) openingUntil = 0L
                if (binding != null && (rotated || aligningWindow != activeWindow)) {
                    aligningWindow = activeWindow
                    alignUntil = lastScan + 550L
                }
                // Flutter publishes the two tabs before the far-side search
                // action during rotation. Refreshing only cached tab nodes
                // cannot discover that third node. Bound full reads to startup.
                val awaitingSearch = binding != null && binding?.search() == null && lastScan < alignUntil
                if (binding!=null && previous!=null && previous.selected()!=binding?.selected())
                    alignUntil=lastScan+550L
                val awaitingHeader = !rotationDrawing && lastScan<alignUntil && binding?.let {
                    it.search()!=null && (headerRow.isEmpty() || headerRow.size!=2-tabs.display(it.selected()))
                } == true
                if (awaitingSearch || awaitingHeader) nextStructure = 0L
                if (binding != null || activeWindow < 0 || previousWindow != activeWindow) lastHome = binding
                if (previous != binding || previousWindow != activeWindow && binding != null) {
                    println("gallery-footer t=$lastScan binding=${binding ?: "no unique native tab pair"}")
                    if (previousWindow != activeWindow || previous == null ||
                        lastScan >= alignUntil && previous.tabs() != binding?.tabs()) nextPidCheck = 0
                }
                nextScan = lastScan + when {
                    menuRead?.rowWait!=null -> menuRead?.rowWait?.interval(lastScan) ?: 80L
                    menuRead!=null -> 180L
                    lastScan < rotationUntil && activeWindow < 0 -> 48L
                    lastScan < rotationUntil -> 32L
                    lastScan < enteringUntil -> 32L
                    awaitingSearch || awaitingHeader -> 64L
                    lastScan < openingUntil -> 32L
                    lastScan < alignUntil && viewport.y > viewport.x && binding?.search() != null &&
                        binding?.centeredIn(viewport.x,viewport.y) != true -> 40L
                    lastScan < quickScanUntil -> 60L
                    waitForViewerUntil > 0L -> 64L
                    pendingTab >= 0 -> if (tabDeadline-now > 3800) 70L else 160L
                    searchDeadline != 0L -> 140L
                    searchOrigin != null -> 360L
                    binding != null -> 250L
                    else -> 650L
                }
            }
            val orientation = scanRotation
            // Gallery's own application root is available before Flutter
            // builds its first action tree. Prepare at most once for that
            // opening. A window alone grants neither drawing nor input.
            val firstRoot = activeWindow >= 0 && openingWindow == activeWindow &&
                startingWindow != activeWindow && lastScan < openingUntil && readFrame != null &&
                !missingRoot && !incompleteScan && !modalVisible && !viewerVisible &&
                binding == null && searchOrigin == null && !rotationDrawing && !backgroundScan && lastScan >= rotationUntil
            if (firstRoot) {
                startingWindow = activeWindow
                nextPidCheck = 0L
            }
            if (!rotationDrawing && !backgroundScan &&
                (firstRoot || binding != null || actionRow.isNotEmpty() || playerControls.size == 2) && now >= nextPidCheck) {
                val first = binding
                val initialFrame = readFrame
                val parent = activeWindow
                val appearance = config
                val startedAt = SystemClock.elapsedRealtime()
                val fromOpen = if (openingWindow == parent) startedAt - openedAt else -1L
                pid = ProcessBuilder("/system/bin/pidof", TARGET).start().inputStream.bufferedReader()
                    .use { it.readText().trim().toIntOrNull() ?: 0 }
                nextPidCheck = if (pid > 0) now + 2500 else now + 64
                if (pid != boundPid) { leaveSearch(); tabs.clear(); returnTab.clear() }
                if (pid > 0 && pid != attemptedPid) {
                    // The previous PID may have rejected the updated library.
                    // It must not veto preparation for this distinct process.
                    val starting = pid
                    val observedAt = lastScan
                    val initial = first?.let { artworkFor(it,observedAt) }
                    main.post {
                        finishWarmup()
                        if (initial != null && orientation == context.display.rotation &&
                            revision == routeRevision && !coveredByViewer && published == null)
                            window.prepare(initial,appearance,parent,initialFrame)
                    }
                    attemptedPid = pid
                    val loader = ProcessBuilder("$ROOT/loader", pid.toString(), "4").redirectErrorStream(true).start()
                    println(loader.inputStream.bufferedReader().use { it.readText() })
                    boundPid = if (loader.waitFor() == 0) pid else 0
                    val readyAt = SystemClock.elapsedRealtime()
                    println("gallery-footer t=$readyAt window=$parent discovery=$fromOpen renderer=${readyAt-startedAt} firstRoot=$firstRoot")
                    if (boundPid == starting && initial != null) main.post {
                        if (orientation == context.display.rotation && revision == routeRevision)
                            drawStartup(initial,appearance,parent,starting,observedAt)
                    }
                    // During the launch zoom, virtual screen bounds can move
                    // significantly before the renderer becomes ready. Never
                    // publish the old coordinates, or an old page's actions.
                    binding = readHome(first)
                    lastScan = SystemClock.elapsedRealtime()
                    if (activeWindow != parent || revision != routeRevision) {
                        binding = null
                        actionRow = emptyList()
                        videoRow = false
                    }
                    if (firstRoot && binding != null) {
                        aligningWindow = parent
                        alignUntil = lastScan + 550L
                        openingUntil = 0L
                        println("gallery-footer t=$lastScan first actions window=$parent")
                    }
                    lastHome = binding
                    nextScan = lastScan + 24L
                }
            }
            val drawingPair = if (rotationDrawing) binding else null
            val drawingPass = rotationDrawing
            if (lastScan>=tabDeadline) returnTab.clear()
            val active = binding?.takeIf { !drawingPass && pid > 0 && pid == boundPid }?.let {
                // A confirmed return may still expose the outgoing tab.
                // Restore only an accepted request inside its original
                // deadline. Never replay the native click on re-entry.
                if (pendingTab<0 && returnTab.armed()) {
                    val restored=returnTab.consume(it,pid,activeWindow,orientation,
                        window.viewerToken(activeWindow),lastScan)
                    if (restored>=0) tabs.drawn(restored)
                }
                tabs.observe(it.selected(), lastScan >= tabDeadline)
                it.withSelection(tabs.display(it.selected()))
            }
            // Flutter may cache the last frame of the covered home route.
            // Keep its already verified native artwork isolated even while
            // Search is above it. Otherwise a stationary return can leave
            // the original labels and icons frozen under the shared row.
            // This does not mount a window or retain any touch target.
            val coveredHome = searchOrigin?.takeIf {
                active == null && pid == boundPid && activeWindow == searchWindow
            }
            val source = pid
            val scannedWindow = activeWindow
            val uncertain = missingRoot && scannedWindow < 0 && searchOrigin == null && !modalVisible
            val partial = incompleteScan && scannedWindow >= 0 && active == null && searchOrigin == null
            val popup = menuRead?.takeIf { it.window==scannedWindow && it.pid==source &&
                it.orientation==orientation && modalVisible && searchOrigin==null && active==null }
            val watch = watchFor(binding?.takeIf { active!=null && !modalVisible && searchOrigin==null },
                maxOf(now,lastScan),scanRequest)
            val artwork = active?.let { artworkFor(it,lastScan) }
            // The two real commands can lead the footer. Only use that pair
            // on Photos, never create a left-hand touch target on Albums.
            val headerBinding = binding?.takeIf { active!=null && searchOrigin==null && !modalVisible &&
                headerRow.size in 1..2 }?.let {
                if (active?.selected()==0 && headerRow.size==2) it.withSelection(0) else it
            }
            val header = headerBinding?.let { tabs.headerFor(it,headerRow,readFrame) }.orEmpty()
            val transitionHeader = if (header.isEmpty())
                headerBinding?.let { tabs.transitionHeader(it,headerRow,readFrame) }.orEmpty() else emptyList()
            val layoutFrame = readFrame
            val translated = slidingRow
            val cfg = config
            val away = scannedWindow < 0 && active == null && searchOrigin == null && !modalVisible
            val possibleViewer = scannedWindow >= 0 && active == null && !modalVisible && searchOrigin == null
            val galleryRoute = searchOrigin == null && (!modalVisible || partial)
            val viewer = viewerVisible
            val bound = source > 0 && source == boundPid
            val live = if (possibleViewer && viewer && bound)
                actionRow else emptyList()
            val liveVideo = live.isNotEmpty() && videoRow
            val livePlayer = if (possibleViewer && bound) playerControls else emptyList()
            val liveViewport = videoFrame?.takeIf { it == layoutFrame && bound && galleryRoute }
            val passive = backgroundScan
            val passiveHome = coveredHomePair
            val initialPlayer = if (live.isEmpty() && livePlayer.size==2 && !passive && !partial &&
                lastScan >= rotationUntil && liveViewport != null && bound && galleryRoute)
                GalleryFooterBinding.openingPlayer(livePlayer,liveViewport) else emptyList()
            val disabledRow = artworkOnly
            val routeScan = lastScan
            val confirmedAt = maxOf(lastScan, now)
            val arrival = if (scannedWindow == aligningWindow && confirmedAt-arrivedAt in 0L..280L)
                arrivedAt + 280L else 0L
            val movingTask = active != null && artwork != null && active.transformedFrom(artwork) &&
                scannedWindow == aligningWindow && confirmedAt < alignUntil
            main.post {
                if (revision != routeRevision || orientation != context.display.rotation) return@post
                // An in-flight home read may predate the new destination.
                // Still process viewer, search and window lifecycle changes.
                if (active!=null && scanRequest!=tapSerial && renderedWindow==scannedWindow &&
                    owner==source && published?.sameControls(active)==true && !passive) return@post
                if (orientation != displayRotation) rotations.onDisplayChanged(context.display.displayId)
                if (current != cfg && bound && source == owner) window.commitFace(scannedWindow,cfg)
                // The Flutter popup replaces the semantics tree but leaves
                // the same home surface beneath it. Keep its exact header
                // and live backdrop. Native menu rows retain ALL input.
                val menuHome = published ?: backdrop?.takeIf { parked || behindPopup || coveredByViewer }
                val inlineMenu = coveredByViewer && popup?.paintOnly==true && menuOwner?.let {
                    it.paintOnly && it.token===popup.token && it.header==popup.header
                }==true &&
                    !passive && !parked && viewerButtons.isEmpty() && earlyPlayer.isEmpty() &&
                    popup.albumMatch(source,scannedWindow,orientation,homeToken,menuHome,layoutFrame)
                if (popup!=null && bound && source==owner && renderedWindow==scannedWindow &&
                    homeToken===popup.token && window.ownerToken(scannedWindow)===popup.token &&
                    menuHome!=null && menuHome.selected()==popup.pair.selected() && menuHome.sameControls(popup.pair) &&
                    (inlineMenu || !coveredByViewer && !popup.paintOnly) && resizingUntil==0L &&
                    window.holdMenu(inlineMenu)) {
                    val refresh=menuOwner!=popup || current!=cfg || parked || behindPopup!=passive
                    if (menuOwner?.menu==null) ++tapSerial
                    parked=false
                    behindPopup=passive
                    published=if (passive || inlineMenu) null else popup.pair
                    menuOwner=popup
                    headerButtons=popup.header
                    paintProbe=0
                    verifiedAt=confirmedAt
                    current=cfg
                    main.removeCallbacks(motion)
                    if (refresh) {
                        ++frameNumber
                        println("gallery-header menu=${popup.menu?.kind()} window=$scannedWindow t=$confirmedAt")
                    }
                    publish()
                    if (refresh) wakeRenderer()
                    return@post
                }
                val oldHeader=menuOwner
                paintProbe=0
                val resizing = confirmedAt < resizingUntil && bound && source == owner &&
                    !parked && !coveredByViewer && homeToken != null &&
                    window.ownerToken(renderedWindow) === homeToken &&
                    (scannedWindow == renderedWindow || scannedWindow < 0)
                if (drawingPass) {
                    if (resizing && drawingPair?.search() != null && drawingPair != backdrop &&
                        window.stageRotation(renderedWindow,checkNotNull(homeToken),
                            drawingPair.selected(),drawingPair) != null) {
                        backdrop = drawingPair
                        inlineResize = true
                        verifiedAt = confirmedAt
                        ++generation
                        publish()
                        wakeRenderer()
                    }
                    return@post
                }
                // Old or missing nodes cannot reactivate input. Hold the
                // draw-only reference only inside this same rotation.
                if (resizing && !viewer && galleryRoute && (active == null || inlineResize && active.search() == null)) return@post
                val gap = (uncertain || partial) && coveredByViewer
                val windowId = if (gap && uncertain) renderedWindow else scannedWindow
                val eligible = bound && (possibleViewer || gap)
                val retained = bound && source == owner && backdrop != null &&
                    context.display.rotation == lastRotation && homeToken != null &&
                    (published != null || parked || coveredByViewer || behindPopup)
                val recheck = retained && !away && windowId == renderedWindow &&
                    (parked || coveredByViewer || possibleViewer || partial) && galleryRoute
                val token = if (recheck || passive || eligible && !away &&
                    (live.isNotEmpty() || viewerButtons.isNotEmpty() || initialPlayer.isNotEmpty()))
                    window.viewerToken(windowId) else null
                val focusChanged = behindPopup != passive
                behindPopup = false
                // When the shade briefly uncovers the same Photos window,
                // the root can reappear one scan before its action nodes.
                // Keep the already suspended child, never its tap targets.
                val passiveGap = passive && retained && !coveredByViewer && !viewer && !resizing &&
                    galleryRoute && passiveHome == null && livePlayer.isEmpty() && windowId == renderedWindow &&
                    token != null && token === homeToken && oldHeader?.let {
                        it.pid == source && it.window == windowId && it.token === token &&
                            it.orientation == orientation && it.frame == layoutFrame
                    } == true
                if (passive && !passiveGap) {
                    // Do not delegate any taps or create a window under a
                    // floating app. Reuse only a surviving verified owner.
                    val original = token != null && ((homeToken === token && window.ownerToken(windowId) === token) ||
                        viewerAnchor.matchesOwner(source,windowId,orientation,token))
                    val verified = original && bound && source == owner && windowId == renderedWindow &&
                        orientation == lastRotation && !resizing && galleryRoute
                    val sameHome = !coveredByViewer && retained && passiveHome != null &&
                        passiveHome.tabs() == backdrop?.tabs() && passiveHome.search() == backdrop?.search() &&
                        passiveHome.selected() == backdrop?.selected()
                    if (!verified || !coveredByViewer && !sameHome ||
                        homeToken != null && !window.suspendInput()) {
                        menuOwner=null
                        main.removeCallbacks(motion)
                        if (published != null) window.suspendInput()
                        published = null
                        lease.putInt(0,0)
                        return@post
                    }
                    behindPopup = true
                    published = null
                    clickSlot = -1
                    if (focusChanged) println("gallery-footer t=$confirmedAt visible behind popup window=$windowId photo=$coveredByViewer")
                    if (sameHome) {
                        menuOwner=oldHeader?.takeIf { it.token===token && it.window==windowId &&
                            it.pid==source && it.orientation==orientation && it.frame==layoutFrame &&
                            passiveHome!=null && passiveHome.selected()==it.pair.selected() && passiveHome.sameControls(it.pair) }?.copy(menu=null)
                        parked = false
                        val changedFace = current != cfg
                        current = cfg
                        verifiedAt = confirmedAt
                        main.removeCallbacks(motion)
                        if (focusChanged || changedFace) ++frameNumber
                        publish()
                        if (focusChanged || changedFace) wakeRenderer()
                        return@post
                    }
                }
                // Keep the original child and the two verified plates even
                // when the viewer has no buttons. Never copy the drawing
                // into the obscuring window or accept a background click.
                val missingDuringReturn = !coveredByViewer && !viewer && partial &&
                    confirmedAt < window.returnUntil
                if (retained && (away || passiveGap || recheck && (token == null || missingDuringReturn)) &&
                    window.retain(renderedWindow,homeToken,token,coveredByViewer)) {
                    // Preserve only immutable geometry on the existing child.
                    // A popup can replace the entire home tree before focus
                    // returns, so retain its anchors until the next real scan.
                    menuOwner=oldHeader?.takeIf { !coveredByViewer && it.token===homeToken &&
                        it.window==renderedWindow && it.pid==source && it.orientation==orientation }
                    if (!parked) {
                        println("gallery-footer t=$confirmedAt suspended window=$renderedWindow photo=$coveredByViewer")
                        photoReturn.obscured()
                        checkingHome = false
                        clickSlot = -1
                        if (viewerButtons.isNotEmpty()) drawingOnly = true
                        generation++
                    }
                    parked = true
                    returningAt = 0L
                    published = null
                    main.removeCallbacks(motion)
                    verifiedAt = confirmedAt
                    publish()
                    if (missingDuringReturn && !away && token != null) worker.post {
                        if (revision == routeRevision) {
                            nextScan = 0L
                            schedule(32L)
                        }
                    }
                    return@post
                }
                val resumed = parked && recheck && token != null && token === homeToken &&
                    window.ownerToken(windowId) === token
                if (parked && !resumed) {
                    window.hide()
                    parked = false
                }
                val waitingForLayout = active?.transformedFrom(backdrop) == true || (partial && !coveredByViewer)
                if (resumed && waitingForLayout && window.suspendInput()) {
                    if (returningAt == 0L) returningAt = confirmedAt
                    if (confirmedAt - returningAt < (if (active != null) 900L else 350L)) {
                        verifiedAt = confirmedAt
                        publish()
                        return@post
                    }
                }
                if (resumed) {
                    println("gallery-footer t=$confirmedAt resumed window=$windowId photo=$coveredByViewer")
                    parked = false
                    generation++
                }
                if (current.flowHorizontalStrength != cfg.flowHorizontalStrength ||
                    current.flowVerticalStrength != cfg.flowVerticalStrength) dynamics = LiquidMotion.State()
                val verifyHome = coveredByViewer && active != null
                val sameParent = bound && (possibleViewer || gap || verifyHome) && source == owner &&
                    windowId == renderedWindow && lastRotation == context.display.rotation &&
                    photoReturn.reference() != null && homeToken?.let { parent -> window.ownerToken(windowId) === parent &&
                        (if (token!=null) token===parent else window.stillOwnedBy(windowId,parent)) } == true
                if (verifyHome && !sameParent) window.hide()
                // The moving semantic row can win the race with the filter
                // pair. Suspend input just as on a native transition receipt.
                // A subsequent stationary copy alone cannot grant it back.
                if (sameParent && !coveredByViewer && !passive && !resizing &&
                    translated?.albumSlideFrom(photoReturn.reference(),layoutFrame)==true)
                    photoReturn.viewer(routeScan,true)
                val confirmed = verifyHome && sameParent && photoReturn.confirmed(active,routeScan)
                val staleTabs = verifyHome && photoReturn.blocksTabs(sameParent,confirmed)
                // Resolve AFTER checking return ownership. The background
                // tabs often resurface before the next media item settles.
                val sameViewer = viewerAnchor.owns(source,windowId,orientation,token,routeScan)
                val buttons = viewerAnchor.resolve(live,source,windowId,orientation,token,
                    eligible || staleTabs,routeScan)
                val visual = buttons.isNotEmpty() && (live.isEmpty() || disabledRow)
                val probe = staleTabs && !checkingHome
                if (staleTabs != checkingHome) ++generation
                checkingHome = staleTabs
                if (confirmed) println("gallery-footer t=$confirmedAt home pair and actions confirmed")
                val foreground = active?.takeUnless { staleTabs }
                val measured = foreground?.takeIf { window.bind(artwork ?: it,cfg,windowId,layoutFrame) }
                // A restored task can have a new child under the old token.
                // Keep the zoom entirely inside the parent until the same
                // three actions settle. Never park a visible or pressed bar.
                val staging = movingTask && !coveredByViewer && !resizing && !parked &&
                    published == null && measured != null && cfg.activeGlasmioFace != null &&
                    cfg.liquidGlassEnabled && !cfg.solidBarEnabled && window.holdStartup(windowId)
                val ready = measured.takeUnless { staging }
                // With the renderer already ready the first traversal may
                // precede layout. Paint only the freshly matched filters,
                // using the same no-input startup path as parallel loading.
                if (ready == null && foreground != null && artwork != null && !inlineStartup &&
                    !resizing && !parked && !coveredByViewer && published == null)
                    drawStartup(artwork,cfg,windowId,source,routeScan)
                val returning = confirmed && ready != null &&
                    window.confirmReturn(homeToken,photoReturn.transitionStart())
                // A photo pop draws a scaled copy of the home row before
                // Flutter makes its actions accessible. A covered route can
                // only supply a reference for native drawing recognition.
                // Never lend the viewer an active tab or any touch region.
                val hadToolbar = photoReturn.toolbarSeen()
                val matchHome = photoReturn.keep(sameParent && foreground == null,gap,viewer,routeScan,
                    live.size == 5 && !disabledRow)
                if (foreground == null && (photoReturn.reference() == null || !window.coverPhoto())) {
                    photoReturn.clear()
                    window.hide()
                }
                val covered = if (matchHome) photoReturn.reference() else null
                // The system may still be preparing the child's new surface.
                // Keep isolating artwork in that exact parent's underlying frame.
                val scene = artwork?.takeIf { !staleTabs && (ready != null || window.preparing(windowId)) } ?:
                    coveredHome ?: covered
                val starting = if (buttons.isEmpty() && !staleTabs && foreground == null &&
                    token != null && !parked && !resizing) initialPlayer else emptyList()
                val inViewer = covered != null || buttons.isNotEmpty() || starting.isNotEmpty()
                val proof = visual && live.isEmpty() && (!gap || viewerVideo && sameViewer) && token != null
                if (proof && canWake && !observingViewer) {
                    observingViewer = true
                    observeDraws(viewer = true)
                }
                val modeChanged = drawingOnly != visual || awaitingProof != proof
                val sameRow = viewerButtons == buttons && owner == source && windowId == renderedWindow &&
                    (buttons.isEmpty() || sameViewer)
                val confirmedVideo = liveVideo || livePlayer.size>=2 &&
                    GalleryFooterBinding.videoViewer(livePlayer,buttons)
                val carry = handoff.probe(confirmedVideo, sameRow && buttons.size==5 &&
                    viewerVideo && videoViewport!=null && videoRotation==orientation && galleryRoute,routeScan)
                // A missing action tree already has its own native drawing
                // proof. If a complete but undecided tree appears, require
                // a newly paired player before sampling video for the editor.
                val requirePlayer = carry && live.isNotEmpty()
                val video = starting.isNotEmpty() || buttons.isNotEmpty() && (confirmedVideo || carry ||
                    live.isEmpty() && sameRow && viewerVideo)
                // Publish the optical profile ahead of the first player frame.
                // Neither the viewport nor a covered grid asserts "video".
                val viewport = when {
                    !galleryRoute || resizing || !bound || (!inViewer && ready == null) -> null
                    liveViewport != null && (ready != null || token != null) -> liveViewport
                    (sameParent || sameViewer || sameRow && video) &&
                        windowId == renderedWindow && source == owner && videoRotation == orientation -> videoViewport
                    else -> null
                }
                val proofChanged = probingVideo != requirePlayer
                probingVideo = requirePlayer
                val extentChanged = videoViewport != viewport || viewport != null && videoRotation != orientation
                val videoChanged = viewerVideo != video || earlyPlayer != starting || video && extentChanged
                val buttonsChanged = !sameRow || videoChanged
                if (videoChanged) println("gallery-video controls=$video window=$windowId viewport=$viewport")
                viewerVideo = video
                earlyPlayer = starting
                videoViewport = viewport
                videoRotation = if (viewport != null) orientation else -1
                if (modeChanged) println("gallery-footer t=$confirmedAt viewer visualOnly=$visual live=${live.size} gap=$gap")
                drawingOnly = visual
                awaitingProof = proof
                if (buttonsChanged) ++viewerEpoch
                viewerButtons = buttons
                val sameHeader = oldHeader?.takeIf { !inViewer && ready!=null && ready.selected()==it.pair.selected() &&
                    it.pid==source && it.window==windowId && it.orientation==orientation &&
                    it.token===window.ownerToken(windowId) && ready.sameControls(it.pair) &&
                    it.frame==liveViewport }
                // Layout can trail the one-shot draw receipt. Retry with the
                // measured anchor, never the popup or an expired row wait.
                val returningHeader = albumSource?.takeIf { inViewer && sameParent &&
                    !viewer && !passive && buttons.isEmpty() && starting.isEmpty() &&
                    photoReturn.albumPaint(confirmedAt,GalleryNavigation.CONFIRM_MS) &&
                    it.albumMatch(source,windowId,orientation,homeToken,scene,viewport) &&
                    window.holdMenu(coveredAlbum=true) }
                val measuredHeader = header.ifEmpty { sameHeader?.header.orEmpty() }
                val nextHeader = if (ready != null && !inViewer)
                    measuredHeader.ifEmpty { transitionHeader } else returningHeader?.header.orEmpty()
                val headerChanged = headerButtons != nextHeader
                headerButtons = nextHeader
                if (headerChanged && nextHeader.isNotEmpty())
                    println("gallery-header paired window=$windowId actions=${nextHeader.size}")
                val changed = coveredByViewer != inViewer || backdrop?.tabs() != scene?.tabs() ||
                    backdrop?.search() != scene?.search() || backdrop?.leftSlot() != scene?.leftSlot() ||
                    backdrop?.rightSlot() != scene?.rightSlot() ||
                    owner != source || windowId != renderedWindow || context.display.rotation != lastRotation
                paintProbe=if (ready!=null && !inViewer && watch==selectionWatch) watch else 0
                val refreshFrame = resumed || focusChanged || current != cfg || videoChanged || proofChanged ||
                    oldHeader?.menu!=null || paintProbe!=armedSelection ||
                    (inViewer && headerChanged && returningHeader!=null) ||
                    (inViewer && extentChanged && viewport != null) || (foreground != null && scene != null &&
                    (changed || headerChanged || ready != null && published == null)) ||
                    (buttons.isNotEmpty() && (buttonsChanged || modeChanged))
                val resolvedHeader = if (foreground != null && scene != null) {
                    arrivalGuardUntil = arrival
                    renderedWindow = windowId
                    homeToken = window.ownerToken(windowId)
                    photoReturn.home(scene,routeScan)
                    if (liveViewport!=null && ready!=null && measuredHeader.isNotEmpty() &&
                            ((ready.selected()==0 && nextHeader.size==2) ||
                            (ready.selected()==1 && nextHeader.size==1))) {
                        homeToken?.let { MenuOwner(windowId,source,orientation,it,ready,nextHeader,liveViewport) }
                    } else null
                } else {
                    if (scene == null && photoReturn.reference() == null) homeToken = null
                    null
                }
                menuOwner=resolvedHeader ?: returningHeader
                if (!inViewer || !sameParent || buttons.isNotEmpty() || starting.isNotEmpty() || viewer) {
                    val measuredAlbum=resolvedHeader?.takeIf {
                        it.albumMatch(source,windowId,orientation,homeToken,scene,viewport)
                    }
                    if (measuredAlbum==null) albumSource=null
                    else if (measuredAlbum!=oldHeader || albumSource==null)
                        albumSource=measuredAlbum.copy(paintOnly=true)
                }
                if (inViewer && scene == null) renderedWindow = windowId
                if (coveredByViewer != inViewer || buttonsChanged && (buttons.isNotEmpty() || starting.isNotEmpty()))
                    println("gallery-footer t=$confirmedAt covered=$inViewer viewer=$viewer buttons=${buttons.size} homeRef=${covered!=null}")
                coveredByViewer = inViewer
                val drawingResize = resizing && !inViewer && foreground != null && ready == null &&
                    scene?.search() != null && window.preparing(windowId)
                val fromStartup = inlineStartup && windowId == renderedWindow && owner == source &&
                    !inViewer && foreground != null && scene?.search() != null
                val drawingStartup = fromStartup && ready == null
                if (inlineStartup != drawingStartup) ++generation
                inlineStartup = drawingStartup
                if (inlineResize != drawingResize) ++generation
                inlineResize = drawingResize
                if (!resizing || ready != null) resizingUntil = 0L
                if (changed || modeChanged || buttonsChanged || proofChanged || focusChanged || current != cfg ||
                    (inViewer && extentChanged && viewport != null) ||
                    hadToolbar != photoReturn.toolbarSeen()) generation++
                backdrop = scene
                published = ready
                current = cfg
                owner = source
                verifiedAt = confirmedAt
                main.removeCallbacks(motion)
                // The grid may be completely still on pop. Commit the new
                // native owner before requesting a repaint, even if Compose
                // has already emitted its only (stationary) geometry sample.
                if (refreshFrame) ++frameNumber
                publish()
                if ((refreshFrame || probe) && lease.getInt(0) != 0) wakeRenderer()
                if (ready != null && lease.getInt(0) != 0) window.reveal(returning,fromStartup)
            }
        } catch (error: Throwable) {
            leaveSearch()
            error.printStackTrace()
            main.post { lease.putInt(0, 0); exitProcess(1) }
            return
        }
        schedule((nextScan - SystemClock.elapsedRealtime()).coerceIn(0L, 500L))
    }

    private fun target(bounds: android.graphics.RectF) {
        lease.putFloat(bounds.left).putFloat(bounds.top).putFloat(bounds.right).putFloat(bounds.bottom)
    }
    private fun writeGeometry(frame: Int = frameNumber) {
        // Keep contact, raw spring and measured height in the same transaction.
        lease.putFloat(112, window.contact)
        lease.putFloat(116, window.pressProgress)
        lease.putFloat(120, window.lensHeight)
        lease.position(160)
        target(window.surfaceBounds)
        target(window.search)
        lease.position(736)
        target(window.lens)
        lease.putFloat(window.lift).putInt(frame)
    }
    // Runs with Compose draw on the host's main thread. Do not advance the
    // pose tracker, refresh the lease lifetime, or start a second timer here.
    private fun onMotion() {
        if (published == null || current.activeGlasmioFace == null || lease.getInt(0) == 0 ||
            SystemClock.elapsedRealtime() - verifiedAt >= 1500) return
        lease.putInt(0, ++sequence)
        VarHandle.fullFence()
        ++frameNumber
        writeGeometry()
        VarHandle.fullFence()
        lease.putInt(0, ++sequence)
        wakeRenderer()
    }

    private fun wakeRenderer() {
        if (canWake) runCatching {
            val count = GalleryFramePulse.wake(lease)
            if (!signalled && count > 0) {
                signalled = true
                println("gallery-frame motion delivered to $owner")
            }
        }.onFailure { canWake=false; println("gallery-frame unavailable $it") }
    }

    private var pendingFace: GlasmioFace? = null
    private var previewBase: GlassConfig? = null
    private var previewConfig: GlassConfig? = null
    private val endPreview = Runnable {
        pendingFace = null
        redrawFace()
    }
    fun preview(time: Long, face: GlasmioFace) {
        val age = SystemClock.elapsedRealtimeNanos() - time
        if (age !in 0L..1_500_000_000L || current.activeGlasmioFace == null) return
        main.removeCallbacks(endPreview)
        main.postDelayed(endPreview,1500L-age/1_000_000L)
        if (pendingFace == face) return
        pendingFace = face
        redrawFace()
    }
    private fun redrawFace() {
        previewBase = null
        previewConfig = null
        // Never prolong a missing window, make an old snapshot clickable
        // or restart a suspended task just because a setting moved.
        if (parked || lease.getInt(0)==0 || SystemClock.elapsedRealtime()-verifiedAt >= 1500L) return
        main.removeCallbacks(motion)
        ++frameNumber
        if (coveredByViewer || inlineResize || inlineStartup) ++generation
        publish()
        if (lease.getInt(0)!=0) wakeRenderer()
    }
    private fun appearance(): GlassConfig {
        val face = pendingFace ?: return current
        if (previewBase === current) return previewConfig ?: current
        previewBase = current
        return current.withGalleryFace(face).also { previewConfig = it }
    }

    private val motion = Runnable { publish() }
    private fun armRoute(ticket: Int) {
        if (ticket == armedTicket) return
        armedTicket = ticket
        if (canWake) runCatching { GalleryFramePulse.rearm(lease,ticket) }
            .onFailure { println("gallery-footer route rearm unavailable $it") }
    }
    private fun publish() {
        val fresh = SystemClock.elapsedRealtime() - verifiedAt < 1500
        val pair = backdrop?.takeIf { fresh }
        val tools = fresh && coveredByViewer && viewerButtons.size == 5
        val starting = fresh && coveredByViewer && !tools && !parked && !behindPopup && earlyPlayer.size == 2
        val liquid = current.liquidGlassEnabled && !current.solidBarEnabled
        val video = (tools || starting) && viewerVideo && current.activeGlasmioFace != null
        val dynamic = !parked && (tools || pair != null && published != null) && liquid && current.postureEffectsEnabled
        if (dynamic != tracking) {
            tracking = dynamic
            if (dynamic) BloomTiltTracker.register(poseOwner)
            else { BloomTiltTracker.unregister(poseOwner); dynamics = LiquidMotion.State() }
        }
        if (pair == null && !tools && !(starting && video)) { lease.putInt(0, 0); if (published!=null) window.hide(); return }
        val inline = coveredByViewer || inlineResize || inlineStartup
        val ticket = if (inlineResize) generation or Int.MIN_VALUE or RESIZE_ARTWORK
            else if (inlineStartup) generation or Int.MIN_VALUE
            else if (coveredByViewer) generation or Int.MIN_VALUE or
            (if (video) VIDEO_ACTIONS else 0) or
            (if (video && tools && probingVideo) VIDEO_PROBE else 0) or
            (if (pair != null && photoReturn.toolbarSeen()) PHOTO_ACTIONS_SEEN else 0) or
            (if (checkingHome) CHECK_HOME else 0) or
            (if (tools && awaitingProof) VIEWER_PROOF else 0) else generation
        val rotation = context.display.rotation
        if (rotation != lastRotation) {
            dynamics = LiquidMotion.State()
            lastRotation = rotation
        }
        val state = if (dynamic) {
            LiquidMotion.configure(poseOwner, current.flowHorizontalStrength, current.flowVerticalStrength)
            val p = LiquidMotion.scalePose(poseOwner, PostureGlass.pose(rotation, dynamics.targetScratch))
            dynamics.advance(SystemClock.uptimeMillis(), p[0], p[1], p[2], current.liquidViscosity)
            dynamics
        } else null
        val solid = current.solidBarEnabled
        val panel=window.panel
        // The contour uses only dimensions. Moving the same panel updates
        // geometry in the lease without reallocating a Box, Pair or path.
        val width = panel.width()
        val height = panel.height()
        if (pair == null || width <= 0f || height <= 0f) {
            shapes = null
            contourWidth = Float.NaN
        } else if (width != contourWidth || height != contourHeight || current.cornerSmoothing != contourSmoothing) {
            contourWidth = width
            contourHeight = height
            contourSmoothing = current.cornerSmoothing
            shapes = runCatching {
                // Only aspect ratios travel across the bridge. Native draw
                // bounds, not these hit regions, place and size every path.
                fun normalized(w: Float, h: Float, curve: Float): FloatArray {
                    val points = BottomBarIndicatorStyle.contour(w, h, minOf(w,h) * .5f, curve)
                    return FloatArray(points.size) { i -> points[i] / if (i % 2 == 0) w else h }
                }
                normalized(width,height,current.cornerSmoothing)
            }.onFailure { it.printStackTrace() }.getOrNull()
        }
        val density = context.resources.displayMetrics.density
        // Take the same optical profile as the resting two-tab home bar.
        // Each native clip still owns the real height, G2 path and hit area.
        val extent = when {
            tools || starting -> glassHostHeightPx(density,current,slots=2).toFloat()
            else -> panel.height()
        }
        val material = appearance()
        optics.update(material,extent / density)
        // gallery::Footer; odd sequence denotes an in-progress write.
        lease.putInt(0, ++sequence)
        VarHandle.fullFence()
        lease.position(4)
        lease.putInt(owner).putLong(verifiedAt)
        fun box(b: Box?) {
            lease.putFloat(b?.left() ?: 0f).putFloat(b?.top() ?: 0f)
                .putFloat(b?.right() ?: 0f).putFloat(b?.bottom() ?: 0f)
        }
        box(pair?.tabs()); box(pair?.search())
        lease.putFloat(if (solid) 0f else material.activeGlasmioFace?.blurRadius ?: material.blurRadius)
        lease.putFloat(if (liquid) -24f * PostureGlass.REFRACTION_SCALE * current.refractionScale else 0f)
        for (value in optics.lens) lease.putFloat(value)
        lease.putFloat(if (dynamic) 1f else 0f)
        lease.putFloat(state?.pose?.get(0) ?: 0f).putFloat(state?.pose?.get(1) ?: 0f)
        lease.putFloat(state?.rippleAmplitude ?: 0f).putFloat(state?.rippleAge ?: 0f)
        lease.putFloat(state?.rippleX ?: 0f).putFloat(state?.rippleY ?: 0f)
        lease.putFloat(state?.reboundX ?: 0f).putFloat(state?.reboundY ?: 0f)
        lease.putFloat(density).putInt(0).putLong(0)
        lease.putInt(if (inline || shapes == null) 0 else generation)
        box(pair?.leftSlot()); box(pair?.rightSlot())
        writeGeometry(if (inline) ticket else frameNumber)
        // Both the photo transition and an unmeasured resize hide the
        // child. Paint the resting artwork in the two home filters only.
        if (inline && pair != null && pair.search() != null) {
            val accent = if (current.customAccentEnabled) current.customAccentColor
                else targetSpec.glassAccentColor ?: 0xFF0A84FF.toInt()
            val glyph = if (current.activeGlasmioFace != null) panel.height() * (24f / 58f)
                else 24f * density * current.iconScale
            lease.putInt(736,pair.selected()+1)
            lease.putInt(740,accent)
            lease.putFloat(744,glyph)
            lease.putFloat(748,4f*density)
            lease.putFloat(752,0f)
        }
        // Only the covered route has no slider. A negative contact encodes
        // a confirmed click; the low 23 uptime bits are exact in a float.
        // This cannot dispatch a native action or publish a touch coordinate.
        if (tools && !drawingOnly && clickSlot >= 0 && clickRoute == generation && SystemClock.uptimeMillis()-clickTime in 0L..160L) {
            lease.putFloat(112, -(clickSlot+1).toFloat())
            lease.putFloat(116, (clickTime and 0x7fffffL).toFloat())
        }
        // Glasmio calculates G2 analytically, so its legacy polygon slot
        // can hold the live profile even before player semantics arrive.
        // An album may keep reporting the tabs underneath it for its
        // whole lifetime. CHECK_HOME is a request for return evidence,
        // not confirmation that the album or viewer has gone away.
        val preparePlayback = liquid && current.activeGlasmioFace != null &&
            !parked && !inlineResize && !inlineStartup &&
            (if (checkingHome) coveredByViewer && pair?.search() != null && homeToken != null &&
                window.ownerToken(renderedWindow) === homeToken
            else tools || pair?.search() != null && (coveredByViewer || published != null))
        if (video || preparePlayback) {
            lease.position(192)
            for (value in optics.lens) lease.putFloat(value)
            for (value in optics.response) lease.putFloat(value)
            lease.putInt(optics.tint)
            // A window query can time out while a floating task moves.
            // Retain only the verified coordinate system of the same live
            // parent. No image is retained. In the parked (visual-only)
            // state the native player still has to prove its actual clip,
            // filter and texture dimensions before either surface samples.
            val source = videoViewport?.takeIf {
                videoRotation == rotation && it.left() == 0f && it.top() == 0f &&
                    (!parked || drawingOnly && homeToken != null && window.ownerToken(renderedWindow) === homeToken)
            }
            lease.putFloat(source?.width() ?: 0f)
            lease.putFloat(source?.height() ?: 0f)
            lease.putInt(if (preparePlayback && source != null) 1 else 0)
        } else if (current.activeGlasmioFace != null || shapes == null) {
            lease.putInt(252,0)
        } else shapes?.let { contours.position(0); contours.put(it) }
        lease.position(704)
        for (value in optics.response) lease.putFloat(value)
        lease.position(760)
        // Home reserves the first slot for the route deadline and flags.
        // The viewer owns all five slots exclusively.
        val home = !inline && !parked && (published != null || behindPopup)
        // A translucent system window can own focus while Gallery still
        // paints its last frame. Only the original live parent may supply
        // header anchors. A parked lease owns no menu or selection.
        val parkedHeader = parked && !inline && !tools && !starting && pair != null &&
            menuOwner?.let {
                it.window == renderedWindow && it.pid == owner && it.orientation == rotation &&
                    it.token === homeToken && window.ownerToken(renderedWindow) === it.token &&
                    it.header == headerButtons && it.pair.selected() == pair.selected() && pair.sameControls(it.pair)
            } == true
        val albumPaint = inline && !parked && !behindPopup && !tools && !starting &&
            menuOwner?.let { it.paintOnly && it.header==headerButtons &&
                it.albumMatch(owner,renderedWindow,rotation,homeToken,pair,videoViewport) &&
                window.ownerToken(renderedWindow)===it.token } == true
        val header = (home || parkedHeader || albumPaint) && liquid && pair?.search()!=null &&
            ((pair.selected()==0 && headerButtons.size==2) || headerButtons.size==1)
        val completeHeader = header && pair!=null && headerButtons.size==2-pair.selected()
        val popup=if ((home || albumPaint) && completeHeader && !behindPopup && !tools && !starting) menuOwner?.menu else null
        val selection=when {
            (!home && !albumPaint) || behindPopup || tools || starting -> 0
            popup!=null -> MENU_PROOF or (menuSequence shl 2) or popup.kind()
            completeHeader && menuOwner?.rowWait!=null ->
                if (menuOwner?.rowWait?.leavingPanel==true) 0 else MENU_PROOF or (menuSequence shl 2)
            !albumPaint && menuOwner?.menu==null -> paintProbe
            else -> 0
        }
        if ((home || parkedHeader || albumPaint) && !tools && !starting) {
            // The blocking observer reads word 836 independently of the
            // frame sequence. Never clear it transiently on a pose update.
            box(null)
            if (parkedHeader && header) lease.putInt(768,2) // only HeaderPair may use this lease
            if (albumPaint && header) lease.putInt(768,3) // single More, no tab selection probe
            // Albums has only More. Leave the filter slot empty even while
            // parked, so neither the button nor the portal invents a sibling.
            if (header && headerButtons.size==1) lease.putInt(772,2)
            box(if (header && headerButtons.size==2) headerButtons[0] else null)
            box(if (header) headerButtons.last() else null)
            lease.putLong(0L)
            box(popup?.bounds())
            lease.putInt(popup?.kind() ?: 0).putInt(selection)
        } else {
            for (i in 0..4) box(when {
                tools -> viewerButtons[i]
                starting && video && i < 2 -> earlyPlayer[i]
                else -> null
            })
        }
        // A resize has no viewer buttons or click target. Publish only the
        // display extent, so the current paint can locate the split row
        // even before Flutter exposes its first landscape semantics.
        if (inlineResize && !coveredByViewer && !tools) {
            @Suppress("DEPRECATION")
            context.display.getRealSize(resizingScreen)
            lease.putFloat(768,resizingScreen.x.toFloat())
            lease.putFloat(772,resizingScreen.y.toFloat())
        }
        // The window-centred zoom of a child album is independent of
        // the player. Write only to unoccupied home slots in this union.
        if (pair?.selected() == 1 && pair.search() != null && !tools && !starting &&
            !inlineResize && !behindPopup && window.ownerToken(renderedWindow) === homeToken &&
            homeToken != null && (home || inline)) {
            lease.putInt(772,2)
            lease.putFloat(808,window.layoutWidth.toFloat())
            lease.putFloat(812,window.layoutHeight.toFloat())
        }
        // Mutually exclusive with the five viewer buttons. An absolute
        // deadline cannot be renewed by a motion update or a repeat scan.
        if (!inline) {
            // The existing native guard expires on a fresh Gallery down.
            // This also excludes the growing task from the entry signal
            // without deferring a user's first tap on the restored grid.
            val guard = maxOf(window.returnUntil,arrivalGuardUntil)
            if (guard > verifiedAt) lease.putLong(760,guard)
            // Both tabs can shrink into a child route. Never arm cached
            // artwork underneath Search, a suspended window or a drag.
            if (home && pair?.search() != null) lease.putInt(768,1)
        }
        lease.putInt(if (tools) viewerEpoch or (if (drawingOnly) Int.MIN_VALUE else 0) else 0)
        lease.putInt(if (current.activeGlasmioFace != null) optics.tint else current.surfaceTintColor(current.systemDark))
        lease.putFloat(if (current.outlineEnabled) 2f*current.darkBarHighlightStrength else -1f)
        lease.putFloat(1f-current.highlightTransparency).putFloat(if (current.systemDark) 0f else 1f)
        lease.putInt(if (liquid) 1 else 0)
        VarHandle.fullFence()
        lease.putInt(0, ++sequence)
        armRoute(ticket)
        if (selection!=armedSelection) {
            armedSelection=selection
            if (canWake) runCatching { GalleryFramePulse.watchSelection(lease,selection) }
        }
        // The viewer has no Compose child to request another frame. Keep
        // the route ticket stable and only wake on an optical change.
        if (tools && state != null) {
            if (state.active || viewerMoving || kotlin.math.abs(viewerPoseX-state.pose[0]) +
                    kotlin.math.abs(viewerPoseY-state.pose[1]) > .001f) {
                viewerPoseX = state.pose[0]
                viewerPoseY = state.pose[1]
                wakeRenderer()
            }
            viewerMoving = state.active
        } else viewerMoving = false
        if (dynamic) main.postDelayed(motion, if (tools && !viewerMoving) 40L else 16L)
    }
}

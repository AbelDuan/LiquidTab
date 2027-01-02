package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.Point
import android.graphics.BlendMode
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import android.view.ViewTreeObserver
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executors
import io.github.offlineglass.config.GlassConfig

/** Follow MIUI background events. One GPU request in flight, no idle frame loop. */
internal class SystemUiScene(val mode: SystemUiScope.Mode) {
    /** One retained GPU input per window. Plates never retain separate historical bitmaps. */
    class Frame(val display: Int, val rotation: Int, val mode: SystemUiScope.Mode) {
        val node = RenderNode("LiquidTab-SystemUiSharedBackdrop")
        var scale = 1f
            private set
        var version = 0L
            private set
        private val pixels = Rect()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var bitmap: Bitmap? = null
        private var extra = -1f
        fun update(bitmap: Bitmap, scale: Float, extraRadius: Float) {
            this.bitmap = bitmap // The shared input owns its hardware image across display sleep.
            this.scale = scale
            setBlur(extraRadius)
            rebuild()
        }
        fun setBlur(radiusPx: Float) {
            val radius = radiusPx * scale
            if (extra != radius) {
                node.setRenderEffect(if (radius > 0f) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null)
                extra = radius
                version++
            }
        }
        fun rebuild() {
            val bitmap = bitmap ?: return
            node.setPosition(0, 0, bitmap.width, bitmap.height)
            pixels.set(0, 0, bitmap.width, bitmap.height)
            val recording = node.beginRecording()
            try { recording.drawBitmap(bitmap, null, pixels, paint) } finally { node.endRecording() }
            version++
        }
        fun ensureRecorded() {
            if (!node.hasDisplayList()) rebuild()
        }
        fun backdrop(): Bitmap? = bitmap
    }
    private class Signal(val method: Method, val hook: XC_MethodHook.Unhook)
    private val headsUp = if (mode == SystemUiScope.Mode.OVERLAY) SystemUiHeadsUpCapture() else null
    private val keyguardInput = mode == SystemUiScope.Mode.KEYGUARD || mode == SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION
    private val wakeCapture = if (keyguardInput) SystemUiKeyguardCapture() else null
    private var followDisplay = false
    private val main = if (headsUp != null || keyguardInput) Handler.createAsync(Looper.getMainLooper())
        else Handler(Looper.getMainLooper())
    private val location = IntArray(2)
    private var cropUnsupported = false
    private val clients = WeakHashMap<View, Boolean>()
    fun refreshNativeInputs(action: (View) -> Unit) {
        var active = false
        forEachVisibleClient {
            active = true
            action(it)
        }
        if (active) request()
    }

    fun forEachVisibleClient(action: (View) -> Unit) {
        if (clients.isEmpty()) return
        clients.keys.toList().forEach { if (visible(it)) action(it) }
    }
    private var producer = WeakReference<SurfaceTexture.OnFrameAvailableListener>(null)
    private var signal: Signal? = null
    private val signalQueued = java.util.concurrent.atomic.AtomicBoolean()
    private val rejectedRoots = WeakHashMap<Any, Boolean>()
    private var capture: Capture? = null
    private var frame: Frame? = null
    private var retained: Frame? = null
    private var wallpaper: Frame? = null
    private var pending = false
    private var busy = false
    private var dirty = false
    private var generation = 0
    private var retryAt = 0L
    private var nextCaptureAt = 0L
    private var reported = false
    private var wakeQueued = false
    private var committed: Runnable? = null
    private var commitObserver = WeakReference<ViewTreeObserver>(null)
    private val getRoot = View::class.java.getMethod("getViewRootImpl")
    private val listener = Class.forName("android.view.ViewRootImpl").getDeclaredField("mUpdateListener").apply {
        require(SurfaceTexture.OnFrameAvailableListener::class.java.isAssignableFrom(type)); isAccessible = true
    }

    fun debugSnapshot(directory: java.io.File, index: Int): String {
        check(io.github.offlineglass.BuildConfig.DEBUG)
        val input = frame ?: retained
        val bitmap = input?.backdrop()
        val description = "scene=$index mode=$mode current=${frame != null} generation=$generation busy=$busy pending=$pending dirty=$dirty clients=${clients.size} visible=${clients.keys.count(::visible)} version=${input?.version} scale=${input?.scale} list=${input?.node?.hasDisplayList()} bitmap=${bitmap?.width}x${bitmap?.height}"
        if (bitmap != null) worker.execute {
            runCatching {
                val pixels = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                try { java.io.File(directory, "input-$index-$mode.png").outputStream().use { pixels.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                finally { pixels.recycle() }
            }.onFailure { android.util.Log.i("LiquidTab-SystemUI", "snapshot unavailable: ${it.javaClass.simpleName}") }
        }
        return description
    }

    private fun captureEnabled(config: GlassConfig? = SystemUiGlass.config) =
        !SystemUiMaterial.liveBackdrop(mode) && SystemUiGlass.enabled(mode, config) &&
            (mode.capturesNotificationBackdrop || config?.solidBarEnabled == false)

    fun configChanged(previous: GlassConfig?, current: GlassConfig?) {
        if (!captureEnabled(previous) && !captureEnabled(current)) return
        if (captureEnabled(previous) == captureEnabled(current) &&
            (mode != SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION || previous?.lockBlurPx == current?.lockBlurPx) &&
            blurDp(mode, previous) == blurDp(mode, current) &&
            (mode != SystemUiScope.Mode.POPUP || previous?.systemUiVolumeBlurFraction == current?.systemUiVolumeBlurFraction)) return
        // The retained frame may be displayed before a new capture is available.
        // Change its filter immediately, including on a sleeping keyguard.
        if (mode == SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION && captureEnabled(current)) {
            clients.keys.firstOrNull()?.let { retained?.setBlur(blurPx(it, current)) }
        }
        if (!captureEnabled(current)) { retained = null; wallpaper = null }
        clear()
    }

    fun nativeBlurMaximumChanged() {
        if (mode.usesShadeSettings && clients.isNotEmpty()) clear()
    }

    private fun resetPacing() {
        if (keyguardInput) {
            wakeCapture?.reset()
            main.removeCallbacks(commitTimeout)
            main.removeCallbacks(settleWallpaper)
            cancelFrameCommit()
        }
        if (pending) {
            if (followDisplay) Choreographer.getInstance().removeFrameCallback(onVsync)
            else main.removeCallbacks(captureFrame)
        }
        followDisplay = false
        pending = false
        dirty = false
        nextCaptureAt = 0L
        headsUp?.reset()
    }
    private fun clear() {
        generation++
        frame = null
        resetPacing()
        if (clients.isNotEmpty()) request()
    }
    fun discardLockInput() {
        if (!keyguardInput) return
        generation++
        frame = null
        retained = null
        wallpaper = null
        resetPacing()
        retryAt = 0L
        clients.keys.toList().forEach { if (it.isAttachedToWindow) it.invalidate() }
        if (SystemUiWake.ready && captureEnabled()) {
            clients.keys.firstOrNull { it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode }?.let(::screenOn)
        }
    }
    fun lockWallpaperTransition(revealed: Boolean) {
        if (!keyguardInput || !captureEnabled()) return
        generation++
        frame = null
        resetPacing()
        if (SystemUiWake.wallpaperChanging) {
            // A display sample can already include the first dark transaction.
            // Prefer the clean, pre-scaled wallpaper until the end callback.
            if (SystemUiWake.canReuseKeyguard) redrawRetainedLock()
        } else if (SystemUiWake.ready) {
            clients.keys.firstOrNull { it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode }
                ?.let { screenOn(it, revealed) }
        }
    }

    fun lockWallpaperReady() {
        if (!keyguardInput || !captureEnabled() || !SystemUiWake.canReuseKeyguard) return
        if (wakeCapture?.acceptPreview(SystemClock.uptimeMillis()) == true) {
            generation++
            frame = null
            cancelFrameCommit()
            main.removeCallbacks(commitTimeout)
        }
        if (frame == null) redrawRetainedLock()
    }

    fun redrawRetainedLock() {
        if (!keyguardInput || !captureEnabled()) return
        clients.keys.toList().forEach {
            if (it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode) {
                val input = retainedFrame(it) ?: return@forEach
                input.ensureRecorded()
                it.invalidate()
            }
        }
    }

    fun wakeChanged(awake: Boolean) {
        generation++
        resetPacing()
        if (!awake) {
            if (keyguardInput) frame = null
            // Preserve the last visible wallpaper; never replace it with an AOD
            // or screen-off transaction that completes after the next wake.
            cancelFrameCommit()
            return
        }
        if (captureEnabled())
            clients.keys.firstOrNull { it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode }?.let(::screenOn)
    }
    fun forget(view: View) {
        if (clients.remove(view) == null) return
        if (clients.isEmpty()) {
            // MiuiShortcutController removes both children before inserting
            // the replacement pair. Only the same locked window may reuse
            // this scene. Unlock, user and wallpaper changes discard it.
            if (!keyguardInput || !captureEnabled() || !SystemUiScope.lockSessionActive()) retained = null
            clear(); signal?.hook?.unhook(); signal = null; producer.clear()
            cancelFrameCommit()
        }
    }

    private fun cancelFrameCommit() {
        committed?.let { callback -> commitObserver.get()?.takeIf { it.isAlive }?.unregisterFrameCommitCallback(callback) }
        committed = null
        commitObserver.clear()
    }
    private fun bindProducer(view: View) {
        val root = getRoot.invoke(view) ?: return
        if (rejectedRoots.containsKey(root)) return
        try {
            // Null is a transient wake-up state, not a permanently missing contract.
            val actual = listener.get(root) as? SurfaceTexture.OnFrameAvailableListener ?: return
            if (producer.get() === actual) return
            val method = actual.javaClass.getMethod("onFrameAvailable", SurfaceTexture::class.java)
            require(method.returnType == Void.TYPE)
            if (signal?.method != method) {
                signal?.hook?.unhook()
                val hook = XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (p.thisObject === producer.get() && SystemUiWake.ready && captureEnabled() &&
                            signalQueued.compareAndSet(false, true)) main.post {
                            signalQueued.set(false)
                            backgroundChanged()
                        }
                    }
                })
                signal = Signal(method, hook)
            }
            producer = WeakReference(actual)
        } catch (error: Throwable) {
            rejectedRoots[root] = true
            SystemUiGlass.diagnostic("MIUI frame contract: ${error.javaClass.simpleName}")
        }
    }
    // A missed window commit and a late wallpaper transaction are distinct.
    // Never cancel the latter on an early successful (but possibly dark) buffer.
    private val commitTimeout = Runnable {
        if (!SystemUiWake.ready || !captureEnabled() || busy || pending ||
            wakeCapture?.needsFirstInput(SystemClock.uptimeMillis()) != true) return@Runnable
        cancelFrameCommit()
        val view = clients.keys.firstOrNull(::captureClient) ?: return@Runnable
        bindProducer(view)
        request()
    }

    private val settleWallpaper = Runnable {
        if (!SystemUiWake.ready || !captureEnabled() ||
            wakeCapture?.takeSettlement(SystemClock.uptimeMillis()) != true) return@Runnable
        cancelFrameCommit()
        val view = clients.keys.firstOrNull(::captureClient) ?: return@Runnable
        // A failed transition capture must not put this one correction behind
        // the normal two-second backoff. request() coalesces any in-flight work.
        retryAt = 0L
        bindProducer(view)
        request()
    }

    private fun screenOn(view: View, revealed: Boolean = false) {
        if (wakeQueued) return
        wakeQueued = true
        val reference = WeakReference(view)
        val arm = Runnable {
            wakeQueued = false
            if (!SystemUiWake.ready || !captureEnabled() || clients.isEmpty()) return@Runnable
            val current = reference.get()?.takeIf { clients.containsKey(it) && it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode }
                ?: clients.keys.firstOrNull { it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode } ?: return@Runnable
            bindProducer(current)
            if (keyguardInput) retainedFrame(current)?.ensureRecorded() else retained?.rebuild()
            generation++; frame = null; retryAt = 0L
            wakeCapture?.begin(SystemClock.uptimeMillis(), retainedFrame(current) != null, revealed)
            val holding = wakeCapture?.holdsWallpaper() == true
            if (!holding && committed == null && current.isHardwareAccelerated) {
                val observer = current.viewTreeObserver
                if (observer.isAlive) {
                    val callback = object : Runnable {
                        override fun run() {
                            main.post commit@{
                                if (committed !== this) return@commit
                                committed = null; commitObserver.clear()
                                clients.keys.firstOrNull(::captureClient)?.let {
                                    bindProducer(it)
                                    request()
                                }
                            }
                        }
                    }
                    committed = callback; commitObserver = WeakReference(observer)
                    observer.registerFrameCommitCallback(callback)
                }
            }
            if (keyguardInput) {
                // The native nodes may still have zero animation alpha. Invalidate
                // the hosting root so the callback does not wait for a touch.
                main.removeCallbacks(commitTimeout)
                main.removeCallbacks(settleWallpaper)
                if (!holding) {
                    current.rootView.invalidate()
                    main.postDelayed(commitTimeout, SystemUiKeyguardCapture.COMMIT_TIMEOUT_MS)
                }
                main.postDelayed(settleWallpaper, SystemUiKeyguardCapture.SETTLE_MS)
            }
            clients.keys.toList().forEach {
                if (if (keyguardInput) it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode else visible(it))
                    it.invalidate()
            }
            // A display capture before the first committed lockscreen frame
            // can retain the wake transition for the entire idle period.
            request()
        }
        // Arm before the first traversal's commit instead of posting behind it.
        // The capture itself still waits for a submitted frame and a clear fade.
        if (keyguardInput && Looper.myLooper() === Looper.getMainLooper()) arm.run()
        else main.post(arm)
    }
    fun frame(view: View): Frame? {
        if (!captureEnabled()) return null
        if (!clients.containsKey(view)) {
            val first = clients.isEmpty()
            bindProducer(view)
            clients[view] = true
            if (keyguardInput && first && SystemUiWake.ready) screenOn(view)
            else backgroundChanged()
        }
        val current = frame?.takeIf { it.display == view.display?.displayId && it.rotation == view.display?.rotation }
        val cached = current ?: retainedFrame(view)
        if (cached == null && wakeCapture?.holdsWallpaper() == true) {
            // The old display/rotation no longer fits. Treat this as a cold input.
            screenOn(view)
        }
        if (current == null && wakeCapture?.holdsWallpaper() != true && visible(view)) {
            if (headsUp != null && !pending && !busy) backgroundChanged() else request()
        }
        // Keep one shared input for a short reopen/handoff gap. Individual hidden
        // plates can then release their much larger private optical layers safely.
        return cached
    }
    private fun retainedFrame(view: View): Frame? {
        if (keyguardInput) {
            val source = SystemUiKeyguardWallpaper.forView(view)
            if (source != null) {
                val input = wallpaper
                val radius = blurPx(view, SystemUiGlass.config)
                if (input != null && input.backdrop() === source.image) {
                    input.setBlur(radius)
                    return input
                }
                return Frame(view.display.displayId, source.rotation, mode).also {
                    it.update(source.image, source.scale, radius)
                    wallpaper = it
                }
            }
        }
        return retained?.takeIf { it.display == view.display?.displayId && it.rotation == view.display?.rotation }
    }

    private fun visible(view: View): Boolean = visible(view, false)

    private fun captureClient(view: View): Boolean = visible(view,
        wakeCapture?.needsFirstInput(SystemClock.uptimeMillis()) == true)

    private fun visible(view: View, firstInput: Boolean): Boolean {
        if (!view.isAttachedToWindow || view.windowVisibility != View.VISIBLE || !view.isShown) return false
        if (SystemUiScope.isIslandWindow(view)) return false
        if (SystemUiGlass.modeFor(view) != mode) return false
        // Alpha can be zero when the native frame commits, then change only on
        // RenderThread. Warm the shared input once, never drive idle captures.
        if (firstInput && SystemUiLockscreen.isShortcut(view)) return true
        val observeRt = !SystemUiMaterial.livePopup
        var node: View? = view
        repeat(32) {
            val current = node ?: return true
            val alpha = if (observeRt) SystemUiRtSampling.alpha(current) else current.alpha
            if (alpha <= .005f) return false
            node = current.parent as? View
        }
        return false
    }
    fun backgroundChanged() {
        if (clients.isEmpty() || !SystemUiWake.ready) return
        // Preserve the keyguard's pre-commit warm-up, including zero-alpha
        // shortcuts. Other hidden windows cannot consume a queued capture.
        if (!keyguardInput && !pending && !busy &&
            clients.keys.none { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }) {
            noVisibleClients()
            return
        }
        headsUp?.signal(SystemClock.uptimeMillis())
        request()
    }

    private fun noVisibleClients() {
        frame = null
        followDisplay = false
        headsUp?.reset()
    }

    private fun request() {
        if (!SystemUiWake.ready) return
        if (!captureEnabled()) return
        // Do not let a commit timeout or a producer signal overwrite a valid
        // wallpaper with the compositor's intermediate dim layer.
        if (keyguardInput && (wakeCapture?.holdsWallpaper() == true || waitingForFrameCommit())) return
        if (busy) { dirty = true; return }
        val now = SystemClock.uptimeMillis()
        if (pending || now < retryAt) return
        pending = true
        if (followDisplay) {
            Choreographer.getInstance().postFrameCallback(onVsync)
            return
        }
        // Coalesce native updates into one capture of the latest scene.
        val delay = maxOf(nextCaptureAt - now, 0L)
        main.postDelayed(captureFrame, delay)
    }

    private val captureFrame: Runnable = Runnable captureFrame@{
            pending = false
            try {
            if (!captureEnabled()) return@captureFrame
            if (!SystemUiWake.ready) return@captureFrame
            if (keyguardInput && (wakeCapture?.holdsWallpaper() == true || waitingForFrameCommit())) return@captureFrame
            val active = clients.keys.toList().filter(::captureClient)
            val view = active.firstOrNull() ?: run {
                noVisibleClients()
                return@captureFrame
            }
            val display = view.display ?: return@captureFrame
            val popup = headsUp?.takeIf { active.any(SystemUiHeadsUp::ownsBackground) }
            val roots = active.map { it.rootView }.distinct()
            val names = roots.mapNotNull { (it.layoutParams as? WindowManager.LayoutParams)?.title?.toString()?.takeIf(String::isNotBlank) }.distinct()
            if (names.isEmpty() || names.size != roots.size) return@captureFrame
            val excluded = captureExclusions(names, keyguardInput)
            val size = Point().also { display.getRealSize(it) }
            val blur = blurPx(view, SystemUiGlass.config)
            // Three blur pixels at quarter scale already cover the filtered
            // bandwidth. Keep the sharper half-scale input below that threshold.
            val scale = if (blur >= 12f) .25f else .5f
            val rotation = display.rotation
            val height = if (popup != null && !cropUnsupported && rotation == 0)
                headsUpHeight(active, size.y, blur) else size.y
            val epoch = generation
            val started = SystemClock.uptimeMillis()
            followDisplay = popup != null
            nextCaptureAt = if (followDisplay) 0L else started + MIN_CAPTURE_INTERVAL_MS
            busy = true
            worker.execute {
                val result = runCatching { (capture ?: Capture().also { capture = it })
                    .read(display.displayId, size.x, height, excluded, scale, keyguardInput) }
                main.post {
                    busy = false
                    try {
                    val current = epoch == generation && SystemUiWake.ready && captureEnabled() &&
                        (popup == null && !keyguardInput || display.rotation == rotation) &&
                        (!keyguardInput || clients.keys.any { it.isAttachedToWindow && SystemUiGlass.modeFor(it) == mode })
                    val image = result.getOrNull()
                    if (!current) image?.recycle()
                    else if (height < size.y && (image == null || image.height != (height * scale).toInt())) {
                        // Keep the last valid input if this ROM rejects or ignores sourceCrop.
                        image?.recycle()
                        cropUnsupported = true
                        dirty = true
                        SystemUiGlass.diagnostic("heads-up crop unavailable, using full display")
                    } else result.onSuccess {
                        val input = retained?.takeIf { old -> old.display == display.displayId && old.rotation == rotation }
                            ?: Frame(display.displayId, rotation, mode).also { created -> retained = created }
                        val currentBlur = blurPx(view, SystemUiGlass.config)
                        input.update(it, scale, currentBlur)
                        frame = input
                        if (!reported) { reported = true; SystemUiGlass.diagnostic("shared native scene ${it.width}x${it.height}, scope=$mode, sharedBlur=$currentBlur px, window=${names.joinToString()}") }
                        if (popup != null) {
                            // Already on the UI thread. Do not defer an extra frame.
                            forEachVisibleClient { client -> client.invalidate() }
                            if (popup.requestNextFrame(SystemClock.uptimeMillis())) dirty = true
                        } else if (keyguardInput) {
                            val wake = checkNotNull(wakeCapture)
                            clients.keys.toList().forEach { client -> if (captureClient(client)) client.invalidate() }
                            wake.delivered(started)
                        } else clients.keys.toList().filter(::visible).forEach(View::postInvalidateOnAnimation)
                    }.onFailure {
                        frame = null
                        val now = SystemClock.uptimeMillis()
                        if (wakeCapture?.retryMissingBuffer(now) == true) {
                            nextCaptureAt = now + MIN_CAPTURE_INTERVAL_MS
                            dirty = true
                        } else retryAt = now + 2000
                        SystemUiGlass.diagnostic("MIUI scene input: ${it.javaClass.simpleName}")
                        clients.keys.toList().forEach(View::invalidate)
                    }
                    if (dirty) { dirty = false; request() }
                    } catch (error: Throwable) {
                        frame = null
                        retryAt = SystemClock.uptimeMillis() + 2000
                        SystemUiGlass.diagnostic("scene completion protected: ${error.javaClass.simpleName}")
                    }
                }
            }
            } catch (error: Throwable) {
                busy = false
                retryAt = SystemClock.uptimeMillis() + 2000
                SystemUiGlass.diagnostic("scene scheduling protected: ${error.javaClass.simpleName}")
            }
    }

    private val onVsync = Choreographer.FrameCallback { captureFrame.run() }

    private fun headsUpHeight(active: List<View>, displayHeight: Int, blur: Float): Int {
        var bottom = 0
        for (view in active) {
            // A launch can travel outside its previous bounds within a frame.
            if (!SystemUiHeadsUp.ownsBackground(view) || SystemUiHeadsUp.isDragging(view)) return displayHeight
            view.getLocationOnScreen(location)
            val height = runCatching { SystemUiGlass.headsUpHeight(view) }.getOrDefault(0)
            if (height <= 0) return displayHeight
            bottom = maxOf(bottom, location[1] + height)
        }
        val density = active.first().resources.displayMetrics.density
        val config = SystemUiGlass.config ?: return displayHeight
        val displacement = 12f * density * config.systemUiShadeGlassStrength * config.refractionScale
        return SystemUiHeadsUpCapture.captureHeight(displayHeight, bottom, density, blur, displacement)
    }

    private fun waitingForFrameCommit(): Boolean {
        if (SystemUiWake.wallpaperChanging) return true
        if (committed != null && commitObserver.get()?.isAlive != true) cancelFrameCommit()
        return wakeQueued || committed != null
    }

    private class Capture {
        private val api = Class.forName("android.window.ScreenCaptureInternal")
        private val args = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs")
        private val builder = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs\$Builder")
        private val sync = Class.forName("android.window.ScreenCaptureInternal\$SynchronousScreenCaptureListener")
        private val buffer = Class.forName("android.window.ScreenCaptureInternal\$ScreenshotHardwareBuffer")
        private val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)
        private val read = wm.javaClass.getMethod("captureDisplay", Int::class.javaPrimitiveType, args,
            Class.forName("android.window.ScreenCaptureInternal\$ScreenCaptureListener"))
        private val mode = builder.getMethod("setMiCaptureMode", Int::class.javaPrimitiveType)
        private val blurMode = builder.getMethod("setCaptureMode", Int::class.javaPrimitiveType)
        private val blur = builder.getMethod("setCaptureBlurRadius", Int::class.javaPrimitiveType)
        private val blends = builder.getMethod("setCaptureBlends", ArrayList::class.java)
        private val exclude = builder.getMethod("setExcludeOrIncludeLayerNames", Array<String>::class.java)
        private val construct = builder.getConstructor()
        private val sourceCrop = builder.getMethod("setSourceCrop", Rect::class.java)
        private val frameScale = builder.getMethod("setFrameScale", Float::class.javaPrimitiveType)
        private val build = builder.getMethod("build")
        private val createListener = api.getMethod("createSyncCaptureListener")
        private val getBuffer = sync.getMethod("getBuffer")
        private val getHardware = buffer.getMethod("getHardwareBuffer")
        private val asBitmap = buffer.getMethod("asBitmap")
        private val securePolicy = builder.getMethod("setSecureContentPolicy", Int::class.javaPrimitiveType)
        private val protectedPolicy = builder.getMethod("setProtectedContentPolicy", Int::class.javaPrimitiveType)
        fun read(display: Int, width: Int, height: Int, names: Array<String>, scale: Float, keyguard: Boolean): Bitmap {
            val request = construct.newInstance()
            sourceCrop.invoke(request, Rect(0, 0, width, height))
            frameScale.invoke(request, scale)
            if (keyguard) {
                // Exact policy used by Xiaomi's ScreenshotDrawableHelper for
                // lockscreen input. Defaults can blank protected wallpaper input.
                securePolicy.invoke(request, 1)
                protectedPolicy.invoke(request, 1)
            }
            // Distinct contracts: MI mode excludes the source windows; capture
            // mode enables compositor blur. Neither setter replaces the other.
            mode.invoke(request, 1)
            blurMode.invoke(request, 1)
            // Remaining scenes blur once on the shared input node.
            blur.invoke(request, 0)
            blends.invoke(request, arrayListOf(Point(BlendMode.SRC_ATOP.ordinal, 0)))
            exclude.invoke(request, names)
            val listener = createListener.invoke(null)
            read.invoke(wm, display, build.invoke(request), listener)
            val result = getBuffer.invoke(listener) ?: error("No MIUI backdrop buffer")
            val hardware = getHardware.invoke(result) as? HardwareBuffer
            try { return asBitmap.invoke(result) as Bitmap } finally { hardware?.close() }
        }
    }
    private fun blurPx(view: View, config: GlassConfig?): Float {
        if (mode == SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION) return lockBlurPx(config, SystemUiBlur.activeMaximum)
        if (mode == SystemUiScope.Mode.POPUP) return SystemUiVolumePopup.targetPx().toFloat()
        val density = view.resources.displayMetrics.density
        val radius = blurDp(mode, config)
        return if (mode.usesShadeSettings)
            systemUiButtonBlurPx(radius, density).coerceAtMost(SystemUiBlur.activeMaximum.toFloat())
        else radius * density
    }

    companion object {
        private const val MIN_CAPTURE_INTERVAL_MS = 34L

        private fun captureExclusions(windows: List<String>, keyguard: Boolean): Array<String> =
            (windows + SystemUiScope.ISLAND_CAPTURE_EXCLUSION +
                if (keyguard) SystemUiWake.fadeLayerNames else emptyList()).distinct().toTypedArray()

        fun verifyKeyguardExclusions(): Int {
            val windows = listOf("NotificationShade")
            val lock = captureExclusions(windows, true).toList()
            val shade = captureExclusions(windows, false).toList()
            check(lock.containsAll(listOf("NotificationShade", "ScreenFadeAnim", "screenFade-container")))
            check(shade == listOf("NotificationShade", SystemUiScope.ISLAND_CAPTURE_EXCLUSION))
            val duplicate = captureExclusions(windows + "ScreenFadeAnim", true)
            check(duplicate.size == lock.size && duplicate.toSet() == lock.toSet())
            return 3
        }

        fun lockBlurPx(config: GlassConfig?, maximum: Int): Float =
            (config?.lockBlurPx ?: 0).coerceIn(0, lockBlurLimit(maximum)).toFloat()

        fun blurDp(mode: SystemUiScope.Mode, config: GlassConfig?): Float = when {
            mode == SystemUiScope.Mode.LOCKSCREEN_NOTIFICATION || mode == SystemUiScope.Mode.POPUP -> 0f // Dedicated pixel filters.
            mode.usesShadeSettings -> config?.systemUiShadeButtonBlur ?: 0f
            else -> config?.systemUiExtraBlurRadius ?: 0f
        }

        // Windows have independent blur/exclusions, while capture work stays serialized and bounded.
        private val worker = Executors.newSingleThreadExecutor { Thread(it, "LiquidTab-SystemUiScene").apply { isDaemon = true } }
    }
}

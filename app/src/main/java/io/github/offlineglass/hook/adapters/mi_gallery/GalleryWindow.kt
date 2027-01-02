package io.github.offlineglass.hook.adapters.mi_gallery

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Region
import android.os.*
import android.view.*
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Box
import io.github.offlineglass.hook.glasmio.ExternalGlassMotion
import io.github.offlineglass.hook.glassHostBottomMarginPx
import io.github.offlineglass.hook.glassHostHeightPx
import io.github.offlineglass.hook.scaleBottomBarMarginPx
import io.github.offlineglass.hook.symmetricGlassHostWidthPx
import io.github.offlineglass.hook.setBottomBarSquircle
import android.graphics.PixelFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** Android 17 requires a registered window owner. Use the installed
 * manager's own session exclusively for the root-hosted navigation view. */
internal object GalleryWindowSession {
    const val METHOD = "gallery_navigation_window"
    fun acquire(context: Context, extras: Bundle?): Bundle {
        check(Binder.getCallingUid() == 0)
        val result = Bundle()
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val api = Class.forName("android.view.WindowManagerGlobal")
                val session = HiddenApiBypass.invoke(api,null,"getWindowSession") as IInterface
                result.putBinder("session",session.asBinder())
                GalleryFacePreview.connect(context, extras)
            } finally { latch.countDown() }
        }
        check(latch.await(4,TimeUnit.SECONDS))
        return result
    }

    fun attach(bundle: Bundle) {
        val session = HiddenApiBypass.invoke(Class.forName("android.view.IWindowSession\$Stub"), null,
            "asInterface",checkNotNull(bundle.getBinder("session")))
        Class.forName("android.view.WindowManagerGlobal").getDeclaredField("sWindowSession").apply {
            isAccessible = true
            set(null,session)
        }
    }
}

internal class GalleryWindow(private val context: Context, private val action: (Int)->Unit,
                             private val geometryChanged: () -> Unit,
                             private val laidOut: () -> Unit) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val screen = Point()
    private val sizing = View(context)
    // Window coordinates used by both the native card transition and
    // the child. A portrait process can still have a landscape Display.
    val layoutWidth get() = sizing.width
    val layoutHeight get() = sizing.height
    private val region = Region()
    private val noInput = Region()
    private var inactive = false
    private var revealing = false
    private var revealEpoch = 0L
    private var motionEpoch = 0L
    private var resizeWidth = 0
    private var resizeHeight = 0
    private var repositioned = false
    private data class Placement(val width: Int, val height: Int, val density: Float,
                                 val binding: GalleryFooterBinding)
    // Four display rotations, owned by this exact child. Never cache a node.
    private val placements = arrayOfNulls<Placement>(4)
    private var photoChild = false
    var returnUntil = 0L
        private set
    private var forwarding: Slot? = null
    private var parent: IBinder? = null
    private var accessibility: Any? = null
    private var parentId = -1
    private var rejected = -1
    private var retryAfter = 0L
    private var failures = 0
    private var frame: FrameLayout? = null
    private var host: GlassHostLayout? = null
    private var adapter: GalleryNavigation? = null
    private var lastConfig: GlassConfig? = null
    private var lastLandscape: Landscape? = null

    // A wide Gallery window has two independent anchors. Keep the manager's
    // height, but recover the platter's horizontal padding from the difference
    // between the native tab hit boxes and the circular button's diameter.
    private data class Landscape(val x: Int, val y: Int, val mainWidth: Int, val actionX: Int?)

    private fun landscape(binding: GalleryFooterBinding, width: Int, height: Int, h: Int): Landscape? {
        val row = binding.tabs()
        if (h !in 1..height || row.left() < 0 || row.top() < 0 || row.width() <= h) return null
        val button = binding.search()?.takeIf {
            it.left() >= row.right() && it.right() <= width && it.top() >= 0 && it.bottom() <= height
        }
        val extra = ((button?.height() ?: row.height()) - row.height()).coerceAtLeast(0f)
        val main = (row.width()+extra).roundToInt().coerceAtMost(width)
        val x = (row.centerX()-main*.5f).roundToInt().coerceIn(0,width-main)
        val y = (row.centerY()-h*.5f).roundToInt().coerceIn(0,height-h)
        val actionX = button?.let { (it.centerX()-h*.5f).roundToInt().coerceIn(0,width-h) }
        if (actionX != null && actionX < x+main) return null
        return Landscape(x,y,main,actionX)
    }
    val panel = RectF()
    val search = RectF()
    // Optical coordinates never change the native click slots or the input region.
    val surfaceBounds = RectF()
    val lens = RectF()
    var lift = 0f
        private set
    var contact = 0f
        private set
    var pressProgress = 0f
        private set
    var lensHeight = 0f
        private set

    private fun rest() {
        surfaceBounds.set(panel.left, panel.top, panel.right, panel.bottom)
        lens.set(0f,0f,0f,0f)
        lift = 0f
        contact = 0f
        pressProgress = 0f
        lensHeight = 0f
    }

    private fun observe(root: FrameLayout) {
        val epoch = ++motionEpoch
        ExternalGlassMotion.listener = motion@{ l,t,r,b,il,itop,ir,ib,weight,proximity,press,measuredHeight ->
            if (epoch != motionEpoch || root !== frame || inactive || !root.isAttachedToWindow || !root.isShown) return@motion
            val x = panel.left
            val y = panel.top
            val margin = panel.height() * .5f
            if (!(r > l && b > t && l >= -margin && t >= -margin &&
                        r+x <= panel.right+margin && b+y <= panel.bottom+margin)) return@motion
            val active = weight > 0f && ir > il && ib > itop
            surfaceBounds.set(x+l, y+t, x+r, y+b)
            if (active) lens.set(x+il, y+itop, x+ir, y+ib) else lens.set(0f,0f,0f,0f)
            lift = if (active) weight.coerceAtMost(1f) else 0f
            contact = if (active && proximity.isFinite()) proximity.coerceIn(0f,1f) else 0f
            pressProgress = if (press.isFinite()) press else 0f
            lensHeight = if (pressProgress != 0f && measuredHeight.isFinite() && measuredHeight > 0f) measuredHeight else 0f
            geometryChanged()
        }
    }

    fun connect(automation: UiAutomation) {
        val info = checkNotNull(automation.serviceInfo)
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
        }
        val service = HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"),
            null, "getService", Context.ACCESSIBILITY_SERVICE)
        accessibility = HiddenApiBypass.invoke(
            Class.forName("android.view.accessibility.IAccessibilityManager\$Stub"), null, "asInterface", service)
    }

    // This is the IWindow token for the *same* root whose package, semantic
    // tabs and action routes passed the Gallery binding. Never attach to a
    // display token, another active app or an inferred window by coordinates.
    private fun parentToken(id: Int): IBinder? =
        (HiddenApiBypass.invoke(Class.forName("android.view.accessibility.IAccessibilityManager"),
            accessibility, "getWindowToken", id, 0) as? IBinder)?.takeIf { it.isBinderAlive }

    fun cancelRequest(index: Int) {
        adapter?.resetRequest(index)
        host?.postInvalidateOnAnimation()
    }

    // Same owner and dispatch serial checked by GalleryRootHost. Preserve
    // the velocity of the shared slider, including during a fast reversal.
    fun acceptRequest(index: Int) {
        if (inactive) return
        adapter?.let {
            it.selected=index
            it.resetRequest(index)
        }
        host?.postInvalidateOnAnimation()
    }

    // A reversal can arrive before Flutter exposes the new ACTION_CLICK.
    // Pass only a tiny point in the verified underlying slot, never the row.
    // The window and all other touch targets stay in place.
    fun openSlot(windowId: Int, x: Int, y: Int, ready: (Boolean) -> Unit): (() -> Unit)? {
        val root = frame ?: return null
        val token = ownerToken(windowId) ?: return null
        if (inactive || root.alpha == 0f || !root.isAttachedToWindow || !root.isShown ||
            !root.isHardwareAccelerated || !root.viewTreeObserver.isAlive) return null
        val surface = root.rootSurfaceControl ?: return null
        forwarding?.close()
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        val left = x - location[0]
        val top = y - location[1]
        val pass = Region(region)
        pass.op(left-1, top-1, left+2, top+2, Region.Op.DIFFERENCE)
        val slot = Slot(root,token,windowId,location,ready)
        forwarding = slot
        try {
            surface.setTouchableRegion(pass)
            slot.awaitFrame()
        } catch (_: RuntimeException) {
            slot.abort()
            return null
        }
        return slot::close
    }

    // A new reversal, modal, rotation or child replacement revokes the
    // previous aperture. Delayed callbacks can only close their own slot.
    private inner class Slot(val root: FrameLayout, val token: IBinder, val id: Int,
                             val origin: IntArray, val ready: (Boolean) -> Unit) {
        private val observer = root.viewTreeObserver
        private val surface = root.rootSurfaceControl
        private val started = SystemClock.uptimeMillis()
        private val timeout = Runnable { close() }
        private var notified = false
        private val committed = Runnable {
            // A submitted render buffer can precede the input region becoming
            // effective. Recheck the same child on the next display tick.
            if (forwarding === this && !notified) root.postOnAnimation { confirm() }
        }
        private fun confirm() {
            if (forwarding !== this || notified) return
            val current = IntArray(2)
            root.getLocationOnScreen(current)
            if (frame !== root || inactive || ownerToken(id) !== token || !root.isAttachedToWindow ||
                !root.isShown || root.alpha == 0f || surface == null || root.rootSurfaceControl !== surface ||
                !origin.contentEquals(current) || SystemClock.uptimeMillis()-started >= 120L) {
                close()
                return
            }
            // Bound the time the region can stay open even if the worker
            // stalls or its action is superseded after this acknowledgement.
            root.removeCallbacks(timeout)
            if (!root.postDelayed(timeout,250L-(SystemClock.uptimeMillis()-started))) {
                close()
                return
            }
            notified = true
            ready(true)
        }
        fun awaitFrame() {
            observer.registerFrameCommitCallback(committed)
            check(root.postDelayed(timeout,120L))
            root.invalidate()
        }
        fun abort() = finish(false)
        fun close() = finish(true)
        private fun finish(signal: Boolean) {
            if (forwarding !== this) return
            forwarding = null
            root.removeCallbacks(timeout)
            if (!notified && observer.isAlive) observer.unregisterFrameCommitCallback(committed)
            if (frame === root && root.isAttachedToWindow && !inactive && parent === token) {
                try {
                    root.rootSurfaceControl?.setTouchableRegion(if (root.alpha == 0f || !token.isBinderAlive) noInput else region)
                } catch (failure: RuntimeException) {
                    println("gallery-navigation slot restore failed ${failure.javaClass.simpleName}")
                }
            }
            if (signal && !notified) ready(false)
        }
    }

    fun holdMenu(coveredAlbum: Boolean = false): Boolean {
        val root = frame ?: return false
        if (coveredAlbum) return photoChild && inactive && !repositioned && root.alpha==0f &&
            root.isAttachedToWindow && parent?.isBinderAlive==true
        if (photoChild || repositioned || root.alpha == 0f || !root.isShown) return false
        val cancel = !inactive
        if (!suspendInput()) return false
        if (cancel) {
            // The modal may have appeared during a drag. End the existing
            // child stream without sending a tap or touching Gallery itself.
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,0f,0f,0)
            try { root.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        return true
    }

    // During recents the app SurfaceControl is still being transformed.
    // Let its child travel with it, without keeping a single touch target.
    // Never create a window here or transfer it to a different owner.
    fun suspendInput(): Boolean {
        val root = frame ?: return false
        if (!root.isAttachedToWindow || parent?.isBinderAlive != true) return false
        if (!inactive) {
            val surface = root.rootSurfaceControl ?: return false
            surface.setTouchableRegion(noInput)
            ++revealEpoch
            revealing = false
            inactive = true
            forwarding?.close()
            adapter?.resetRequest()
            root.cancelPendingInputEvents()
            ExternalGlassMotion.listener = null
            rest()
        }
        return true
    }

    // The same parent survives rotation. No input or artwork may travel
    // from the previous display coordinates into the resized child.
    private fun beginResize(): Boolean {
        if (photoChild || !suspendInput()) return false
        frame?.alpha = 0f
        adapter?.resetRequest()
        returnUntil = 0L
        repositioned = true
        return true
    }

    @Suppress("DEPRECATION")
    fun stageRotation(id: Int, token: IBinder, selected: Int,
                      observed: GalleryFooterBinding? = null): GalleryFooterBinding? {
        if (ownerToken(id) !== token || !beginResize() || !stillOwnedBy(id,token)) return null
        context.display.getRealSize(screen)
        val pair = observed ?: placements.getOrNull(context.display.rotation)?.takeIf {
            it.width == screen.x && it.height == screen.y &&
                it.density == sizing.resources.displayMetrics.density
        }?.binding?.withSelection(selected) ?: return null
        if (pair.search() == null || !pair.fitsRotation(screen.x,screen.y)) return null
        // A remembered drawing can prime the filters, never the input path.
        bind(pair,lastConfig ?: return null,id)
        if (ownerToken(id) !== token || !beginResize()) return null
        return pair
    }

    // Keep the existing, already laid out child under its parent window.
    // Changing alpha never hands touch ownership to this child.
    fun coverPhoto(): Boolean {
        returnUntil = 0L
        if (!suspendInput()) return false
        photoChild = true
        ++revealEpoch
        frame?.alpha = 0f
        return true
    }

    fun preparing(id: Int) = frame != null && parentId == id && parent?.isBinderAlive == true
    // Committed optical changes do not affect layout or window ownership.
    // Keep the same child (including its suspended input region).
    fun commitFace(id: Int, config: GlassConfig) {
        val previous = lastConfig ?: return
        if (!preparing(id) || previous == config || previous.withGalleryFace(config.glasmioFace) != config) return
        val view = host ?: return
        view.syncAdapterConfig(config)
        lastConfig = config
    }
    fun resizing(id: Int) = preparing(id) && repositioned && inactive
    fun ownerToken(id: Int): IBinder? = parent?.takeIf { preparing(id) }
    // A system overlay can temporarily remove Gallery from the accessibility
    // window list. An existing child is still owned by its original binder.
    // This permits drawing only, never attachment, reveal or input.
    fun retain(id: Int, original: IBinder?, observed: IBinder?, photo: Boolean): Boolean {
        if (original == null || ownerToken(id) !== original ||
            (observed != null && observed !== original)) return false
        return if (photo) coverPhoto() else suspendInput()
    }
    fun viewerToken(id: Int): IBinder? = runCatching { parentToken(id) }.getOrNull()
    fun stillOwnedBy(id: Int, token: IBinder): Boolean =
        token.isBinderAlive && runCatching { parentToken(id) === token }.getOrDefault(false)

    // Only an already laid out child that was hidden for this photo can
    // reappear with the confirmed native pair. A reattachment under the
    // very same binder is still a new child and needs the normal warmup.
    fun confirmReturn(original: IBinder?, firstPairAt: Long): Boolean {
        val root = frame ?: return false
        if (firstPairAt < 0L || !photoChild || inactive || original == null || parent !== original ||
            !original.isBinderAlive || !root.isAttachedToWindow || !root.isShown || root.width <= 0) return false
        returnUntil = firstPairAt + 280L
        return true
    }

    private fun show(root: FrameLayout) {
        revealing = false
        repositioned = false
        photoChild = false
        if (!inactive && root.isAttachedToWindow && parent?.isBinderAlive == true) {
            root.alpha = 1f
            root.rootSurfaceControl?.setTouchableRegion(region)
            println("gallery-navigation t=${SystemClock.elapsedRealtime()} visible window=$parentId")
        }
    }

    // The first layer underneath a freshly attached child may still be the
    // grid cached during photo viewing. Keep drawing and input together and
    // give the requested native redraw a traversal before exposing either.
    fun reveal(confirmed: Boolean = false, fromStartup: Boolean = false) {
        val root = frame ?: return
        if (root.alpha != 0f || inactive) return
        // A slow semantic scan may outlast the outgoing toolbar. Reveal
        // immediately on dual confirmation without starting a second guard.
        if (repositioned || confirmed && photoChild) {
            ++revealEpoch
            show(root)
            return
        }
        if (revealing) return
        revealing = true
        val epoch = ++revealEpoch
        root.postOnAnimation {
            if (frame !== root || epoch != revealEpoch) return@postOnAnimation
            if (fromStartup) show(root) else root.postOnAnimation {
                if (frame === root && epoch == revealEpoch) show(root)
            }
        }
    }

    private fun release() {
        placements.fill(null)
        repositioned = false
        resizeWidth = 0
        resizeHeight = 0
        photoChild = false
        returnUntil = 0L
        ++revealEpoch
        forwarding?.close()
        inactive = false
        revealing = false
        parent = null
        frame = null
        ExternalGlassMotion.listener = null
        rest()
        parentId = -1
        lastConfig = null
        lastLandscape = null
        adapter?.resetRequest()
        adapter = null
        host = null
        region.setEmpty()
    }

    fun hide() {
        rejected = -1
        failures = 0
        val root = frame ?: return
        release()
        runCatching {
            root.visibility = View.INVISIBLE
            manager.removeViewImmediate(root)
        }.onFailure { println("gallery-navigation panel detached $it") }
    }

    fun prepare(binding: GalleryFooterBinding, config: GlassConfig, windowId: Int, bounds: Box? = null) {
        if (windowId >= 0 && !preparing(windowId)) bind(binding,config,windowId,bounds)
    }

    fun startupToken(id: Int): IBinder? = ownerToken(id)?.takeIf {
        !photoChild && !inactive && frame?.alpha == 0f && stillOwnedBy(id,it)
    }

    fun holdStartup(id: Int): Boolean {
        if (startupToken(id) == null) return false
        if (revealing) {
            ++revealEpoch
            revealing = false
        }
        return true
    }

    fun bind(binding: GalleryFooterBinding, config: GlassConfig, windowId: Int, bounds: Box? = null): Boolean {
        if (windowId < 0) { hide(); return false }
        if (rejected == windowId && SystemClock.uptimeMillis() < retryAfter) return false
        val priorFailures = if (rejected == windowId) failures else 0
        return try {
            bindChild(binding, config, windowId, bounds)
        } catch (error: Throwable) {
            hide()
            rejected = windowId
            failures = (priorFailures + 1).coerceAtMost(4)
            retryAfter = SystemClock.uptimeMillis() + (250L shl priorFailures)
            println("gallery-navigation window=$windowId unavailable $error")
            error.printStackTrace()
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun bindChild(binding: GalleryFooterBinding, config: GlassConfig, windowId: Int, bounds: Box?): Boolean {
        context.display.getRealSize(screen)
        val corrected = binding.transposedDisplay(screen.x,screen.y,bounds)
        val width = if (corrected) screen.y else screen.x
        val height = if (corrected) screen.x else screen.y
        if (width <= 0 || height <= 0 || binding.tabs().right() > width || binding.tabs().bottom() > height ||
            binding.search()?.let { it.right() > width || it.bottom() > height } == true) {
            hide()
            return false
        }
        val d = sizing.resources.displayMetrics.density
        val h = glassHostHeightPx(d,config,slots=2)
        val wide = if (width > height) landscape(binding,width,height,h) ?: run {
            hide()
            return false
        } else null
        if (parentId != windowId || parent?.isBinderAlive != true || lastConfig != config ||
            sizing.width != width || sizing.height != height || lastLandscape != wide || host == null) {
            // Missing during the first frames of a task transition is not
            // an addView failure. Retry on the next live window scan.
            val owner = viewerToken(windowId)
            if (owner == null) {
                if (parentId != windowId || parent?.isBinderAlive != true) hide()
                return false
            }
            val reuse = frame?.takeIf {
                parentId == windowId && parent === owner && lastConfig == config &&
                    host != null && adapter != null && beginResize()
            }
            if (reuse == null) hide()
            // Use screen dimensions for the shared geometry, but allocate a
            // compact child panel with enough room for the optical overshoot.
            sizing.layout(0,0,width,height)
            val w = if (wide != null) wide.actionX?.let { it+h-wide.x } ?: wide.mainWidth
                else minOf(symmetricGlassHostWidthPx(sizing,d,config,2)+h+(12*d).roundToInt(),width-(24*d).roundToInt())
            val x = wide?.x ?: (width-w)/2
            val y = wide?.y ?: (height-h-scaleBottomBarMarginPx(
                glassHostBottomMarginPx(sizing,config),config.bottomBarMarginPercent))
            val gap = height-y-h
            val next = (adapter ?: GalleryNavigation(action)).also {
                it.selected = binding.selected()
                it.dark = config.systemDark
                it.anchoredMainWidth = wide?.mainWidth
            }
            val layout = checkNotNull(next.barLayout(config,w,h,d,2))
            panel.set(x.toFloat(),y.toFloat(),x+layout.mainWidth,(y+h).toFloat())
            rest()
            if (layout.actionSize > 0f) search.set(x+layout.actionLeft,panel.top,(x+w).toFloat(),panel.bottom)
            else search.set(0f,0f,0f,0f)
            val padX = minOf(x, width-x-w, (32*d).roundToInt())
            val padY = minOf(y, gap, (32*d).roundToInt())
            val sw = w + padX*2
            val sh = h + padY*2
            val path = Path().apply {
                setBottomBarSquircle(panel,panel.height()/2,config.cornerSmoothing)
                if (layout.actionSize > 0f) addOval(search,Path.Direction.CW)
                offset((padX-x).toFloat(), (padY-y).toFloat())
            }
            region.setPath(path, Region(0,0,sw,sh))
            check(!region.isEmpty)
            val root = reuse ?: FrameLayout(context).apply {
                alpha = 0f
                clipChildren = false
                clipToPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val view = host ?: GlassHostLayout(context,config,2,adapterOverride=next,primaryNavigationHost=true,
                managesWindowNavigationInsets=false,externalNavigationConfig=true).apply {
                compositorBlurBehind = true
                clipChildren = false
                clipToPadding = false
                stateListAnimator = null
                elevation = 0f
                translationZ = 0f
            }
            view.snapToNavigationIndex(binding.selected())
            val placement = FrameLayout.LayoutParams(w,h,Gravity.TOP or Gravity.LEFT).apply {
                leftMargin=padX; topMargin=padY
            }
            if (reuse != null) view.layoutParams = placement else root.addView(view,placement)
            if (reuse == null) root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.rootSurfaceControl?.setTouchableRegion(noInput)
                }
                override fun onViewDetachedFromWindow(v: View) {
                    if (v === frame) { release(); laidOut() }
                }
            })
            if (reuse == null) root.addOnLayoutChangeListener { _, l,t,r,b, oldL,oldT,oldR,oldB ->
                if (frame === root && (l!=oldL || t!=oldT || r!=oldR || b!=oldB)) forwarding?.close()
                if (frame === root && r > l && b > t && (r-l != oldR-oldL || b-t != oldB-oldT)) laidOut()
            }
            val params = WindowManager.LayoutParams(sw,sh,WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT).apply {
                token = owner
                packageName = "io.github.offlineglass"
                title = "LiquidTab Gallery navigation"
                gravity = Gravity.LEFT or Gravity.TOP
                this.x = x - padX
                this.y = y - padY
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
            if (reuse != null) {
                resizeWidth = sw
                resizeHeight = sh
                manager.updateViewLayout(root,params)
            } else manager.addView(root,params)
            frame = root
            if (reuse == null) observe(root)
            parent = owner
            host = view
            adapter = next
            lastConfig = config
            lastLandscape = wide
            parentId = windowId
            println("gallery-navigation t=${SystemClock.elapsedRealtime()} attached window=$windowId panel=$panel search=$search gap=$gap reused=${reuse!=null} corrected=$corrected")
        }
        val root = frame ?: return false
        if (!root.isAttachedToWindow || root.width <= 0 || !root.isShown) return false
        if (resizeWidth != 0 && (root.width != resizeWidth || root.height != resizeHeight)) return false
        resizeWidth = 0
        resizeHeight = 0
        val resumed = inactive
        if (inactive) {
            val surface = root.rootSurfaceControl ?: return false
            surface.setTouchableRegion(if (root.alpha == 0f) noInput else region)
            inactive = false
            observe(root)
        }
        val state = checkNotNull(adapter)
        val view = checkNotNull(host)
        // A cancelled drag can leave the shared spring at a different
        // index even when the semantic selection itself did not change.
        if (resumed || state.selected != binding.selected()) {
            state.selected = binding.selected()
            if (resumed || root.alpha == 0f) view.snapToNavigationIndex(binding.selected())
            view.postInvalidateOnAnimation()
        }
        if (!corrected && binding.search() != null && binding.fitsRotation(width,height)) {
            val orientation = context.display.rotation
            if (orientation in placements.indices && placements[orientation]?.binding != binding)
                placements[orientation] = Placement(width,height,d,binding)
        }
        return true
    }
}

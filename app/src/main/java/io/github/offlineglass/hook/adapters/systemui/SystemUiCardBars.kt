package io.github.offlineglass.hook.adapters.systemui

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/** Renders temporary copies inside the app task leash, inheriting its native transform. */
internal object SystemUiCardBars {
    private val main = Handler(Looper.getMainLooper())
    private var statusBar = WeakReference<View>(null)
    private val statusNames = arrayOf("clock", "notification_icon_area", "system_icon_area", "privacy_area", "battery_indicator")
    private var statusIds: IntArray? = null
    private var current: Flight? = null
    private val pending = ConcurrentHashMap.newKeySet<IBinder>()
    private var shellLayers: ShellLayers? = null
    @Volatile private var enabled = false
    private var observe: ((Boolean) -> Unit)? = null
    private val releaseBuffers = Runnable { if (current == null) shellLayers?.clear() }
    private var frames = 0
    private var diagnostic = "unavailable"
    @Volatile var canAnimate = false
        private set
    private var renderingHandle = false
    private var renderHandle: (() -> View?)? = null
    private var readPill: ((View) -> Pill?)? = null
    private var drawHandle: ((View, Canvas) -> Unit)? = null
    private var missingHandle = 0
    private var openingLayers = 0
    private var refreshHint: (() -> Unit)? = null
    private var showExitHint: (() -> Boolean)? = null

    val drawingHandle get() = renderingHandle
    val ownsHandle get() = current?.ownsHint == true
    fun dump() = "card bars: $diagnostic flights=$frames hint=$ownsHandle status=${current?.icons != null} openingLayers=$openingLayers missingHandle=$missingHandle hintReuses=${shellLayers?.hintReuses ?: 0}"

    fun configure(value: Boolean) {
        if (enabled == value) return
        enabled = value
        observe?.invoke(value)
        if (!value) {
            pending.clear()
            finish()
            main.removeCallbacks(releaseBuffers)
            shellLayers?.clear()
        }
    }

    fun install(loader: ClassLoader, handle: () -> View?, pill: (View) -> Pill?, draw: (View, Canvas) -> Unit,
        refresh: () -> Unit, showExit: () -> Boolean) {
        renderHandle = handle
        readPill = pill
        drawHandle = draw
        refreshHint = refresh
        showExitHint = showExit
        val status = Class.forName("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView", false, loader)
        XposedBridge.hookAllConstructors(status, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val view = p.thisObject as View
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        statusBar = WeakReference(v)
                        statusIds = null
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        if (statusBar.get() === v) statusBar.clear()
                    }
                })
            }
        })
        val transitions = Class.forName("com.android.wm.shell.transition.Transitions", false, loader)
        val register = transitions.methods.single {
            it.name == "registerObserver" && it.parameterTypes.singleOrNull()?.isInterface == true
        }
        val observer = register.parameterTypes.single()
        val unregister = transitions.getMethod("unregisterObserver", observer)
        val executor = transitions.getMethod("getMainExecutor")
        require(Executor::class.java.isAssignableFrom(executor.returnType))
        val tx = SurfaceControl.Transaction::class.java
        SystemUiMemberContract.unique(observer, "onTransitionReady", Void.TYPE, IBinder::class.java,
            Class.forName("android.window.TransitionInfo"), tx, tx)
        val recentsType = transitions.getField("TRANSIT_START_RECENTS_TRANSITION").getInt(null)
        val api = ShellLayers()
        shellLayers = api
        val callback = Proxy.newProxyInstance(observer.classLoader, arrayOf(observer)) { self, method, args ->
            when (method.name) {
                "onTransitionReady" -> if (enabled && args != null) {
                    val token = args[0] as IBinder
                    val info = args[1]
                    if (Looper.myLooper() == main.looper) {
                        runCatching { ready(api, token, info, recentsType, args[2] as? SurfaceControl.Transaction) }
                            .onFailure { diagnostic = "transition: " + (it.cause ?: it) }
                    } else if (pending.add(token)) {
                        main.post {
                            // A merge/finish may precede main-thread dispatch.
                            // Do not allocate buffers for an obsolete task leash.
                            if (!pending.remove(token)) return@post
                            runCatching { ready(api, token, info, recentsType, null) }
                                .onFailure { diagnostic = "transition: " + (it.cause ?: it) }
                        }
                    }
                }
                "onTransitionFinished", "onTransitionMerged" -> if (enabled) {
                    val token = args?.get(0) as? IBinder
                    // On the UI thread a non-owner cannot become the current
                    // flight before this callback returns. Other Shell threads
                    // can race ready(), so preserve their queued ordering.
                    if (token != null && !pending.remove(token) &&
                        (Looper.myLooper() !== main.looper || current?.token == token)) {
                        main.post { if (current?.token == token) finish() }
                    }
                }
                "hashCode" -> return@newProxyInstance System.identityHashCode(self)
                "equals" -> return@newProxyInstance self === args?.get(0)
                "toString" -> return@newProxyInstance "LiquidTab card bar observer"
            }
            null
        }
        XposedBridge.hookAllConstructors(transitions, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable()) return
                val host = p.thisObject
                val shell = executor.invoke(host) as? Executor ?: return
                // The observer list belongs to Shell, which can run on its own thread.
                main.post {
                    observe?.invoke(false)
                    var subscribed = false
                    observe = { subscribe ->
                        runCatching {
                            shell.execute {
                                if (subscribed != subscribe) runCatching {
                                    (if (subscribe) register else unregister).invoke(host, callback)
                                    subscribed = subscribe
                                    canAnimate = subscribe
                                    diagnostic = if (subscribe) "observer registered" else "idle"
                                }.onFailure { diagnostic = "observer: ${it.cause ?: it}" }
                            }
                        }.onFailure { diagnostic = "shell executor: $it" }
                    }
                    if (enabled) observe?.invoke(true)
                }
            }
        })
    }

    private fun ready(api: ShellLayers, token: IBinder, info: Any, recentsType: Int, startTransaction: SurfaceControl.Transaction?) {
        if (!enabled) return
        var toHome = api.type.invoke(info) == recentsType
        var closing: Any? = null
        var opening: Any? = null
        for (change in api.changes.invoke(info) as List<*>) {
            if (change == null) continue
            val task = api.task.invoke(change) as? ActivityManager.RunningTaskInfo ?: continue
            if (api.display.getInt(task) != 0) continue
            val mode = api.mode.invoke(change) as Int
            val entering = mode == 1 || mode == 3
            when (api.activity.invoke(task) as Int) {
                1 -> if (entering && opening == null) opening = change
                     else if ((mode == 2 || mode == 4) && closing == null) closing = change
                2, 3 -> if (entering) toHome = true
            }
            if (toHome && closing != null) break
        }
        val leaving = closing != null && toHome
        val selected = (if (leaving) closing else opening) ?: return
        val leash = api.leash.invoke(selected) as? SurfaceControl ?: return
        if (!leash.isValid) return
        val bounds = (if (leaving) api.startBounds else api.endBounds).invoke(selected) as Rect
        if (bounds.isEmpty) return

        // Capture before releasing a previous flight, which can reveal the app hint.
        val includeHint = !leaving || showExitHint?.invoke() != false
        finish(replacing = true)
        main.removeCallbacks(releaseBuffers)
        val flight = Flight(token, api)
        current = flight
        try {
            val handle = if (includeHint) renderHandle?.invoke() else null
            val hint = if (handle != null) {
                renderingHandle = true
                try {
                    snapshot(api, handle, bounds, "gesture hint", listOf(handle))
                } finally {
                    renderingHandle = false
                }
            } else null
            if (includeHint && handle == null) missingHandle++
            if (!leaving && hint != null) openingLayers++
            var status: Snapshot? = null
            if (leaving) {
                val root = statusBar.get()
                if (root != null && root.isShown) {
                    val ids = statusIds ?: IntArray(statusNames.size) {
                        root.resources.getIdentifier(statusNames[it], "id", root.context.packageName)
                    }.also { statusIds = it }
                    val icons = ArrayList<View>(ids.size)
                    for (id in ids) if (id != 0) root.findViewById<View>(id)?.takeIf { it.isShown }?.let(icons::add)
                    status = snapshot(api, root, bounds, "status icons", icons)
                }
            }
            if (hint == null && status == null) {
                finish()
                return
            }
            flight.hint = hint?.layer
            flight.icons = status?.layer
            api.show(leash, hint, status, startTransaction)
            flight.ownsHint = flight.hint != null
            frames++
            refreshHint?.invoke()
            flight.fade = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (leaving) 260L else 130L
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { frame ->
                    // onAnimationEnd removes both layers in the same frame.
                    if (leaving && frame.animatedFraction >= 1f) return@addUpdateListener
                    val elapsed = frame.currentPlayTime
                    val exitAlpha = (1f - (elapsed - 105L) / 155f).coerceIn(0f, 1f)
                    val hintAlpha = if (leaving) {
                        (elapsed / 80f).coerceAtMost(1f) * exitAlpha
                    } else {
                        frame.animatedFraction
                    }
                    if (current === flight) runCatching { flight.updateAlpha(hintAlpha, exitAlpha) }
                        .onFailure { diagnostic = "transition alpha: $it"; finish() }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (current !== flight) return
                        if (leaving) flight.removeLayers()
                    }
                })
                start()
            }
            if (current === flight) main.postDelayed(flight.timeout, 2500L)
        } catch (error: Throwable) {
            finish()
            throw error
        }
    }

    private class Snapshot(val layer: SurfaceControl, val x: Int, val y: Int)

    class Pill(val bounds: RectF, val radius: Float = Float.NaN, val paint: Paint? = null)

    // The standard handle draws one filled round rect. Freeze its actual inputs,
    // including the translation into the cropped buffer. Never retain the View or Paint.
    private class PillPixels(view: View, bounds: RectF, private val radius: Float, paint: Paint,
        private val dx: Int, private val dy: Int) {
        private val owner = WeakReference(view)
        private val rect = RectF(bounds)
        private val color = paint.colorLong
        private val alpha = paint.alpha
        private val flags = paint.flags

        fun matches(last: PillPixels?): Boolean = last != null && owner.get() === last.owner.get() &&
            dx == last.dx && dy == last.dy && rect == last.rect && radius == last.radius &&
            color == last.color && alpha == last.alpha && flags == last.flags
    }

    @Suppress("DEPRECATION")
    private fun pixels(view: View, pill: Pill, dx: Int, dy: Int): PillPixels? {
        val paint = pill.paint ?: return null
        val rect = pill.bounds
        if (rect.isEmpty || !rect.left.isFinite() || !rect.top.isFinite() || !rect.right.isFinite() ||
            !rect.bottom.isFinite() || !pill.radius.isFinite() || pill.radius <= 0f ||
            view.isPressed || view.animation?.hasEnded() == false ||
            paint.javaClass != Paint::class.java || paint.style != Paint.Style.FILL || paint.shader != null ||
            paint.colorFilter != null || paint.maskFilter != null || paint.pathEffect != null ||
            paint.xfermode != null || paint.shadowLayerRadius != 0f) return null
        return PillPixels(view, rect, pill.radius, paint, dx, dy)
    }

    // Both snapshots are submitted synchronously on main. Only geometry is pooled,
    // never Views, pixels or Paint. A reentrant draw gets its own scratch space.
    private class SnapshotGeometry {
        val location = IntArray(statusNames.size * 2)
        val frame = Rect()
        val point = IntArray(2)
    }
    private var spareGeometry: SnapshotGeometry? = null

    private fun snapshot(
        api: ShellLayers, anchor: View, bounds: Rect, name: String, parts: List<View>,
    ): Snapshot? {
        if (anchor.width <= 0 || anchor.height <= 0 || parts.isEmpty()) return null
        val work = spareGeometry ?: SnapshotGeometry()
        spareGeometry = null
        return try {
            recordSnapshot(api, anchor, bounds, name, parts, work)
        } finally {
            spareGeometry = work
        }
    }

    private fun recordSnapshot(
        api: ShellLayers, anchor: View, bounds: Rect, name: String, parts: List<View>, work: SnapshotGeometry,
    ): Snapshot? {
        val location = work.location
        val frame = work.frame
        frame.setEmpty()
        val point = work.point
        for (i in parts.indices) {
            val part = parts[i]
            if (part.width <= 0 || part.height <= 0) continue
            part.getLocationOnScreen(point)
            location[2 * i] = point[0]
            location[2 * i + 1] = point[1]
            frame.union(point[0], point[1], point[0] + part.width, point[1] + part.height)
        }
        // NavigationHandle can span the entire display. Only its antialiased
        // pill needs a buffer. The rotated quick-switch handle has its own geometry.
        val pill = if (name == "gesture hint") readPill?.invoke(anchor) else null
        if (pill != null) cropPill(frame, pill.bounds)
        if (frame.isEmpty || !frame.intersect(bounds)) return null
        val key = if (pill == null) null else pixels(anchor, pill, location[0] - frame.left, location[1] - frame.top)
        val layer = api.create(name, frame.width(), frame.height(), key) { canvas ->
            for (i in parts.indices) {
                val part = parts[i]
                if (part.width <= 0 || part.height <= 0) continue
                val alpha = if (name == "gesture hint") 255 else (part.alpha * 255).toInt().coerceIn(0, 255)
                if (alpha == 0) continue
                val save = canvas.save()
                canvas.translate((location[2 * i] - frame.left).toFloat(), (location[2 * i + 1] - frame.top).toFloat())
                if (alpha < 255) {
                    canvas.saveLayerAlpha(0f, 0f, part.width.toFloat(), part.height.toFloat(), alpha)
                }
                if (name == "gesture hint") drawHandle?.invoke(part, canvas) else part.draw(canvas)
                canvas.restoreToCount(save)
            }
        }
        return Snapshot(layer, frame.left - bounds.left, frame.top - bounds.top)
    }

    internal fun cropPill(frame: Rect, pill: RectF) {
        if (pill.isEmpty || !pill.left.isFinite() || !pill.top.isFinite() ||
            !pill.right.isFinite() || !pill.bottom.isFinite()) return
        frame.intersect(frame.left + kotlin.math.floor(pill.left).toInt() - 2,
            frame.top + kotlin.math.floor(pill.top).toInt() - 2,
            frame.left + kotlin.math.ceil(pill.right).toInt() + 2,
            frame.top + kotlin.math.ceil(pill.bottom).toInt() + 2)
    }

    private fun finish(replacing: Boolean = false) {
        val flight = current ?: return
        current = null
        main.removeCallbacks(flight.timeout)
        flight.fade?.cancel()
        flight.removeLayers()
        if (replacing) return // Next flight owns the handoff; no intermediate native reveal.
        // Keep cropped buffers for adjoining transitions, not the whole SystemUI lifetime.
        if (enabled) main.postDelayed(releaseBuffers, 3500L)
        refreshHint?.invoke()
    }

    private class Flight(val token: IBinder, val api: ShellLayers) {
        var hint: SurfaceControl? = null
        var icons: SurfaceControl? = null
        var fade: ValueAnimator? = null
        var ownsHint = false
        private var lastHintAlpha = 0f
        private var lastIconAlpha = 1f

        fun updateAlpha(hintAlpha: Float, iconAlpha: Float) {
            val changedHint = hint?.takeIf { hintAlpha != lastHintAlpha }
            val changedIcons = icons?.takeIf { iconAlpha != lastIconAlpha }
            if (changedHint == null && changedIcons == null) return
            api.updateAlpha(changedHint, hintAlpha, changedIcons, iconAlpha)
            lastHintAlpha = hintAlpha
            lastIconAlpha = iconAlpha
        }

        fun removeLayers() {
            if (hint != null || icons != null) runCatching { api.remove(hint, icons) }
            hint = null
            icons = null
        }
        val timeout = Runnable { if (current === this) finish() }
    }

    private class ShellLayers {
        private val info = Class.forName("android.window.TransitionInfo")
        private val change = Class.forName("android.window.TransitionInfo\$Change")
        private val taskInfo = ActivityManager.RunningTaskInfo::class.java
        val changes = info.getMethod("getChanges")
        val type = info.getMethod("getType")
        val task = change.getMethod("getTaskInfo")
        val mode = change.getMethod("getMode")
        val leash = change.getMethod("getLeash")
        val startBounds = change.getMethod("getStartAbsBounds")
        val endBounds = change.getMethod("getEndAbsBounds")
        val activity = taskInfo.getMethod("getActivityType")
        val display = taskInfo.getField("displayId")
        private val buffers = mutableMapOf<String, Buffer>()
        private var idleTransaction: SurfaceControl.Transaction? = null
        private class Buffer(val layer: SurfaceControl, val output: Surface, val width: Int, val height: Int) {
            var pill: PillPixels? = null
        }
        var hintReuses = 0
            private set

        fun create(name: String, width: Int, height: Int, key: PillPixels?, draw: (Canvas) -> Unit): SurfaceControl {
            var buffer = buffers[name]
            if (buffer != null && (buffer.width != width || buffer.height != height ||
                    !buffer.layer.isValid || !buffer.output.isValid)) {
                buffers.remove(name)
                destroy(buffer)
                buffer = null
            }
            if (buffer == null) {
                val layer = SurfaceControl.Builder().setName("LiquidTab $name")
                    .setBufferSize(width, height).setFormat(PixelFormat.TRANSLUCENT).setHidden(true).build()
                try {
                    buffer = Buffer(layer, Surface(layer), width, height)
                    buffers[name] = buffer
                } catch (error: Throwable) {
                    layer.release()
                    throw error
                }
            }
            val layer = buffer.layer
            if (key != null && key.matches(buffer.pill)) {
                hintReuses++
                return layer
            }
            buffer.pill = null
            try {
                val canvas = buffer.output.lockCanvas(null)
                try {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    draw(canvas)
                } finally {
                    buffer.output.unlockCanvasAndPost(canvas)
                }
                buffer.pill = key
                return layer
            } catch (error: Throwable) {
                buffers.remove(name)?.let { runCatching { destroy(it) } }
                throw error
            }
        }

        fun show(parent: SurfaceControl, hint: Snapshot?, icons: Snapshot?, start: SurfaceControl.Transaction?) {
            // The Shell start transaction can only be borrowed on its own
            // thread. Otherwise attach both layers atomically in one apply().
            fun attach(tx: SurfaceControl.Transaction, item: Snapshot, alpha: Float) {
                tx.reparent(item.layer, parent).setPosition(item.layer, item.x.toFloat(), item.y.toFloat())
                    .setLayer(item.layer, 100).setAlpha(item.layer, alpha).setVisibility(item.layer, true)
            }
            fun applyTo(tx: SurfaceControl.Transaction) {
                if (hint != null) attach(tx, hint, 0f)
                if (icons != null) attach(tx, icons, 1f)
            }
            if (start != null) applyTo(start) else transact(::applyTo)
        }

        fun updateAlpha(hint: SurfaceControl?, hintAlpha: Float, icons: SurfaceControl?, iconAlpha: Float) = transact { tx ->
            if (hint != null) tx.setAlpha(hint, hintAlpha)
            if (icons != null) tx.setAlpha(icons, iconAlpha)
        }

        fun remove(hint: SurfaceControl?, icons: SurfaceControl? = null) = transact { tx ->
            if (hint != null) tx.setVisibility(hint, false).reparent(hint, null)
            if (icons != null) tx.setVisibility(icons, false).reparent(icons, null)
        }

        private fun destroy(buffer: Buffer) {
            // finish() already hid and detached both layers in one transaction.
            try { buffer.output.release() } finally { buffer.layer.release() }
        }

        fun clear() {
            buffers.values.forEach { runCatching { destroy(it) } }
            buffers.clear()
            idleTransaction?.let { runCatching { it.close() } }
            idleTransaction = null
        }

        private inline fun transact(block: (SurfaceControl.Transaction) -> Unit) {
            val tx = idleTransaction ?: SurfaceControl.Transaction().also { idleTransaction = it }
            try {
                block(tx)
                tx.apply()
            } catch (error: Throwable) {
                idleTransaction = null
                tx.close()
                throw error
            }
        }
    }
}

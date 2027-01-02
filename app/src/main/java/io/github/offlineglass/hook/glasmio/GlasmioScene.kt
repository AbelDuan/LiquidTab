package io.github.offlineglass.hook.glasmio

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.WeakHashMap

/**
 * Single boundary between live app nodes and Glasmio's transformed lens passes.
 * HWUI dispatches position updates for every retained occurrence of a node,
 * even when clipped. During a tracked transition only the native tree may
 * replay the source. The glasses themselves stay mounted and interactive.
 */
internal class GlasmioScene(
    val host: View,
    private val paint: (Canvas) -> Unit,
    private val refresh: () -> Unit,
) {
    private val input = RenderNode("GlasmioScene").apply { setClipToBounds(false) }
    private var suspended = false
    private var still: Bitmap? = null
    // Only a successfully installed transition image supersedes live pixels.
    // On return suspendReplay(false) clears this before the first live paint.
    val presentingSnapshot: Boolean get() = suspended && still != null
    private var slice: Rect? = null
    private var lastFrozen: WeakReference<Bitmap>? = null
    private var paused = false
    private var tracking = false
    private var liveRecordingPending = false
    private var inputOnlyPending = false
    private val resume = Runnable { if (!paused && !tracking) suspendReplay(false) }

    // The host may be detached or reparented when Activity.onResume runs.
    // A focused window is another reliable return signal. Never replay while
    // the platform is tracking transformed positions.
    fun windowReady(): Boolean {
        if (!host.isAttachedToWindow) return false
        val wasSuspended = suspended
        if (paused) returning()
        // Focus confirms return even when the feed has not scrolled yet.
        if (!tracking && host.hasWindowFocus()) {
            host.removeCallbacks(resume)
            suspendReplay(false)
        }
        if (!tracking) invalidateInput()
        return wasSuspended && !suspended
    }

    fun onScroll(): Boolean {
        // A fling may outlive prePause by several frames. Only a real return
        // may end the pause, otherwise the first tracker freezes us twice.
        if (paused || tracking) return false
        if (suspended && host.hasWindowFocus() && host.isShown) {
            host.removeCallbacks(resume)
            suspendReplay(false)
        }
        return !suspended
    }

    // A Compose layer can be reused even after a sibling has changed.
    // Update the bridge that existing layers already reference before replay.
    private var preparedForPaint = false

    // An existing capture contains drawRenderNode(input) and an overscan
    // translation. Reuse only that command, never the pixels inside the input.
    fun canRefreshInput(): Boolean = !paused && !tracking && !suspended &&
        (!liveRecordingPending || inputOnlyPending) &&
        lastFrozen == null && host.width > 0 && host.height > 0 &&
        input.width == host.width + 2 * overscan && input.height == host.height + 2 * overscan &&
        input.hasDisplayList()

    fun invalidateInput(inputOnly: Boolean = false) {
        if (suspended) return
        // Scroll, then pre-draw can arrive before a single paint. A full
        // invalidation always wins over any subsequent input-only request.
        inputOnlyPending = inputOnly && (!liveRecordingPending || inputOnlyPending)
        liveRecordingPending = true
    }

    fun beforePaint() {
        if (!liveRecordingPending || suspended || tracking || paused ||
            host.width <= 0 || host.height <= 0 || !host.isShown) return
        recordInput(host.width, host.height)
        preparedForPaint = true
    }

    fun afterPaint() {
        preparedForPaint = false
    }

    // The same scene can be sampled by several Glasmio passes (lens, rim, tint,
    // and trailing action). Resolve it at the control's native size once on HWUI.
    private var overscan = 0
    fun isolateInput(padding: Int) {
        overscan = padding
        input.setUseCompositingLayer(true, null)
    }

    fun leaving(pending: MutableList<GlasmioScene>) {
        paused = true
        host.removeCallbacks(resume)
        if (!suspended) pending.add(this)
    }

    fun returning() {
        if (!paused) return
        paused = false
        // No registration follows a cancelled launch or a non-animated return.
        if (!tracking) {
            if (host.isAttachedToWindow && host.hasWindowFocus() && host.isShown) suspendReplay(false)
            else host.postDelayed(resume, 650L)
        }
    }

    fun track(pending: MutableList<GlasmioScene>?) {
        val value = pending != null
        if (tracking == value) return
        tracking = value
        host.removeCallbacks(resume)
        if (pending != null) {
            if (!suspended) pending.add(this)
        } else if (!paused) suspendReplay(false)
    }

    fun attach() = PositionTracking.attach(this)

    fun release() {
        host.removeCallbacks(resume)
        still = null
        lastFrozen = null
        slice = null
        PositionTracking.detach(this)
        input.discardDisplayList()
    }

    private fun suspendReplay(value: Boolean, image: Bitmap? = null, region: Rect? = null) {
        if (suspended == value) return
        suspended = value
        // Preserve the exact pre-transition pixels once, in GPU memory. Re-record
        // the bridge itself so even already-retained lens layers see the change.
        inputOnlyPending = false
        liveRecordingPending = !value
        if (value) {
            val reusable = image != null && lastFrozen?.get() === image && input.hasDisplayList()
            lastFrozen = null
            still = image
            slice = region
            if (!reusable && input.width > 0 && input.height > 0) {
                val recording = input.beginRecording()
                try { drawStill(recording) } finally { input.endRecording() }
            }
        } else {
            // A hidden owner may never draw again. Do not pin its atlas.
            lastFrozen = still?.let { WeakReference(it) }
            still = null
        }
        // The next host paint must replace the bitmap in the original node
        // even when Compose reuses its display list without calling draw().
        refresh()
    }

    private fun drawStill(canvas: Canvas) {
        val image = still
        val src = slice
        if (image != null && src != null) {
            canvas.drawBitmap(image, src, Rect(0, 0, src.width(), src.height()), null)
        } else if (image != null) canvas.drawBitmap(image, 0f, 0f, null)
        else canvas.drawColor(if (host.resources.configuration.isNightModeActive) 0xff282828.toInt() else Color.WHITE)
    }

    companion object {
        // Optional host-process capability only. Blocked lookup or invocation
        // returns null and uses drawStill's existing fallback for this transition.
        @android.annotation.SuppressLint("BlockedPrivateApi")
        private fun resolveFrameCopy() = runCatching {
            HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap",
                RenderNode::class.java, Integer.TYPE, Integer.TYPE).apply {
                check(java.lang.reflect.Modifier.isStatic(modifiers) && returnType == Bitmap::class.java)
                isAccessible = true
            }
        }.getOrNull()

        private val copyFrame by lazy { resolveFrameCopy() }

        private fun capture(node: RenderNode) = runCatching {
            copyFrame?.invoke(null, node, node.width, node.height) as? Bitmap
        }.getOrNull()

        private val inputOrder = Comparator<GlasmioScene> { a, b -> b.input.width.compareTo(a.input.width) }

        private fun needsCapture(scene: GlasmioScene): Boolean {
            val node = scene.input
            // A cancelled transition may register again before the next live paint.
            val frozen = scene.lastFrozen?.get()
            val recorded = node.hasDisplayList()
            if (frozen != null && recorded) {
                scene.suspendReplay(true, frozen, scene.slice)
                return false
            }
            if (recorded && node.width > 0 && node.height > 0 &&
                node.width.toLong() * node.height <= 1024 * 1024) return true
            scene.suspendReplay(true)
            return false
        }

        // Only group inputs from the same window and transition. Keep their
        // full pixel dimensions, including the lens overscan. A single HWUI
        // submission avoids serial UI -> RenderThread waits for each control.
        fun freeze(pending: List<GlasmioScene>) {
            if (pending.isEmpty()) return
            if (pending.size == 1) {
                val scene = pending[0]
                if (needsCapture(scene)) scene.suspendReplay(true, capture(scene.input))
                return
            }
            val inputs = pending.filterTo(ArrayList(pending.size)) { needsCapture(it) }
            inputs.sortWith(inputOrder)
            var start = 0
            while (start < inputs.size) {
                val width = inputs[start].input.width
                var height = inputs[start].input.height
                var end = start + 1
                while (end < inputs.size) {
                    val next = inputs[end].input
                    if (!TransitionStrip.fits(width, height, next.width, next.height)) break
                    height += next.height
                    end++
                }
                // Only plan an alternative before the first split. Never recapture
                // scenes that a preceding strip has already suspended.
                if (start == 0 && end < inputs.size && freezeRow(inputs)) return
                val group = inputs.subList(start, end)
                if (group.size == 1 || !freezeStrip(group, width, height, horizontal = false)) {
                    for (scene in group) scene.suspendReplay(true, capture(scene.input))
                }
                start = end
            }
        }

        private fun freezeRow(group: List<GlasmioScene>): Boolean {
            var width = 0
            var height = 0
            var pixels = 0L
            for (scene in group) {
                val node = scene.input
                width += node.width
                height = maxOf(height, node.height)
                if (!TransitionStrip.fits(width, 0, width, height)) return freezeMixed(group)
                pixels += node.width.toLong() * node.height
            }
            // Same texture bounds and 25% padding budget as vertical strips.
            if (width.toLong() * height * 4 > pixels * 5) return freezeMixed(group)
            return freezeStrip(group, width, height, horizontal = true)
        }

        private fun freezeMixed(group: List<GlasmioScene>): Boolean {
            if (group.size !in 3..16) return false
            val sizes = IntArray(group.size * 2)
            group.forEachIndexed { i, scene ->
                sizes[2 * i] = scene.input.width
                sizes[2 * i + 1] = scene.input.height
            }
            TransitionStrip.mixed(sizes)?.let { layout ->
                return freezeStrip(group, layout.width, layout.height, horizontal = false, xy = layout.xy)
            }
            val strips = TransitionStrip.split(sizes) ?: return false
            var start = 0
            for (strip in strips) {
                val part = group.subList(start, strip.end)
                if (part.size == 1 || !freezeStrip(part, strip.width, strip.height, strip.horizontal)) {
                    // Never recapture an earlier group after its live node was replaced.
                    for (scene in part) scene.suspendReplay(true, capture(scene.input))
                }
                start = strip.end
            }
            return true
        }

        private fun freezeStrip(group: List<GlasmioScene>, width: Int, height: Int, horizontal: Boolean,
                                xy: IntArray? = null): Boolean {
            val atlas = captureStrip(group, width, height, horizontal, xy) ?: return false
            var x = 0
            var y = 0
            group.forEachIndexed { i, scene ->
                val node = scene.input
                if (xy != null) { x = xy[2 * i]; y = xy[2 * i + 1] }
                scene.suspendReplay(true, atlas, Rect(x, y, x + node.width, y + node.height))
                if (horizontal) x += node.width else y += node.height
            }
            return true
        }

        private fun captureStrip(group: List<GlasmioScene>, width: Int, height: Int, horizontal: Boolean,
                                 xy: IntArray?): Bitmap? = runCatching {
            val strip = RenderNode("GlasmioTransition")
            strip.setPosition(0, 0, width, height)
            val canvas = strip.beginRecording()
            try {
                var x = 0
                var y = 0
                group.forEachIndexed { i, scene ->
                    val node = scene.input
                    if (xy != null) { x = xy[2 * i]; y = xy[2 * i + 1] }
                    val save = canvas.save()
                    canvas.translate(x.toFloat(), y.toFloat())
                    canvas.clipRect(0, 0, node.width, node.height)
                    canvas.drawRenderNode(node)
                    canvas.restoreToCount(save)
                    if (horizontal) x += node.width else y += node.height
                }
            } finally {
                strip.endRecording()
            }
            try { capture(strip) } finally { strip.discardDisplayList() }
        }.getOrNull()
    }

    fun draw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated) return
        val w = host.width
        val h = host.height
        if (w <= 0 || h <= 0) return
        // A newly recorded Compose source and a reused one must see the
        // same scene. Only share inside this paint, never across frames.
        if (!input.hasDisplayList() || (!suspended && (!preparedForPaint || liveRecordingPending ||
                input.width != w + 2 * overscan || input.height != h + 2 * overscan))) {
            recordInput(w, h)
        }
        // The transition bitmap includes the entire gutter. Offset only when
        // presenting it, never in the node copied by createHardwareBitmap.
        val p = overscan
        if (p == 0) {
            canvas.drawRenderNode(input)
        } else {
            val save = canvas.save()
            canvas.translate(-p.toFloat(), -p.toFloat())
            canvas.drawRenderNode(input)
            canvas.restoreToCount(save)
        }
    }

    private fun recordInput(w: Int, h: Int) {
        // HWUI clips the offscreen texture to its allocation even when the
        // RenderNode itself is unclipped. Keep adjacent scene pixels for the
        // magnified slider. The transition bitmap already includes this gutter.
        val p = overscan
        input.setPosition(0, 0, w + 2 * p, h + 2 * p)
        val recording = input.beginRecording()
        try {
            if (suspended) drawStill(recording) else {
                if (p != 0) recording.translate(p.toFloat(), p.toFloat())
                paint(recording)
            }
        } finally {
            input.endRecording()
        }
        if (!suspended) {
            // Replacing the node's frozen display list ends its reuse window.
            lastFrozen = null
            slice = null
            inputOnlyPending = false
            liveRecordingPending = false
        }
    }
}

// Observe, never replace, the platform registration. No hook in system_server,
// SystemUI or the launcher. Scoped to processes with Glasmio scene consumers.
private object PositionTracking : Application.ActivityLifecycleCallbacks {
    private val windows = WeakHashMap<Activity, Unit>()

    private fun visit(activity: Activity, action: (GlasmioScene) -> Unit) {
        val root = activity.window?.peekDecorView() ?: return
        for (scene in scenes.keys.toList()) if (scene.host.rootView === root) action(scene)
    }

    override fun onActivityPrePaused(activity: Activity) {
        if (activity.isFinishing || activity.isChangingConfigurations) return
        val pending = ArrayList<GlasmioScene>()
        visit(activity) { it.leaving(pending) }
        GlasmioScene.freeze(pending)
    }
    override fun onActivityResumed(activity: Activity) = visit(activity) { it.returning() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) { windows.remove(activity) }

    private val main = Handler(Looper.getMainLooper())
    private val scenes = WeakHashMap<GlasmioScene, Unit>()
    private val tracked = WeakHashMap<Any, WeakReference<View>>()
    private var installed = false
    private val supported by lazy {
        runCatching { Class.forName("android.app.hyperviewscale.HyperViewScale", false, null) }.isSuccess
    }
    private val expire = Runnable {
        tracked.clear()
        update()
    }

    fun attach(scene: GlasmioScene) {
        if (!supported) return
        val activity = scene.host.context.findActivity()
        if (activity != null && windows.put(activity, Unit) == null) activity.registerActivityLifecycleCallbacks(this)
        if (!installed) {
            installed = true
            runCatching {
                val type = RenderNode::class.java
                val listener = Class.forName("android.graphics.RenderNode\$PositionUpdateListener")
                val add = type.getDeclaredMethod("addPositionUpdateListener", listener)
                val remove = type.getDeclaredMethod("removePositionUpdateListener", listener)
            val unregister = observe(remove, false)
                try {
                observe(add, true)
                } catch (error: Throwable) {
                    unregister.unhook()
                    throw error
                }
            }.onFailure {
                android.util.Log.w("LiquidTabGlasmio", "Position tracking unavailable", it)
            }
        }
        scenes[scene] = Unit
        if (tracked.isNotEmpty()) update()
    }

    private fun android.content.Context.findActivity(): Activity? {
        var current = this
        repeat(12) {
            (current as? Activity)?.let { return it }
            current = (current as? android.content.ContextWrapper)?.baseContext ?: return null
        }
        return null
    }

    fun detach(scene: GlasmioScene) {
        scenes.remove(scene)
    }

    // The platform registers a burst of listeners for a single transition.
    // Consume the last operation per listener at the next main-loop turn,
    // before touching any Views. Never hold the queue lock across rendering.
    private val changeLock = Any()
    private var changes = IdentityHashMap<Any, Boolean>()
    private val drain = Runnable {
        val batch = synchronized(changeLock) {
            changes.also { changes = IdentityHashMap() }
        }
        var changed = false
        for ((listener, added) in batch) {
            val view = if (added) sourceView(listener) else null
            if (view != null) {
                tracked[listener] = WeakReference(view)
                changed = true
            } else if (tracked.remove(listener) != null) changed = true
        }
        if (changed) {
            main.removeCallbacks(expire)
            // Safety net for an aborted transition with no unregister.
            if (tracked.isNotEmpty()) main.postDelayed(expire, 5000L)
            update()
        }
    }

    // The framework registers many unrelated drawing listeners. Observe a
    // single argument without copying the call's parameter or result arrays.
    private fun observe(method: java.lang.reflect.Method, added: Boolean) =
        XposedBridge.framework().hook(method)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                val listener = chain.getArg(0)
                val result = chain.proceed()
                if (listener != null && listener.javaClass.name.startsWith("android.app.hyperviewscale.")) {
                    runCatching {
                        synchronized(changeLock) {
                            val schedule = changes.isEmpty()
                            changes[listener] = added
                            if (schedule && !main.post(drain)) changes.clear()
                        }
                    }.onFailure { android.util.Log.w("LiquidTabGlasmio", "Position update unavailable", it) }
                }
                result
            }

    // Cache the field contract, never the referenced View. Each listener
    // still needs exactly one live source, including after a window rebuild.
    private val sourceFields = object : ClassValue<List<java.lang.reflect.Field>>() {
        override fun computeValue(type: Class<*>) = runCatching {
            type.declaredFields.filter {
                it.type == WeakReference::class.java && !java.lang.reflect.Modifier.isStatic(it.modifiers)
            }.onEach { it.isAccessible = true }
        }.getOrDefault(emptyList())
    }

    private fun sourceView(listener: Any): View? = runCatching {
        var unique: View? = null
        for (field in sourceFields.get(listener.javaClass)) {
            val view = (field.get(listener) as? WeakReference<*>)?.get() as? View ?: continue
            if (unique != null) return@runCatching null
            unique = view
        }
        unique
    }.getOrNull()

    private fun update() {
        val roots = IdentityHashMap<View, MutableList<GlasmioScene>>()
        for (ref in tracked.values) {
            val root = ref.get()?.rootView ?: continue
            roots.getOrPut(root) { ArrayList() }
        }
        scenes.keys.toList().forEach { scene ->
            scene.track(roots[scene.host.rootView])
        }
        roots.values.forEach { GlasmioScene.freeze(it) }
    }
}

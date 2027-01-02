package io.github.offlineglass.hook.adapters.systemui

import android.animation.ValueAnimator
import io.github.offlineglass.config.GestureHintMode
import android.app.ActivityManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.libxposed.api.XposedInterface
import java.util.WeakHashMap
import java.lang.reflect.Modifier
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool

internal object SystemUiGestureHint {
    private const val DISPLAY_TIME_MS = 3000L
    private const val FADE_TIME_MS = 350L
    private const val STANDARD_ACTIVITY = 1
    private val main = Handler(Looper.getMainLooper())
    private val handles = WeakHashMap<View, Unit>()
    private var readTask: (() -> ActivityManager.RunningTaskInfo?)? = null
    private var listenToTasks: ((Boolean) -> Unit)? = null
    private var bindingStatus = "initializing"
    private var active = false
    private var requested = false
    private var recents = false
    private var overviewVisible = false
    private var overviewBound = false
    private var awaitingOverviewReturn = false
    private var pendingReveal = false
    private var displayMode = GestureHintMode.SHOWN
    private val autoHide get() = displayMode == GestureHintMode.AUTO
    private val tracksTask get() = active && autoHide
    private var followWindow = true
    private var hiddenByAutoHide = false
    private var reveal: ValueAnimator? = null
    private val releaseOverviewReturn = Runnable {
        awaitingOverviewReturn = false
        refreshHandlePresentation()
    }
    private var taskId: Int? = null
    private var opacity = 255
    private var fade: ValueAnimator? = null
    private var queued = false
    // getRunningTask performs a synchronous getTasks Binder transaction. Do
    // not wait on ActivityTaskManager from the SystemUI animation thread.
    private var taskWorker = Executor { ForkJoinPool.commonPool().execute(it) }
    private var reading = false
    private var taskGeneration = 0L
    private val refresh = Runnable { queued = false; updateTask() }
    private val hide = Runnable {
        if (!tracksTask || taskId == null) return@Runnable
        fade = ValueAnimator.ofInt(255, 0).apply {
            duration = FADE_TIME_MS
            addUpdateListener {
                val value = it.animatedValue as Int
                if (value == 0) hiddenByAutoHide = true
                setOpacity(value)
            }
            start()
        }
    }

    fun install(loader: ClassLoader) {
        fun type(name: String) = Class.forName("com.android.systemui." + name, false, loader)
        val controller = type("navigationbar.NavigationBarControllerImpl")
        XposedBridge.hookMethod(controller.getMethod("dump", java.io.PrintWriter::class.java, Array<String>::class.java),
            object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    (p.args[0] as java.io.PrintWriter).println(
                        "LiquidTab gesture hint: binding=$bindingStatus active=$active follow=$followWindow mode=$displayMode overview=$overviewBound views=${handles.size} opacity=$opacity ${SystemUiCardBars.dump()} ${SystemUiNativePathGlass.dump()}",
                    )
                }
            })
        try {
            bind(loader)
            bindingStatus = "ready"
        } catch (error: Throwable) {
            bindingStatus = "${error.javaClass.simpleName}: ${error.message}"
            throw error
        }
    }

    private fun bind(loader: ClassLoader) {
        fun type(name: String) = Class.forName("com.android.systemui." + name, false, loader)
        val handle = type("navigationbar.gestural.NavigationHandle").getDeclaredMethod("onDraw", Canvas::class.java)
        val quickSwitch = type("navigationbar.gestural.QuickswitchOrientedNavHandle")
            .getDeclaredMethod("onDraw", Canvas::class.java)
        val base = handle.declaringClass.asSubclass(View::class.java)
        require(base.isAssignableFrom(quickSwitch.declaringClass))
        val brush = runCatching { base.getField("mPaint").apply {
            require(type == Paint::class.java && !Modifier.isStatic(modifiers))
        } }.getOrNull()
        runCatching {
            val pill = runCatching { SystemUiMemberContract.unique(base, "getPillRect", RectF::class.java) }
                .onFailure { SystemUiGlass.diagnostic("gesture hint bounds unavailable: ${it.message}") }.getOrNull()
            // NavigationHandle.onDraw forces geometry even when the getters consider
            // it clean. Only cache when we can sample that same native draw state.
            val geometry = runCatching {
                val compute = SystemUiMemberContract.unique(base, "computePillGeometry", Void.TYPE, Boolean::class.javaPrimitiveType)
                val radius = SystemUiMemberContract.unique(base, "getPillRadius", Float::class.javaPrimitiveType)
                require(brush != null && pill != null && listOf(pill, compute, radius).all {
                    Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers)
                })
                compute to radius
            }.getOrNull()
            SystemUiCardBars.install(loader, {
                handles.keys.firstOrNull { it.isAttachedToWindow && it.width > 0 && it.height > 0 &&
                    base.isInstance(it) && !quickSwitch.declaringClass.isInstance(it) }
                    ?: handles.keys.firstOrNull { it.isAttachedToWindow && it.width > 0 && it.height > 0 }
            }, { view ->
                if (view.javaClass != base || pill == null) null else runCatching {
                    geometry?.first?.invoke(view, true)
                    val bounds = pill.invoke(view) as? RectF ?: return@runCatching null
                    if (geometry == null) SystemUiCardBars.Pill(bounds)
                    else SystemUiCardBars.Pill(bounds, geometry.second.invoke(view) as Float, brush?.get(view) as? Paint)
                }.getOrNull()
            }, { view, canvas ->
                (if (quickSwitch.declaringClass.isInstance(view)) quickSwitch else handle).invoke(view, canvas)
            }, ::refreshHandlePresentation, { active && followWindow && (!autoHide || !hiddenByAutoHide) })
        }.onFailure { android.util.Log.w("LiquidTab-GestureHint", "App card bar animation unavailable", it) }
        for (draw in arrayOf(handle, quickSwitch)) {
            XposedBridge.framework().hook(draw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val view = chain.thisObject as View
                if (!handles.containsKey(view)) handles[view] = Unit
                if (!active) return@intercept chain.proceed()
                if (displayMode == GestureHintMode.HIDDEN) return@intercept null
                if (SystemUiCardBars.drawingHandle) return@intercept chain.proceed()
                if (opacity == 0 || awaitingOverviewReturn || SystemUiCardBars.ownsHandle) return@intercept null
                if (opacity == 255) return@intercept chain.proceed()
                // Both native variants draw one pill with this paint. Preserve its tint,
                // press geometry and original alpha without a full navigation-bar layer.
                val paint = brush?.get(view) as? Paint
                if (paint != null) {
                    val original = paint.alpha
                    paint.alpha = fadedAlpha(original, opacity)
                    try { chain.proceed() } finally { paint.alpha = original }
                } else {
                    val canvas = chain.getArg(0) as Canvas
                    val save = canvas.saveLayerAlpha(0f, 0f, view.width.toFloat(), view.height.toFloat(), opacity)
                    try { chain.proceed() } finally { canvas.restoreToCount(save) }
                }
            }
        }
        // Neither fixed mode depends on the task-stack or overview APIs.
        // Bind them only after both native draw paths are protected.
        val wrapper = type("shared.system.ActivityManagerWrapper")
        val singleton = wrapper.getField("sInstance")
        val getTask = wrapper.getMethod("getRunningTask")
        val stack = type("shared.system.TaskStackChangeListeners")
        val stackSingleton = stack.getField("INSTANCE")
        val listener = type("shared.system.TaskStackChangeListener")
        val register = stack.getMethod("registerTaskStackListener", listener)
        val unregister = stack.getMethod("unregisterTaskStackListener", listener)
        val taskType = ActivityManager.RunningTaskInfo::class.java.getMethod("getActivityType")
        val overview = type("navigationbar.views.NavigationBar")
            .getMethod("onRecentsAnimationStateChanged", Boolean::class.javaPrimitiveType)
        require(listener.isInterface)
        val taskListener = java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(listener)) { proxy, method, args ->
            when (method.name) {
                "onTaskStackChanged", "onTaskMovedToFront" -> {
                    if (tracksTask && !queued && !recents && !overviewVisible) {
                        queued = true
                        main.post(refresh)
                    }
                    null
                }
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "LiquidTab gesture hint task listener"
                else -> null
            }
        }
        XposedBridge.hookMethod(overview, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val running = p.args[0] as Boolean
                if (tracksTask && recents && !running) waitForOverviewReturn()
                recents = running
                updateTask()
            }
        })
        val launcherService = type("LauncherProxyService")
        val proxyInterface = type("shared.recents.ISystemUiProxy")
        val proxyField = launcherService.declaredFields.single { it.type == proxyInterface }
            .apply { isAccessible = true }
        XposedBridge.hookAllConstructors(launcherService, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || overviewBound) return
                runCatching { bindOverview(proxyField.get(p.thisObject).javaClass) }
                    .onSuccess { overviewBound = true }
                    .onFailure { bindingStatus = "launcher overview: $it" }
            }
        })
        android.util.Log.i("LiquidTab-GestureHint", "SystemUI navigation callbacks bound")
        main.post {
            runCatching {
                val tasks = stackSingleton.get(null)
                val manager = singleton.get(null)
                var registered = false
                listenToTasks = { listen ->
                    if (registered != listen) {
                        (if (listen) register else unregister).invoke(tasks, taskListener)
                        registered = listen
                    }
                }
                readTask = {
                    (getTask.invoke(manager) as? ActivityManager.RunningTaskInfo)
                        ?.takeIf { taskType.invoke(it) == STANDARD_ACTIVITY }
                }
                configure(requested, displayMode, followWindow)
            }.onFailure { bindingStatus = "task listener: $it" }
        }
    }

    private fun bindOverview(proxy: Class<*>) {
        val dispatchOverview = proxy.getDeclaredMethod(
            "verifyCallerAndClearCallingIdentityPostMain", Runnable::class.java, String::class.java,
        )
        XposedBridge.framework().hook(dispatchOverview)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                val name = chain.getArg(1)
                val visible = when (name) {
                    "onOverviewShown" -> true
                    "onOverviewHidden" -> false
                    else -> return@intercept chain.proceed()
                }
                val callback = chain.getArg(0) as? Runnable ?: return@intercept chain.proceed()
                // This runs only after the native caller check and main-thread dispatch.
                val wrapped = Runnable {
                    if (tracksTask && overviewVisible && !visible) waitForOverviewReturn()
                    overviewVisible = visible
                    updateTask()
                    callback.run()
                }
                chain.proceed(arrayOf<Any?>(wrapped, name))
            }
    }

    fun configure(enabled: Boolean, mode: GestureHintMode, follow: Boolean) {
        if (!main.looper.isCurrentThread) {
            main.post { configure(enabled, mode, follow) }
            return
        }
        requested = enabled
        val effectiveFollow = mode.supportsWindowFollow && follow
        var next = enabled && (mode != GestureHintMode.AUTO || readTask != null)
        if (next == active && mode == displayMode && effectiveFollow == followWindow) return
        val track = next && mode == GestureHintMode.AUTO
        if (tracksTask != track) {
            runCatching { listenToTasks?.invoke(track) }.onFailure {
                bindingStatus = "task listener: $it"
                // A failed unsubscribe must not hand hidden handles back to SystemUI.
                if (track) next = false
            }
        }
        val restart = active != next || mode != displayMode
        active = next
        displayMode = mode
        followWindow = effectiveFollow
        if (restart || !effectiveFollow) {
            main.removeCallbacks(releaseOverviewReturn)
            awaitingOverviewReturn = false
        }
        if (restart) {
            taskGeneration++
            main.removeCallbacks(refresh)
            queued = false
            pendingReveal = false
            hiddenByAutoHide = false
            taskId = null
            stopFade()
        }
        // End an in-flight duplicate before handing drawing back to the native
        // handle. Hidden mode never creates a card layer or a task listener.
        SystemUiCardBars.configure(active && effectiveFollow)
        if (restart) when {
            !active -> setOpacity(255)
            mode == GestureHintMode.HIDDEN -> setOpacity(0)
            mode == GestureHintMode.SHOWN -> {
                if (opacity != 255) pendingReveal = true
            }
            else -> {
                setOpacity(0)
                updateTask()
            }
        }
        refreshHandlePresentation()
    }

    private fun updateTask() {
        if (!tracksTask) return
        if (queued) {
            main.removeCallbacks(refresh)
            queued = false
        }
        val generation = ++taskGeneration
        if (recents || overviewVisible) return applyTask(null)
        if (reading) return
        val query = readTask ?: return
        reading = true
        runCatching {
            taskWorker.execute {
                val result = runCatching { query()?.taskId }
                main.post {
                    reading = false
                    // Only main mutates the state. A burst during one read
                    // can ask for one more read, never a queue of stale tasks.
                    if (!tracksTask || recents || overviewVisible || queued) return@post
                    if (generation != taskGeneration) updateTask()
                    else result.fold(::applyTask, ::taskFailed)
                }
            }
        }.onFailure {
            reading = false
            taskFailed(it)
        }
    }

    private fun taskFailed(error: Throwable) {
        bindingStatus = "foreground task: $error"
        configure(false, displayMode, followWindow)
        XposedBridge.log("LiquidTab gesture hint task state unavailable: $error")
    }

    private fun applyTask(next: Int?) {
        if (next == null) {
            taskId = null
            pendingReveal = false
            stopFade()
            setOpacity(0)
        } else if (next != taskId) {
            taskId = next
            stopFade()
            setOpacity(0)
            pendingReveal = true
            revealIfReady()
        }
    }

    private fun waitForOverviewReturn() {
        if (!followWindow || !SystemUiCardBars.canAnimate || SystemUiCardBars.ownsHandle) return
        awaitingOverviewReturn = true
        main.removeCallbacks(releaseOverviewReturn)
        main.postDelayed(releaseOverviewReturn, 220L)
        refreshHandlePresentation()
    }

    private fun refreshHandlePresentation() {
        if (awaitingOverviewReturn && SystemUiCardBars.ownsHandle) {
            main.removeCallbacks(releaseOverviewReturn)
            awaitingOverviewReturn = false
        }
        handles.keys.forEach { if (it.isAttachedToWindow) it.invalidate() }
        revealIfReady()
    }

    private fun revealIfReady() {
        if (!active || displayMode == GestureHintMode.HIDDEN || !pendingReveal || awaitingOverviewReturn || SystemUiCardBars.ownsHandle) return
        pendingReveal = false
        hiddenByAutoHide = false
        reveal = ValueAnimator.ofInt(opacity, 255).apply {
            duration = 130L
            addUpdateListener { setOpacity(it.animatedValue as Int) }
            start()
        }
        if (autoHide) main.postDelayed(hide, DISPLAY_TIME_MS)
    }

    private fun stopFade() {
        reveal?.cancel()
        reveal = null
        main.removeCallbacks(hide)
        fade?.cancel()
        fade = null
    }

    private fun setOpacity(value: Int) {
        if (opacity == value) return
        opacity = value
        // The handoff callback invalidates once when the native view owns
        // drawing again. No native frame can display these intermediate alphas.
        if (awaitingOverviewReturn || SystemUiCardBars.ownsHandle) return
        handles.keys.forEach { if (it.isAttachedToWindow) it.invalidate() }
    }

    internal fun fadedAlpha(original: Int, opacity: Int) = (original * opacity + 127) / 255
}

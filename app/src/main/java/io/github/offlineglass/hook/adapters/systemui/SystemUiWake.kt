package io.github.offlineglass.hook.adapters.systemui

import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import android.view.SurfaceControl
import android.os.Handler
import android.os.Looper
import java.lang.reflect.Modifier

/** AOD can remain View.SCREEN_STATE_ON. Use the actual keyguard lifecycles. */
internal object SystemUiWake {
    @Volatile private var screen: Int? = null
    @Volatile private var wake: Int? = null
    @Volatile private var fading = false
    @Volatile var ready = true
        private set
    private var reusing = false
    val canReuseKeyguard get() = ready || SystemUiKeyguardCapture.canReuseWhileWaking(screen, wake)
    // Stable names assigned by the native SurfaceControl builders. Keep them
    // out of keyguard samples even before the controller has run its first hook.
    private val baseFadeNames = listOf("ScreenFadeAnim", "screenFade-container")
    @Volatile var fadeLayerNames = baseFadeNames
        private set
    private val main = Handler(Looper.getMainLooper())
    var wallpaperChanging = false
        private set
    private var revealing = false
    private var revealCount = 0
    fun debugState() = "screen=$screen wake=$wake fade=$fading ready=$ready wallpaperChanging=$wallpaperChanging reveals=$revealCount excluded=$fadeLayerNames"

    @Synchronized private fun changed() {
        val next = SystemUiKeyguardCapture.canCapture(screen, wake, fading)
        val reuse = !next && SystemUiKeyguardCapture.canReuseWhileWaking(screen, wake)
        val redraw = reuse && !reusing && !ready
        reusing = reuse
        if (ready != next) {
            ready = next
            SystemUiGlass.wakeChanged(next)
            SystemUiIslandAudio.wakeChanged()
        }
        if (redraw) SystemUiGlass.reuseLockInput()
    }

    fun install(loader: ClassLoader) {
        bind(loader, "ScreenLifecycle", "mScreenState", setOf("onScreenTurningOn", "onScreenTurnedOn", "onScreenTurningOff", "onScreenTurnedOff")) { screen = it }
        bind(loader, "WakefulnessLifecycle", "mWakefulness", setOf("onStartedWakingUp", "onFinishedWakingUp", "onPostFinishedWakingUp", "onStartedGoingToSleep", "onFinishedGoingToSleep")) { wake = it }
        bindFade(loader)
        bindWallpaperAnimation(loader)
    }

    // HyperOS darkens the wallpaper itself in addition to the screen fade.
    // Observe only the two ends of that animation. Never hook every transaction.
    private fun bindWallpaperAnimation(loader: ClassLoader) = runCatching {
        val owner = Class.forName("com.android.keyguard.panel.KeyguardPanelViewAnimationDFXHelper", false, loader)
        val state = Class.forName("com.android.systemui.keyguard.shared.model.KeyguardState", false, loader)
        val aod = state.getDeclaredField("AOD")
        val black = owner.getDeclaredField("WALLPAPER_BLACK")
        require(aod.type == state && Modifier.isStatic(aod.modifiers) &&
            Modifier.isStatic(black.modifiers) && Modifier.isFinal(black.modifiers))
        val start = SystemUiMemberContract.unique(owner, "start", Void.TYPE, black.type, state, state, java.lang.Long.TYPE)
        val end = SystemUiMemberContract.unique(owner, "end", Void.TYPE, black.type)
        val cancel = SystemUiMemberContract.unique(owner, "cancel", Void.TYPE, black.type, String::class.java)
        val timeout = Runnable { finishWallpaper(false) }
        for (method in listOf(start, end, cancel)) XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || p.args[0] !== black.get(null)) return
                val fromAod = method == start && p.args[1] === aod.get(null)
                val toAod = method == start && p.args[2] === aod.get(null)
                if (method == start && fromAod == toAod) return
                val handle = Runnable {
                    main.removeCallbacks(timeout)
                    if (method == start) {
                        revealing = fromAod
                        wallpaperChanging = true
                        main.postDelayed(timeout, 1200L) // Missing/cancelled owner must never stall a scene.
                        SystemUiGlass.lockWallpaperTransition(false)
                    } else finishWallpaper(method == end && revealing)
                }
                if (Looper.myLooper() === Looper.getMainLooper()) handle.run() else main.post(handle)
            }
        })
        SystemUiGlass.diagnostic("lock wallpaper animation bound")
    }.onFailure { SystemUiGlass.diagnostic("lock wallpaper animation: ${it.javaClass.simpleName}") }

    private fun finishWallpaper(revealed: Boolean) {
        if (!wallpaperChanging) return
        wallpaperChanging = false
        if (revealed) revealCount++
        if (ready) SystemUiGlass.lockWallpaperTransition(revealed)
    }

    private fun bind(loader: ClassLoader, semantic: String, stateName: String, callbacks: Set<String>, update: (Int) -> Unit) = runCatching {
        val owner = Class.forName("com.android.systemui.keyguard.$semantic", false, loader)
        val observer = Class.forName("${owner.name}\$Observer", false, loader)
        require(observer.isInterface && observer.methods.filter { it.declaringClass == observer }.all {
            it.name in callbacks && it.parameterCount == 0 && it.returnType == Void.TYPE
        } && callbacks.all { name -> observer.methods.any { it.name == name } })
        val state = owner.getDeclaredField(stateName).apply { require(type == Int::class.javaPrimitiveType); isAccessible = true }
        val lifecycle = owner.superclass
        require(lifecycle.name == "com.android.systemui.keyguard.Lifecycle")
        val dispatch = SystemUiMemberContract.unique(lifecycle, "dispatch", Void.TYPE, java.util.function.Consumer::class.java)
        var bound = WeakReference<Any>(null)
        fun updateOwner(instance: Any) {
                if (!owner.isInstance(instance)) return
                if (bound.get() != null) { SystemUiGlass.diagnostic("ambiguous $semantic owner"); return }
                bound = WeakReference(instance)
                update(state.getInt(instance))
                changed()
        }
        XposedBridge.hookAllConstructors(owner, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) { p.thisObject?.let { instance ->
                if (bound.get() === instance) { update(state.getInt(instance)); changed() }
                else updateOwner(instance)
            } }
        })
        XposedBridge.hookMethod(dispatch, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val instance = p.thisObject ?: return
                if (!owner.isInstance(instance)) return
                if (bound.get() === instance) { update(state.getInt(instance)); changed() }
                else updateOwner(instance)
            }
        })
    }.onFailure { SystemUiGlass.diagnostic("$semantic lifecycle contract: ${it.javaClass.simpleName}") }

    private fun bindFade(loader: ClassLoader) = runCatching {
        val owner = Class.forName("com.android.keyguard.screenfade.DisplayStateShaderController", false, loader)
        val visible = owner.getDeclaredField("mSurfaceVisible").apply { require(type == Boolean::class.javaPrimitiveType); isAccessible = true }
        val surface = owner.getDeclaredField("mScreenFadeSurfaceControl").apply {
            require(type == SurfaceControl::class.java)
            isAccessible = true
        }
        check(surface.declaringClass == visible.declaringClass)
        val overlay = runCatching {
            owner.getDeclaredField("overlayContainer").apply {
                require(type == SurfaceControl::class.java)
                isAccessible = true
            }
        }.getOrNull()
        val getName = runCatching {
            SystemUiMemberContract.unique(SurfaceControl::class.java, "getName", String::class.java)
                .apply { isAccessible = true }
        }.getOrNull()
        val (show, hide) = fadeMethods(owner)
        for (method in listOf(show, hide)) XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (!p.hasThrowable()) {
                    val next = visible.getBoolean(p.thisObject)
                    if (next == fading) return
                    // hideSurface may only enqueue a transaction. Exclude the
                    // actual surfaces until it reaches the display compositor.
                    if (getName != null) {
                        val names = listOfNotNull(surface, overlay).mapNotNull { field ->
                            runCatching {
                                val layer = field.get(p.thisObject) as? SurfaceControl
                                if (layer != null && layer.isValid) getName.invoke(layer) as? String else null
                            }.getOrNull()?.takeIf(String::isNotBlank)
                        }
                        if (names.isNotEmpty()) fadeLayerNames = (baseFadeNames + names).distinct()
                    }
                    fading = next
                    changed()
                }
            }
        })
        SystemUiGlass.diagnostic("keyguard screen fade lifecycle bound")
    }.onFailure { SystemUiGlass.diagnostic("screen fade lifecycle contract: ${it.javaClass.simpleName}: ${it.message}") }

    private fun fadeMethods(owner: Class<*>): Pair<java.lang.reflect.Method, java.lang.reflect.Method> {
        val flag = Boolean::class.javaPrimitiveType
        val transaction = SurfaceControl.Transaction::class.java
        val showPrefix = listOf(Float::class.javaPrimitiveType, flag, flag, flag)
        val methods = owner.declaredMethods.filter { it.returnType == flag && !it.isSynthetic }
        val show = methods.single { method ->
            method.name == "showScreenFadeSurface" && method.parameterTypes.toList().let {
                it == showPrefix || it == showPrefix + transaction
            }
        }
        val hide = methods.single { method ->
            method.name.endsWith("HideSurface", ignoreCase = true) &&
                method.parameterTypes.toList() == listOf(transaction, flag, flag)
        }
        return show to hide
    }
}

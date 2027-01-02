package io.github.offlineglass.hook.adapters.systemui

import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Independent window ownership and native frame signals. */
internal object SystemUiWindowBlur {
    class Anchor(val mode: SystemUiScope.Mode, frame: View?) {
        val frame = frame?.let { java.lang.ref.WeakReference(it) }
    }
    private val anchors = java.util.Collections.synchronizedMap(WeakHashMap<View, Anchor>())
    private val volumeFrames = WeakHashMap<View, Boolean>()
    private val main = Handler(Looper.getMainLooper())
    fun anchor(view: View, mode: SystemUiScope.Mode, frame: View? = null) {
        val old = anchors[view]
        if (old?.mode != mode || old.frame?.get() !== frame) {
            old?.frame?.get()?.let { volumeFrames.remove(it) }
            // The embedded brightness and volume cards also publish their optical
            // owner, but only a standalone volume frame owns a window blur radius.
            if (mode == SystemUiScope.Mode.POPUP && frame != null) volumeFrames[frame] = true
            anchors[view] = Anchor(mode, frame)
            if (Looper.myLooper() == Looper.getMainLooper()) SystemUiScope.invalidateOwnership()
            else main.post { SystemUiScope.invalidateOwnership() }
        }
    }
    fun scope(view: View) = owner(view)?.mode
    fun owner(view: View): Anchor? {
        var node: View? = view
        repeat(32) {
            val current = node ?: return null
            anchors[current]?.let { return it }
            node = current.parent as? View
        }
        return null
    }
    fun usesPopupCapture(view: View) = scope(view) == SystemUiScope.Mode.POPUP
    // Both radius adaptation and the legacy popup signal share the same
    // interception. Unowned setters execute without an argument array.
    fun install(observePopup: Boolean) {
        runCatching { installWindowRadius() }
            .onFailure { SystemUiGlass.diagnostic("volume Window radius: ${it.message}") }
        for (semantic in listOf("setMiBackgroundBlurRadius", "setMiGlassBlurRadius", "setMiBackgroundBlurMode")) {
            val radius = semantic != "setMiBackgroundBlurMode"
            if (!radius && !observePopup) continue
            runCatching {
                val count = if (semantic == "setMiGlassBlurRadius") 2 else 1
                val method = View::class.java.getMethod(semantic, *Array(count) { Int::class.javaPrimitiveType!! })
                XposedBridge.framework().hook(method).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                        val ui = Looper.myLooper() === main.looper
                        val values = if (ui && radius) runCatching {
                            radiusArgs(view, method, chain, count)
                        }.onFailure { SystemUiGlass.diagnostic("window radius: ${it.message}") }.getOrNull() else null
                        // The native call owns exceptions and the return value.
                        val result = if (values == null) chain.proceed() else chain.proceed(values)
                        if (observePopup && needsPopupSignal()) runCatching {
                            if (ui) signal(view) else queueSignal(view)
                        }.onFailure { SystemUiGlass.diagnostic("popup signal: ${it.message}") }
                        result
                    }
            }.onFailure { SystemUiGlass.diagnostic("native window blur $semantic: ${it.javaClass.simpleName}") }
        }
    }

    private fun radiusArgs(view: View, method: java.lang.reflect.Method,
                           chain: XposedInterface.Chain, count: Int): Array<Any?>? {
        val config = SystemUiGlass.config ?: return null
        if (!config.controlsShade && !config.controlsVolume) return null
        val modal = if (config.controlsVolume && volumeFrames.containsKey(view)) false else {
            val params = view.layoutParams as? android.view.WindowManager.LayoutParams ?: return null
            when (params.title?.toString()) {
                "NotificationModalWindowManager" -> if (config.controlsShade) true else return null
                "VolumePanelDialogController" -> if (config.controlsVolume) false else return null
                else -> return null
            }
        }
        val args = Array<Any?>(count) { chain.getArg(it) }
        if (modal) SystemUiBlur.modalRadius(view, method, args)
        else SystemUiVolumePopup.windowRadius(view, method, args)
        return args
    }

    private fun installWindowRadius() {
        val type = Class.forName("com.android.internal.policy.PhoneWindow", false, android.view.Window::class.java.classLoader)
        require(android.view.Window::class.java.isAssignableFrom(type))
        val method = type.getMethod("setBackgroundBlurRadius", Int::class.javaPrimitiveType)
        require(method.returnType == Void.TYPE && !java.lang.reflect.Modifier.isAbstract(method.modifiers))
        XposedBridge.framework().hook(method).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                if (Looper.myLooper() !== main.looper || SystemUiGlass.config?.controlsVolume != true)
                    return@intercept chain.proceed()
                val window = chain.thisObject as? android.view.Window ?: return@intercept chain.proceed()
                val args = runCatching {
                    if (window.attributes.title?.toString() != "VolumePanelDialogController") null
                    else arrayOf<Any?>(chain.getArg(0)).also { SystemUiVolumePopup.platformRadius(window, it) }
                }.onFailure { SystemUiGlass.diagnostic("platform radius: ${it.message}") }.getOrNull()
                if (args == null) chain.proceed() else chain.proceed(args)
            }
    }

    private fun needsPopupSignal(): Boolean {
        val config = SystemUiGlass.config ?: return false
        return SystemUiWake.ready && config.controlsVolume && !config.solidBarEnabled
    }

    private fun signal(view: View) {
        if (view.isAttachedToWindow && view.windowVisibility == View.VISIBLE)
            SystemUiGlass.popupAnimationFrame(view)
    }

    // A burst from the same native owner needs just its latest geometry.
    // Do not inspect any View hierarchy on the animation thread.
    private val pending = WeakHashMap<View, Boolean>()
    private fun queueSignal(view: View) {
        if (synchronized(pending) { pending.put(view, true) } != null) return
        if (!main.post {
                synchronized(pending) { pending.remove(view) }
                if (needsPopupSignal()) runCatching { signal(view) }
                    .onFailure { SystemUiGlass.diagnostic("popup signal: ${it.message}") }
            }) synchronized(pending) { pending.remove(view) }
    }
}

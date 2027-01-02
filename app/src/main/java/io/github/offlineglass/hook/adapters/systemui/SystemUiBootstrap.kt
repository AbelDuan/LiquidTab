package io.github.offlineglass.hook.adapters.systemui

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge

internal object SystemUiBootstrap {
    private const val PACKAGE = "com.android.systemui"
    private var installed = false

    fun atProcessStart() {
        // ModernHookEntry has already verified the Xiaomi launcher for this
        // process. Both callbacks can run for the very same Application.
        fun connect(app: Application) {
            if (app.packageName != PACKAGE) return
            install(app.classLoader)
            SystemUiConfig.connect(app)
            SystemUiGlass.connect(app)
        }
        XposedBridge.hookMethod(Application::class.java.getDeclaredMethod("attach", Context::class.java),
            object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable()) connect(p.thisObject as Application)
                }
            })
        XposedBridge.hookMethod(Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java),
            object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) { connect(p.args[0] as Application) }
            })
    }

    @Synchronized fun install(loader: ClassLoader) {
        if (installed) return
        installed = true
        runCatching { SystemUiConfig.prepare() }
            .onFailure { XposedBridge.log("LiquidTab SystemUI configuration preparation unavailable: $it") }
        SystemUiMemberContract.duringBinding { bindHost(loader) }
    }

    private fun bindHost(loader: ClassLoader) {
        runCatching { SystemUiWake.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab SystemUI wake lifecycle unavailable: $it") }
        runCatching { SystemUiKeyguardWallpaper.install(loader) }
            .onFailure { SystemUiGlass.diagnostic("lock wallpaper listener: ${it.javaClass.simpleName}") }
        runCatching { SystemUiLockscreen.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab keyguard shortcut contract unavailable: $it") }
        runCatching { SystemUiGestureHint.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab gesture hint unavailable: $it") }
        runCatching { SystemUiGlass.installChildDraw() }
            .onFailure { XposedBridge.log("LiquidTab SystemUI child draw unavailable: $it") }
        runCatching { SystemUiGlass.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab SystemUI glass unavailable: $it") }
        runCatching { SystemUiIslandAudio.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab island audio unavailable: $it") }
        runCatching { SystemUiIslandShape.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab island shape unavailable: $it") }
        runCatching { io.github.offlineglass.hook.adapters.bilibili_island.BilibiliIslandBridge.install(loader) }
            .onFailure { XposedBridge.log("LiquidTab Bilibili island capability unavailable: $it") }
    }
}

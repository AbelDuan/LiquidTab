package io.github.offlineglass.hook.adapters.securitycenter

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Security Center positions the window itself, unlike the controller's fullscreen decor. */
internal object PermissionWindow {
    const val PROCESS = "$SECURITY_PACKAGE.remote"
    private val component = ComponentName(SECURITY_PACKAGE, "com.miui.permcenter.settings.InstalledPermissionDialog")
    private const val OWNER = ConfigContract.PERMISSION_CONTROLLER_PACKAGE
    private val pending = WeakHashMap<View, Any>()
    private var installed = false

    @Synchronized fun install() {
        if (installed) return
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            XposedBridge.hookMethod(attach, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val app = param.thisObject as? Application ?: return
                    if (param.hasThrowable() || app.packageName != SECURITY_PACKAGE ||
                        Application.getProcessName() != PROCESS) return
                    runCatching {
                        HookConfigReader.onStartupWorker { HookConfigReader.primeStartupSnapshot(OWNER) }
                        val type = app.getSystemService(WindowManager::class.java).javaClass
                        for (method in listOf("addView", "updateViewLayout")) {
                            val member = type.getMethod(method, View::class.java, ViewGroup.LayoutParams::class.java)
                            XposedBridge.hookMethod(member, object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    runCatching { align(param, method == "addView") }
                                }
                            })
                        }
                    }.onFailure { XposedBridge.log("Permission window unavailable: $it") }
                }
            })
            installed = true
        }.onFailure { XposedBridge.log("Permission window lifecycle unavailable: $it") }
    }

    private fun owns(context: Context, lp: LayoutParams): Boolean {
        if (context.packageName != SECURITY_PACKAGE) return false
        var base = context
        for (i in 0 until 12) {
            if (base is Activity) return base.componentName == component && !base.isInMultiWindowMode
            base = (base as? ContextWrapper)?.baseContext ?: break
        }
        return ComponentName.unflattenFromString(lp.title.toString()) == component
    }

    private fun align(param: XC_MethodHook.MethodHookParam, adding: Boolean) {
        val lp = param.args[1] as? LayoutParams ?: return
        if (!Looper.getMainLooper().isCurrentThread) return
        val decor = param.args[0] as? ViewGroup ?: return
        // A later native submission supersedes our asynchronous correction,
        // even if the new params no longer describe a bottom permission panel.
        val waiting = pending.remove(decor) != null
        val nav = WindowInsets.Type.navigationBars()
        if (lp.type != LayoutParams.TYPE_APPLICATION || lp.height != LayoutParams.WRAP_CONTENT ||
            lp.width <= 0 || lp.x != 0 || lp.y != 0 ||
            (lp.gravity and (Gravity.VERTICAL_GRAVITY_MASK or Gravity.HORIZONTAL_GRAVITY_MASK)) !=
                (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL) ||
            lp.fitInsetsTypes and nav == 0 || lp.fitInsetsSides and WindowInsets.Side.BOTTOM == 0) return
        if (!owns(decor.context, lp)) return
        val manager = param.thisObject as WindowManager
        val enabled = HookConfigReader.startupSnapshot(OWNER)?.enabled
        val adjusted = if (enabled == true) adjusted(manager, lp, nav) ?: return else null
        if (adjusted != null) param.args[1] = adjusted
        if (!adding && !waiting && enabled != null) return
        val sent = adjusted ?: lp
        val native = LayoutParams().apply { copyFrom(lp) }
        val expected = LayoutParams().apply { copyFrom(sent) }
        val ticket = Any()
        pending[decor] = ticket
        // Read on the shared worker. A late answer may only correct the exact
        // unchanged params we submitted for this window, never a replacement.
        HookConfigReader.readFreshAsync(decor.context.applicationContext, OWNER) {
            if (pending[decor] !== ticket) return@readFreshAsync
            val current = HookConfigReader.startupSnapshot(OWNER)?.enabled ?: return@readFreshAsync
            pending.remove(decor)
            if (current == (adjusted != null) || decor.layoutParams !== sent ||
                expected.copyFrom(sent) != 0 || !owns(decor.context, native)) return@readFreshAsync
            // addView may have returned before dispatchAttachedToWindow.
            fun correct() {
                if (!decor.isAttachedToWindow || decor.layoutParams !== sent || expected.copyFrom(sent) != 0 ||
                    !owns(decor.context, native)) return
                // The normal hook rechecks the live geometry, IME and revision.
                runCatching { manager.updateViewLayout(decor, native) }
            }
            if (decor.isAttachedToWindow) correct()
            else androidx.core.view.OneShotPreDrawListener.add(decor) { correct() }
        }
    }

    private fun adjusted(manager: WindowManager, lp: LayoutParams, nav: Int): LayoutParams? {
        val metrics = manager.currentWindowMetrics
        val insets = metrics.windowInsets
        val bottom = PermissionWindowGeometry.bottom(metrics.bounds.width(), metrics.bounds.height(),
            lp.width, lp.verticalMargin, insets.getInsets(nav).bottom,
            insets.getInsets(WindowInsets.Type.tappableElement()).bottom,
            insets.isVisible(WindowInsets.Type.ime()))
        if (bottom < 0 || insets.getInsets(WindowInsets.Type.displayCutout()).bottom > bottom) return null
        // Leave the owner's params untouched, so updates cannot accumulate a translation.
        return LayoutParams().apply {
            copyFrom(lp)
            fitInsetsTypes = lp.fitInsetsTypes and nav.inv()
            verticalMargin = 0f
            y = bottom
        }
    }
}

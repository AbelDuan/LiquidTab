package io.github.offlineglass.hook

import android.app.Activity
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.XposedHelpers
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.hook.adapters.TargetHookSignalsRegistry
import io.github.offlineglass.hook.adapters.TargetHookSignal
import io.github.offlineglass.targets.TargetSpec

private typealias Signal = TargetHookSignal

/** Navigation signals used by target-specific adapters. */
object TargetHooks {


    fun install(lpparam: XC_LoadPackage.LoadPackageParam, spec: TargetSpec) {
        val adapter = TargetAdapterRegistry.forSpec(spec)
        adapter?.installHooks(lpparam, spec)
        // Do not force DeviceTabV4ViewModel.loadDevice(false) on return. That
        // rebuild resets the outer device list scroll position and moves the
        // still-present "More settings" row back behind the floating bar. The
        // actual return failure is handled at the navigation binding layer.
        // Registry already consults the adapter. Merge by class/method so mixed
        // providers and overlapping lists never install the same hook twice.
        val signals = TargetHookSignalsRegistry.forKey(spec.key)
            .groupBy { it.className }
            .map { (name, entries) -> Signal(name, entries.flatMap { it.methods }.distinct()) }
        signals.forEach { signal ->
            val targetClass = runCatching {
                XposedHelpers.findClass(signal.className, lpparam.classLoader)
            }.getOrNull() ?: return@forEach
            val methods = runCatching {
                targetClass.declaredMethods.filter { it.name in signal.methods }.groupBy { it.name }
            }
                .getOrNull() ?: return@forEach
            signal.methods.forEach { method ->
                runCatching {
                    val callback = object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            // Losing focus is a departure, never a new navigation owner.
                            if (method == "onWindowFocusChanged" && param.args.singleOrNull() != true) return
                            dispatch(param.thisObject, spec)
                        }
                    }
                    methods[method]?.forEach { XposedBridge.hookMethod(it, callback) }
                }
            }
        }
    }



    private fun dispatch(instance: Any?, spec: TargetSpec) {
        when (instance) {
            is View -> HookCoordinator.onNavigationView(instance, spec)
            is Activity -> HookCoordinator.onActivityResumed(instance, spec)
            null -> Unit
            else -> runCatching {
                (XposedHelpers.callMethod(instance, "getActivity") as? Activity)
                    ?.let { HookCoordinator.onActivityResumed(it, spec) }
            }
        }
    }

}

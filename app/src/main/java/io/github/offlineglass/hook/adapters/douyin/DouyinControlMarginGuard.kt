package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Keep an adapter-owned controls margin intact before native remeasurement. */
internal object DouyinControlMarginGuard {
    private val owned = WeakHashMap<View, Int>()
    private var installed = false
    fun own(view: View, margin: Int) {
        if (!installed) {
            val method = View::class.java.getDeclaredMethod("requestLayout")
            XposedBridge.framework().hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    // This framework entry runs for every view in the process.
                    // Check ownership without copying arguments or allocating a hook wrapper.
                    runCatching { enforce(chain.thisObject as View) }
                        .onFailure { XposedBridge.log("Douyin layout guard: $it") }
                    chain.proceed()
                }
            installed = true
        }
        synchronized(owned) { if (margin > 0) owned[view] = margin else owned.remove(view) }
    }
    private fun enforce(view: View) {
        val margin = synchronized(owned) { owned[view] } ?: return
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        // No recursive requestLayout and no additional traversal.
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
        }
    }
    fun release(view: View) {
        synchronized(owned) { owned.remove(view) }
    }
}

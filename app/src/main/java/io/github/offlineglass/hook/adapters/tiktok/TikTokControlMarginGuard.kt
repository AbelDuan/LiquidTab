package io.github.offlineglass.hook.adapters.tiktok

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

/** Douyin's pre-measure ownership for controls and the released native feed reservation. */
internal object TikTokControlMarginGuard {
    private data class Geometry(val height: Int?, val margin: Int?, val weight: Float?, val top: Int?)
    private val owned = WeakHashMap<View, Geometry>()
    private var installed = false
    fun own(view: View, margin: Int) = ownGeometry(view, null, margin, null)
    fun ownGeometry(view: View, height: Int?, margin: Int?, weight: Float?, top: Int? = null) {
        if (!installed) {
            val method = View::class.java.getDeclaredMethod("requestLayout")
            XposedBridge.framework().hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    // This framework entry runs for every view in the process.
                    // Check ownership without copying arguments or allocating a hook wrapper.
                    runCatching { enforce(chain.thisObject as View) }
                        .onFailure { XposedBridge.log("TikTok layout guard: $it") }
                    chain.proceed()
                }
            installed = true
        }
        synchronized(owned) {
            val previous = owned[view]
            if (previous == null || previous.height != height || previous.margin != margin ||
                previous.weight != weight || previous.top != top) {
                owned[view] = Geometry(height, margin, weight, top)
            }
        }
    }
    private fun enforce(target: View) {
        val expected = synchronized(owned) { owned[target] } ?: return
        val lp = target.layoutParams ?: return
        // Mutate before the native measurement; never request layout recursively.
        expected.height?.let { if (lp.height != it) lp.height = it }
        if (lp is ViewGroup.MarginLayoutParams) expected.margin?.let {
            if (lp.bottomMargin != it) lp.bottomMargin = it
        }
        if (lp is ViewGroup.MarginLayoutParams) expected.top?.let {
            if (lp.topMargin != it) lp.topMargin = it
        }
        if (lp is LinearLayout.LayoutParams) expected.weight?.let {
            if (lp.weight != it) lp.weight = it
        }
    }
    fun release(view: View) { synchronized(owned) { owned.remove(view) } }
}

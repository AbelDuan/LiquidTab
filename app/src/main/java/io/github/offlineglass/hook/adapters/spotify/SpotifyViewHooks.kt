package io.github.offlineglass.hook.adapters.spotify

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Method

/** Exactly one Spotify owner per guarded platform method. Failed partial
 * installation can retry without stacking successful hooks. */
internal object SpotifyViewHooks {
    private val installed = HashSet<Method>()

    @Synchronized
    fun setter(name: String, vararg parameters: Class<*>, edit: (View, XposedInterface.Chain) -> Array<Any?>?) {
        val method = View::class.java.getDeclaredMethod(name, *parameters)
        if (method in installed) return
        XposedBridge.framework().hook(method).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                val args = try { edit(chain.thisObject as View, chain) } catch (error: Throwable) {
                    XposedBridge.log("[LiquidTab][Spotify] view guard failed: $error")
                    null
                }
                if (args == null) chain.proceed() else chain.proceed(args)
            }
        installed.add(method)
    }

    @Synchronized
    fun dockTouches(width: (View) -> Int?) {
        val method = ViewGroup::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
        if (method in installed) return
        XposedBridge.framework().hook(method).setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
            .intercept { chain ->
                val outside = try {
                    val limit = width(chain.thisObject as View)
                    if (limit == null) false else {
                        val event = chain.args[0] as? MotionEvent
                        event?.actionMasked == MotionEvent.ACTION_DOWN && event.x >= limit
                    }
                } catch (error: Throwable) {
                    XposedBridge.log("[LiquidTab][Spotify] player touch guard failed: $error")
                    false
                }
                if (outside) false else chain.proceed()
            }
        installed.add(method)
    }
}

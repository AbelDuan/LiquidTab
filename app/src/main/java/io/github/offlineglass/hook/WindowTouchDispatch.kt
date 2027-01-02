package io.github.offlineglass.hook

import android.app.Activity
import android.view.MotionEvent
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.navigation.FeedNavigationCollapse

/** One observer for the activity's original input path. Never queues or owns the event. */
internal object WindowTouchDispatch {
    @Volatile private var adapter = false
    @Volatile private var feed = false

    fun observeAdapter() {
        if (installed) adapter = true
    }

    fun observeFeed(): Boolean {
        if (!installed) return false
        feed = true
        return true
    }

    private val installed by lazy {
        runCatching {
            val dispatch = Activity::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            XposedBridge.framework().hook(dispatch)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val activity = chain.thisObject as? Activity ?: return@intercept chain.proceed()
                    val event = chain.getArg(0) as? MotionEvent ?: return@intercept chain.proceed()
                    if (adapter) runCatching { GlassInstaller.notifyWindowTouch(activity, event) }
                        .onFailure { XposedBridge.log("Window touch observer: $it") }
                    // No MethodHookParam, array copy or modified args. Do not
                    // catch, convert or retry a native exception.
                    val result = chain.proceed()
                    if (feed) runCatching { FeedNavigationCollapse.afterWindowTouch(activity, event) }
                        .onFailure { XposedBridge.log("Feed touch observer: $it") }
                    result
                }
            true
        }.getOrElse {
            XposedBridge.log("Window touch observation unavailable: $it")
            false
        }
    }
}

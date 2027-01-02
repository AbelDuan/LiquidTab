package io.github.offlineglass.hook.glasmio

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.AndroidUiDispatcher
import io.github.offlineglass.hook.adapters.xhs.XhsGlasmioOptics
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// One scheduler for the controls sharing an Android UI context. Each view still
// owns its saved state, gesture state and composition. Do not install any owner
// on the application's decor, or keep an Activity alive through the registry.
internal class GlasmioWindow {
    private val scope = CoroutineScope(AndroidUiDispatcher.Main)
    val recomposer = Recomposer(scope.coroutineContext)
    private var users = 0
    private var focusedUsers = 0
    init { scope.launch { recomposer.runRecomposeAndApplyChanges() } }

    fun focusChanged(focused: Boolean) {
        if (focused) {
            if (++focusedUsers == 1) recomposer.resumeCompositionFrameClock()
        } else if (--focusedUsers == 0) recomposer.pauseCompositionFrameClock()
    }

    fun release(context: Context, active: Boolean) {
        if (active) focusChanged(false)
        if (--users != 0) return
        windows.remove(context)
        recomposer.cancel()
        scope.cancel()
    }

    companion object {
        private val windows = java.util.WeakHashMap<Context, java.lang.ref.WeakReference<GlasmioWindow>>()
        fun acquire(context: Context): GlasmioWindow {
            val scheduler = windows[context]?.get() ?: GlasmioWindow().also {
                windows[context] = java.lang.ref.WeakReference(it)
            }
            scheduler.users++
            scheduler.focusChanged(true)
            return scheduler
        }
    }
}

internal class GlasmioContext(base: Context) : ContextWrapper(base) {
    companion object {
        private val requested = AtomicBoolean()
        private val cached = AtomicReference<WeakReference<Resources>?>()

        // Invoked on the startup worker only after the liquid material is enabled.
        // Never construct a View, start a Recomposer or retain the app context here.
        internal fun prefetch(appContext: Context) {
            if (Looper.getMainLooper().isCurrentThread || !requested.compareAndSet(false, true)) return
            val resources = moduleResourcesFor(appContext) ?: return
            XhsGlasmioOptics.prefetch(appContext, resources)
        }

        private fun moduleResourcesFor(base: Context): Resources? {
            val prior = cached.get()
            prior?.get()?.let { return it }
            val loaded = runCatching {
                base.packageManager.getResourcesForApplication(XposedBridge.framework().moduleApplicationInfo)
            }.recoverCatching {
                base.createPackageContext("io.github.offlineglass", 0).resources
            }.getOrNull() ?: return cached.get()?.get()
            // A caller racing the worker can use its normal synchronous lookup.
            // Publish a complete result only and never replace an earlier winner.
            if (cached.compareAndSet(prior, WeakReference(loaded))) return loaded
            return cached.get()?.get() ?: loaded
        }
    }

    private val moduleResources = moduleResourcesFor(base) ?: base.resources
    // The library reads packed symbols from applicationContext.assets.
    // Never retain the Activity through this process-wide resource context.
    private class Assets(app: Context, private val module: Resources) : ContextWrapper(app) {
        override fun getAssets() = module.assets
        override fun getResources() = module
    }
    // A library may cache the application context. An anonymous wrapper reading
    // this.moduleResources would capture GlasmioContext and its Activity.
    private val assetContext = Assets(base.applicationContext, moduleResources)
    override fun getApplicationContext(): Context = assetContext
    override fun getResources(): Resources = moduleResources
    override fun getAssets() = moduleResources.assets
    override fun getClassLoader() = GlasmioContext::class.java.classLoader!!
}


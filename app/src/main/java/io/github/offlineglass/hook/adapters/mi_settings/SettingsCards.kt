package io.github.offlineglass.hook.adapters.mi_settings

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.os.Bundle
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.view.ViewGroup
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.ConfigContract.MI_SETTINGS_PACKAGE
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.targets.XiaomiSystemTargets
import java.util.WeakHashMap

internal val targetSpec = TargetSpec(
    key = "mi_settings",
    packageName = MI_SETTINGS_PACKAGE,
    displayName = "设置",
    source = AdapterSource.DEDICATED,
)

private const val TAG = "LiquidTabSettings"

/** Only observe the Settings launcher. Native preferences, titles and actions stay in place. */
internal object SettingsCards {
    private val sessions = WeakHashMap<Activity, Session>()
    private var installed = false
    @Volatile private var launcherOwner: String? = null
    private val awaitingOwner = WeakHashMap<Activity, Unit>()
    private var resolving = false

    // Launcher aliases require two PM queries. Never repeat them on the
    // main thread when resume races application startup.
    private fun prepareOwner(app: Context) {
        if (resolving || launcherOwner != null) return
        resolving = true
        HookConfigReader.onStartupWorker {
            val owner = runCatching { resolveLauncher(app) }
                .onFailure { Log.w(TAG, "Settings launcher ownership unavailable", it) }.getOrNull()
            android.os.Handler(app.mainLooper).post {
                resolving = false
                val waiting = awaitingOwner.keys.toList()
                awaitingOwner.clear()
                if (owner != null) waiting.forEach(::bindLauncher)
            }
        }
    }

    private fun resolveLauncher(context: Context): String? {
        // The launch component may be an activity-alias. Resolve its actual owner,
        // and compare it to the live class, not a string from a previous ROM.
        launcherOwner?.let { return it }
        val pm = context.packageManager
        val component = pm.getLaunchIntentForPackage(MI_SETTINGS_PACKAGE)?.component ?: return null
        if (component.packageName != MI_SETTINGS_PACKAGE) return null
        val info = pm.getActivityInfo(component, 0)
        if (info.packageName != MI_SETTINGS_PACKAGE) return null
        return (info.targetActivity ?: info.name).also { launcherOwner = it }
    }

    private fun refreshSessions() {
        sessions.values.toList().forEach { session ->
            runCatching { session.sync() }.onFailure { Log.w(TAG, "Settings configuration pending", it) }
        }
    }

    @Synchronized
    fun install() {
        if (installed) return
        // System packages can be ready before the application and its package
        // manager. Wait for the actual Settings application, then use platform
        // lifecycle callbacks independent of how the launcher overrides onResume.
        val create = Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java)
        XposedBridge.hookMethod(create, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val app = param.args[0] as? Application ?: return
                if (app.packageName != MI_SETTINGS_PACKAGE) return
                runCatching {
                    app.packageManager.getApplicationInfo(XiaomiSystemTargets.LAUNCHER_PACKAGE, 0)
                    // Select the continuous directional rim before Glasmio caches its first program.
                    io.github.offlineglass.hook.glasmio.ExternalGlassScene.angularHairline = true
                    app.registerActivityLifecycleCallbacks(lifecycle)
                    // Probe the verified framework mirror while Settings inflates. This
                    // screen supports live rollback, so it can bind before the provider
                    // process has started. Never install from unversioned defaults.
                    HookConfigReader.onStartupWorker {
                        if (HookConfigReader.primeStartupSnapshot(MI_SETTINGS_PACKAGE) != null)
                            android.os.Handler(app.mainLooper).post { refreshSessions() }
                    }
                    prepareOwner(app)
                    HookConfigReader.readFreshAsync(app, MI_SETTINGS_PACKAGE) { refreshSessions() }
                }.onFailure { Log.w(TAG, "Xiaomi Settings application unavailable", it) }
            }
        })
        installed = true
        Log.i(TAG, "Observing Xiaomi Settings launcher")
    }

    private fun bindLauncher(activity: Activity) {
        runCatching {
            if (activity.packageName != MI_SETTINGS_PACKAGE || activity.isDestroyed || activity.isFinishing) return
            val owner = launcherOwner
            if (owner == null) {
                awaitingOwner[activity] = Unit
                prepareOwner(activity.applicationContext)
                return
            }
            awaitingOwner.remove(activity)
            if (activity.javaClass.name != owner) return
            val root = activity.window.decorView as? ViewGroup ?: return
            val previous = sessions[activity]
            if (previous != null && previous.root !== root) sessions.remove(activity)?.close()
            sessions.getOrPut(activity) { Session(root) }.refresh()
        }.onFailure { Log.w(TAG, "Settings launcher ownership unavailable", it) }
    }

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) = bindLauncher(activity)

        override fun onActivityDestroyed(activity: Activity) {
            awaitingOwner.remove(activity)
            runCatching { sessions.remove(activity)?.close() }
                .onFailure { Log.w(TAG, "Could not release Settings page", it) }
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) { awaitingOwner.remove(activity) }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }

    private class Session(val root: ViewGroup) {
        private val app = root.context.applicationContext
        private var page: SettingsPage? = null
        private var applied: GlassConfig? = null
        private var closed = false
        private val updates = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                runCatching {
                    val extras = intent.extras ?: return
                    if (closed || extras.getString(ConfigContract.KEY_PACKAGE) != MI_SETTINGS_PACKAGE ||
                        !extras.containsKey(ConfigContract.KEY_ENABLED)) return
                    val revision = extras.getLong(ConfigContract.KEY_REVISION, -1L)
                    if (revision < 0L) return
                    HookConfigReader.acceptPushedConfig(MI_SETTINGS_PACKAGE, GlassConfig.fromBundle(extras),
                        revision = revision)
                    sync()
                }.onFailure { Log.w(TAG, "Settings switch update rejected", it) }
            }
        }
        private val listening = runCatching {
            app.registerReceiver(updates, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
                ConfigContract.CONFIG_SYNC_PERMISSION, null, Context.RECEIVER_EXPORTED)
        }.onFailure { Log.w(TAG, "Will refresh switch on resume", it) }.isSuccess

        fun refresh() {
            sync(resumed = true)
            HookConfigReader.readFreshAsync(app, MI_SETTINGS_PACKAGE) { sync() }
        }

        fun sync(resumed: Boolean = false) {
            if (closed) return
            // Only an authoritative, revisioned module setting may change system views.
            val config = HookConfigReader.startupSnapshot(MI_SETTINGS_PACKAGE) ?: return
            if (!resumed && config == applied) return
            if (config.enabled) {
                val current = page ?: SettingsPage(root).also { page = it }
                current.start(config)
            } else {
                page?.close()
                page = null
            }
            applied = config
        }

        fun close() {
            closed = true
            if (listening) runCatching { app.unregisterReceiver(updates) }
            page?.close()
            page = null
        }
    }
}

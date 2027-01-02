package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import android.view.View
import android.widget.Toast
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.config.WallpaperSwitches
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val AOD = WallpaperSwitches.AOD
private const val HOST = WallpaperSwitches.SERVICE
private const val SERVICE = EDITOR + "KeyguardEditorService"
private const val SIGNAL = "io.github.offlineglass.WALLPAPER_CONFIGURATION_CHANGED"
internal const val TAG = "LiquidTabWallpaper"
internal val main by lazy { Handler(Looper.getMainLooper()) }

// The editor uses a forced dark theme. Only the system configuration denotes the real mode.
internal fun systemMode(): Mode? = when (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) {
    Configuration.UI_MODE_NIGHT_YES -> Mode.DARK
    Configuration.UI_MODE_NIGHT_NO -> Mode.LIGHT
    else -> null
}

internal fun report(step: String, error: Throwable) {
    // Do not log template JSON, paths or account data.
    Log.w(TAG, step + " / " + (error.cause ?: error).javaClass.simpleName)
}

/** ADB-readable debug status on devices with logcat disabled. No image or template data. */
private fun status(app: Application, event: String) {
    if (!BuildConfig.DEBUG) return
    runCatching {
        val dir = app.getExternalFilesDir(null) ?: return
        java.io.File(dir, "liquidtab-wallpaper-status.txt").writeText(
            "pid=" + android.os.Process.myPid() + " mode=" + systemMode() + " " + event)
    }
}

internal object WallpaperHooks {
    private var installed = false

    @Synchronized
    fun install(process: String?) {
        if (installed || (process != HOST && process != "$AOD:keyguardeditor")) return
        runCatching {
            val create = Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java)
            XposedBridge.hookMethod(create, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val app = param.args.firstOrNull() as? Application ?: return
                    if (app.packageName != process.substringBefore(':') || param.hasThrowable()) return
                    runCatching {
                        if (process == HOST) observeRenderer(app)
                        else EditorRuntime(app).install()
                        Log.i(TAG, "Ready in " + process)
                    }.onFailure { report("Editor contract unavailable", it) }
                }
            })
            installed = true
        }.onFailure { report("Application entry", it) }
    }

    private fun observeRenderer(app: Application) {
        var lastSent: Mode? = null
        fun notifyEditor(enabled: Boolean) {
            if (!enabled) { lastSent = null; return }
            val mode = systemMode() ?: return
            if (mode == lastSent || app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
            if (signal(app)) lastSent = mode
        }
        val settings = WallpaperSettings(app) { _, value -> notifyEditor(value.follow) }
        settings.start()
        watch(app) {
            notifyEditor(settings.current.follow)
            settings.refresh()
        }
    }

    fun watch(app: Application, action: () -> Unit) {
        val user = checkNotNull(app.getSystemService(UserManager::class.java))
        var last: Mode? = null
        val verify = Runnable {
            runCatching {
                val mode = systemMode() ?: return@runCatching
                if (mode != last && user.isUserUnlocked) {
                    action()
                    last = mode
                }
            }.onFailure { report("System mode", it) }
        }
        val checkMode = Runnable {
            val before = last
            verify.run()
            // A broadcast may precede the Resources update. A late read is
            // insurance only, never a gate in front of a known change.
            if (before == last && !main.hasCallbacks(verify)) main.postDelayed(verify, 120)
        }
        fun schedule() {
            if (!main.hasCallbacks(checkMode)) main.post(checkMode)
        }
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = schedule()
            override fun onLowMemory() = Unit
        })
        // Both Xiaomi processes can have app-level night overrides.
        // A system configuration broadcast covers the case where that app did not reconfigure.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = schedule()
        }, IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        // Xiaomi can start the renderer before credential storage or the
        // wallpaper service is ready. Retry only during this first unlock.
        fun settled() = main.postDelayed({ runCatching(action).onFailure { report("Unlock sync", it) } }, 1800L)
        if (!user.isUserUnlocked) {
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                        runCatching { app.unregisterReceiver(this) }
                        last = null
                        schedule()
                        settled()
                    }
                }
            }, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
        } else settled()
        schedule()
    }

    // A short binding wakes the native editor after it has been reclaimed. No custom IPC,
    // wallpaper data, mode value or caller-specified pathname crosses process boundaries.
    private fun signal(app: Application): Boolean {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val sent = SystemClock.elapsedRealtime()
        val bound = app.bindService(Intent(SIGNAL).setClassName(AOD, SERVICE), connection,
            Context.BIND_AUTO_CREATE or Context.BIND_NOT_FOREGROUND)
        if (BuildConfig.DEBUG) io.github.offlineglass.hook.HookConfigReader.onStartupWorker {
            status(app, "editorBound=$bound signalAtMs=$sent")
        }
        if (bound) {
            main.postDelayed({ runCatching { app.unbindService(connection) } }, 15_000)
        } else Log.w(TAG, "Editor signal unavailable")
        return bound
    }
}

internal class EditorRuntime(private val app: Application) : Application.ActivityLifecycleCallbacks {
    val api = EditorApi(app)
    val store by lazy { WallpaperStore(app, api) }
    private val sessions = mutableMapOf<Activity, EditorSession>()
    private val owners = mutableSetOf<Activity>()
    private val resumed = mutableSetOf<Activity>()
    private val switches = WallpaperSettings(app) { old, new ->
        if (old.follow != new.follow) schedule()
        if (old.editor != new.editor || old.personalization != new.personalization)
            resumed.toList().forEach { updateEditor(it) }
    }
    val autoFollow get() = switches.current.follow
    @Volatile private var editing = false
    @Volatile var applying = false
        private set
    private val worker = ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue()) { job ->
        Thread(job, "LiquidTab-wallpaper").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    fun install() {
        val click = api.activity.getDeclaredMethod("onClick", View::class.java)
        val success = api.activity.getDeclaredMethod("setApplyStatus", Boolean::class.javaPrimitiveType)
        val bind = app.classLoader.loadClass(SERVICE).getDeclaredMethod("onBind", Intent::class.java)
        val update = api.type("data.template.TemplateApiImpl").getDeclaredMethod(
            "updateCurrentHistory", api.type("data.bean.CommonConfig"))
        XposedBridge.hookMethod(update, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || applying) return
                // This also runs for native history selection without opening Edit.
                worker.execute {
                    runCatching { store.reconcile() }.onFailure { report("Template transfer", it) }
                }
                schedule()
            }
        })
        XposedBridge.hookMethod(bind, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if ((param.args.firstOrNull() as? Intent)?.action == SIGNAL) {
                    switches.refresh()
                    schedule()
                }
            }
        })
        XposedBridge.hookMethod(success, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.args.firstOrNull() != true || param.hasThrowable()) return
                val owner = param.thisObject as? Activity ?: return
                val confirm = Runnable {
                    runCatching { sessions[owner]?.applied() }.onFailure { report("Commit", it) }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) confirm.run() else main.post(confirm)
            }
        })
        XposedBridge.hookMethod(click, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val session = sessions[param.thisObject as? Activity ?: return] ?: return
                runCatching {
                    if (session.handleClick(param.args.firstOrNull())) param.result = null
                }.onFailure { report("Apply", it) }
            }
        })
        app.registerActivityLifecycleCallbacks(this)
        switches.start()
        WallpaperHooks.watch(app) {
            switches.refresh(editor = resumed.isNotEmpty())
            schedule()
        }
    }

    fun message(text: String) {
        main.post { runCatching { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() } }
    }

    fun <T> runJob(job: () -> T, result: (Result<T>) -> Unit) {
        worker.execute {
            val outcome = runCatching(job)
            main.post { runCatching { result(outcome) }.onFailure { report("Editor result", it) } }
        }
    }

    private val queue = ModeQueue()
    private var lastTiming = ""
    fun schedule() {
        if (!autoFollow || editing || !queue.offer(SystemClock.elapsedRealtime())) return
        worker.execute {
            val requested = queue.begin()
            val result = runCatching { sync(requested) }.onFailure { report("Mode sync", it) }
            if (BuildConfig.DEBUG) runCatching {
                val state = store.profiles()
                status(app, "follow=" + autoFollow + " editor=" + switches.current.editor +
                    " personalization=" + switches.current.personalization +
                    " enabled=" + state?.enabled + " active=" + state?.active +
                    " owned=" + state?.ids?.matches(store.ids()) +
                    " result=" + (result.exceptionOrNull()?.javaClass?.simpleName ?: "ok") + lastTiming)
            }
        }
    }
    private fun sync(requested: Long) {
        if (!autoFollow || editing || app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
        val (key, state) = store.reconcileIds() ?: return
        if (!state.enabled || !store.isStatic()) return
        val target = systemMode() ?: return
        when (state.transition(target, store.ids(), editing)) {
            Transition.SKIP -> return
            Transition.PAUSE -> return
            Transition.SWITCH -> Unit
        }
        val next = store.load(state[target], false)
        val previous = store.load(state[state.active], false)
        val current = api.readCurrent()
        try { api.papers(current) } catch (_: StaticOnly) { return }
        applying = true
        try {
            if (!autoFollow || editing || api.isFlushing() || target != systemMode() ||
                !store.isStatic() || !state.ids.matches(store.ids()) || api.rows().current != key) return
            try {
                val start = SystemClock.elapsedRealtime()
                api.reapply(current, next)
                val applied = SystemClock.elapsedRealtime()
                val ids = settledIds(state.ids, store::ids, Thread::sleep)
                val settled = SystemClock.elapsedRealtime()
                check(ids.system > 0 && ids.system != state.ids.system && store.isStatic() &&
                    api.rows().current == key)
                // Merge into the latest template, retaining non-wallpaper changes.
                api.publish(api.readCurrent(), next)
                store.write(state.copy(active = target, ids = ids), key)
                if (BuildConfig.DEBUG) {
                    lastTiming = " lastTarget=$target requestedAtMs=$requested prepareMs=${start - requested}" +
                        " nativeMs=${applied - start} settleMs=${settled - applied}" +
                        " totalMs=${SystemClock.elapsedRealtime() - requested}"
                }
                Log.i(TAG, "Applied " + target)
            } catch (failure: Throwable) {
                // A native failure may have changed the desktop only. Never replace a live
                // service (including Super Wallpaper), and never retry in a loop.
                if (!editing && store.isStatic() && state.ids != store.ids() && api.rows().current == key) {
                    runCatching {
                        api.reapply(current, previous)
                        api.publish(api.readCurrent(), previous)
                    }.onFailure { report("Restore previous pair", it) }
                }
                message("本次壁纸切换未完成，已保留原配对")
                throw failure
            }
        } finally { applying = false }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        if (api.activity.isInstance(activity)) {
            owners.add(activity)
            editing = true
            // The lock screen hosts both the carousel and EditFragment in the
            // base activity. The personalization entry subclasses that host.
            switches.prepareEditor()
        }
    }
    override fun onActivityResumed(activity: Activity) {
        if (!api.activity.isInstance(activity)) return
        editing = true
        resumed.add(activity)
        switches.refresh(editor = true)
        updateEditor(activity)
    }
    private fun updateEditor(activity: Activity) {
        runCatching {
            if (activity.isDestroyed || activity.isFinishing) return
            val existing = sessions[activity]
            if (!switches.current.showSelector(api.fromPersonalization(activity)) &&
                existing?.hasDraft != true) {
                sessions.remove(activity)?.close()
                return
            }
            // Keep a draft's controls until the user applies or cancels. Removing them
            // while viewing the other mode could apply it as the current wallpaper.
            if (existing == null || existing.paused)
                sessions.getOrPut(activity) { EditorSession(activity, this) }.resume()
        }.onFailure { report("Open editor", it) }
    }
    override fun onActivityDestroyed(activity: Activity) {
        if (!api.activity.isInstance(activity)) return
        runCatching { sessions.remove(activity)?.close() }
        owners.remove(activity)
        resumed.remove(activity)
        editing = owners.isNotEmpty() || activity.isChangingConfigurations
        if (!editing) {
            worker.execute { runCatching { store.collect() }.onFailure { report("Discard drafts", it) } }
            schedule()
        }
    }
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) {
        resumed.remove(activity)
        sessions[activity]?.paused = true
    }
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}

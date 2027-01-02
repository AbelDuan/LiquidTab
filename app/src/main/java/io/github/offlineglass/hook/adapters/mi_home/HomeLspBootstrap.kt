package io.github.offlineglass.hook.adapters.mi_home

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

/** LSP scope is the entry. All discovery is in this launcher's own process. */
internal object HomeLspBootstrap {
    private const val PACKAGE = "com.miui.home"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    // One serial owner through staging and retries. Do not pin an idle ART thread
    // in the launcher for its entire lifetime between infrequent settings pushes.
    private val worker = ThreadPoolExecutor(0, 1, 45L, TimeUnit.SECONDS, LinkedBlockingQueue()) { job ->
        Thread(job, "LiquidTab-HomeRuntime").apply { isDaemon = true }
    }
    private val loadHooks = ArrayList<XC_MethodHook.Unhook>()
    // Request ownership and the retry slot live on the main looper. Only the
    // worker touches native configuration and semantic discovery state.
    private var busy = false
    private var pendingChange = false
    private var pendingConfig = false
    private val retryRequest = Runnable { request() }
    private var resumedOwner = java.lang.ref.WeakReference<Activity>(null)
    private val installed = AtomicBoolean()
    private val loadQueued = AtomicBoolean()
    @Volatile private var settled: GlassConfig? = null
    @Volatile private var themeObserved = false
    private val themeObserver by lazy {
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = configChanged()
        }
    }
    private var context: Context? = null
    private var receiverInstalled = false
    @Volatile private var nativeLoaded = false
    private var directory: File? = null
    private var attempts = 0
    private var semanticAttempts = 0
    private var semanticReady = false
    private var fatal: String? = null
    private var lastConfig: IntArray? = null

    fun install(input: XC_LoadPackage.LoadPackageParam) {
        if (input.packageName != PACKAGE || input.processName != PACKAGE) return
        installProcess(input.processName)
    }

    fun installProcess(processName: String) {
        if (processName != PACKAGE || !installed.compareAndSet(false, true)) return
        XposedBridge.hookAllMethods(Application::class.java, "attach", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) { (param.args.firstOrNull() as? Context)?.let { attach(it) } }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onPostResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject as? Activity ?: return
                if (owner.packageName != PACKAGE) return
                val replaced = resumedOwner.get() !== owner
                // Ordinary icon returns do not need a Settings lookup, JNI or
                // a worker/main round trip once this exact snapshot has settled.
                if (!replaced && themeObserved && settled?.let {
                        it === HookConfigReader.startupSnapshot(PACKAGE)
                    } == true) return
                if (replaced) resumedOwner = java.lang.ref.WeakReference(owner)
                attempts = 0
                attach(owner, replaced)
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onConfigurationChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) { request(changed = true) }
        })
        // Covers native initialization after attach; requests are coalesced and
        // capability probing stops after its startup window, never a tree scan.
        for (name in listOf("load", "loadLibrary")) loadHooks.addAll(XposedBridge.hookAllMethods(System::class.java, name, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!nativeLoaded && settled == null && loadQueued.compareAndSet(false, true)) main.post {
                    loadQueued.set(false)
                    if (!nativeLoaded && settled == null) request()
                }
            }
        }))
        android.util.Log.i("LiquidTabHomeRuntime", "LSP launcher entry installed")
    }

    private fun attach(value: Context, replaced: Boolean = false) {
        if (value.packageName != PACKAGE) return
        val app = value.applicationContext ?: value
        context = app
        if (!receiverInstalled) {
            worker.execute {
                report(app, "entry=attached backend=lsp-in-process")
                // Register before the first theme read. A ROM denying either
                // observer keeps the previous resume-time read as a fallback.
                themeObserved = runCatching {
                    val resolver = app.contentResolver
                    resolver.registerContentObserver(Settings.System.getUriFor(HomeNativeSettings.HYPEROS_NIGHT_MODE),
                        false, themeObserver)
                    resolver.registerContentObserver(Settings.Secure.getUriFor("ui_night_mode"), false, themeObserver)
                    true
                }.getOrDefault(false)
            }
            receiverInstalled = true
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val b = intent.extras ?: return
                    if (b.getString(ConfigContract.KEY_PACKAGE) != PACKAGE || !b.containsKey(ConfigContract.KEY_REVISION)) return
                    val revision = b.getLong(ConfigContract.KEY_REVISION, -1L)
                    if (revision < 0L || !HookConfigReader.acceptPushedConfig(PACKAGE, GlassConfig.fromBundle(b),
                            revision = revision)) return
                    configChanged()
                }
            }, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE), ConfigContract.CONFIG_SYNC_PERMISSION,
                main, Context.RECEIVER_EXPORTED)
        }
        request(changed = replaced)
    }

    private fun configChanged() {
        attempts = 0
        if (busy) pendingConfig = true else request()
    }

    private fun request(changed: Boolean = false) {
        val app = context ?: return
        if (busy) {
            pendingChange = pendingChange || changed
            return
        }
        if (fatal != null) return
        main.removeCallbacks(retryRequest)
        busy = true
        worker.execute {
            var retry = false
            try {
                val config = HookConfigReader.readStartupConfig(app, PACKAGE)
                if (config == null) {
                    HookConfigReader.requestConfigSync(app, PACKAGE) { reply ->
                        if (reply != null && HookConfigReader.startupSnapshot(PACKAGE) != null) {
                            main.post { request(changed = true) }
                        }
                    }
                    retry = true
                } else if (!config.enabled && !nativeLoaded) {
                    // No staging, loading or startup probes for a disabled launcher.
                    settled = config
                } else {
                    val root = directory ?: stage(app).also { directory = it }
                    if (!nativeLoaded) { System.load(File(root, "libliquidtab_home_runtime.so").absolutePath); nativeLoaded = true }
                    // initialize() validates the loaded modules again on each real
                    // change. Once applied, do not enumerate all DSOs on every resume.
                    if (lastConfig == null && !HomeNativeRuntime.ready()) retry = true
                    else {
                        val values = HomeNativeSettings.values(config, HomeNativeSettings.isDark(app))
                        val apply = lastConfig?.contentEquals(values) != true
                        if (apply) {
                            val result = HomeNativeRuntime.apply(root.absolutePath, values)
                            check(result == "active" || result == "disabled") { result }
                            lastConfig = values
                            report(app, "active=${values[0]} liquid=${values[3]} backend=lsp-in-process generation=${root.name}")
                        }
                        // refresh() enqueues both a native frame and a semantic
                        // refresh. Preserve the startup probes and rebind on owner,
                        // theme or configuration changes, not each icon animation.
                        if (changed || apply) {
                            semanticAttempts = 0
                            semanticReady = false
                        }
                        if (values[0] == 1 && !semanticReady && semanticAttempts < 40) {
                            semanticReady = HomeNativeRuntime.refresh() != 0L
                            if (!semanticReady) { semanticAttempts++; retry = true }
                        }
                        if (values[0] == 0 || semanticReady) settled = config
                    }
                }
            } catch (error: Throwable) {
                fatal = error.toString(); report(app, "unavailable=$fatal")
                android.util.Log.e("LiquidTabHomeRuntime", "LSP initialization failed", error)
            } finally {
                main.post {
                    busy = false
                    // Once loaded, these process-wide callbacks can never enqueue
                    // work again. Keep the normal native capability retry path.
                    if (nativeLoaded && loadHooks.isNotEmpty()) {
                        for (hook in loadHooks) runCatching { hook.unhook() }
                        loadHooks.clear()
                    }
                    if (pendingChange || pendingConfig) {
                        val rebind = pendingChange
                        pendingChange = false
                        pendingConfig = false
                        request(changed = rebind)
                    } else if (retry && attempts++ < 120) main.postDelayed(retryRequest, 250)
                }
            }
        }
    }

    private fun stage(context: Context): File {
        val apk = File(XposedBridge.framework().moduleApplicationInfo.sourceDir)
        ZipFile(apk).use { zip ->
            val prefix = "assets/mi_home_inprocess/"
            val manifestBytes = zip.getInputStream(requireNotNull(zip.getEntry(prefix + "manifest.json"))).use { it.readBytes() }
            val manifest = JSONObject(manifestBytes.toString(Charsets.UTF_8))
            check(manifest.getString("backend") == "lsp-in-process")
            val root = File(context.codeCacheDir, "liquidtab-home/" + digest(manifestBytes).take(24)).apply { check(isDirectory || mkdirs()) }
            val files = manifest.getJSONArray("files"); check(files.length() == 10)
            for (i in 0 until files.length()) {
                val row = files.getJSONObject(i); val name = row.getString("name"); val hash = row.getString("sha256")
                check(name.matches(Regex("lib[A-Za-z0-9_]+\\.so")) && hash.matches(Regex("[a-f0-9]{64}")))
                val dest = File(root, name)
                if (dest.isFile) check(digest(dest.readBytes()) == hash)
                else {
                    val entry = requireNotNull(zip.getEntry(prefix + name)); check(entry.size in 4..8_388_608)
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }; check(digest(bytes) == hash)
                    dest.writeBytes(bytes); check(dest.setReadOnly())
                }
            }
            return root
        }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun report(context: Context, value: String) {
        android.util.Log.i("LiquidTabHomeRuntime", value)
        runCatching { File(context.getExternalFilesDir(null), "liquidtab-home-runtime.txt").writeText("pid=${android.os.Process.myPid()} $value\n") }
    }
}

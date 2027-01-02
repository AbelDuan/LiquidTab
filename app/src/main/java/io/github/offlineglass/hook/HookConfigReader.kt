package io.github.offlineglass.hook

import android.content.Context
import io.github.offlineglass.hook.compat.XposedBridge
import android.content.SharedPreferences
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.WeChatShortcut
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.GlassMaterialMode
import io.github.offlineglass.config.materialDefaultsFor
import io.github.offlineglass.config.withStoredSystemUiSettings
import io.github.offlineglass.config.SystemNavigationMode
import io.github.offlineglass.config.DESKTOP_WIDGET_SETTINGS_PACKAGE
import io.github.offlineglass.config.withDesktopWidgetAppearance
import io.github.offlineglass.config.assistantDesktopScalePercent
import io.github.offlineglass.config.assistantBackdropBlurPercent
import io.github.offlineglass.config.assistantWidgetTintPercent
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry

object HookConfigReader {
    private val committedConfigs = CommittedConfigStore<GlassConfig>()
    private var startupPreferenceStatus = "not-read"
    private var writtenStartupPreferenceStatus: String? = null

    // Route only through a resolved owner. The adapter itself is a process
    // singleton, but its pushed state can change on every read (e.g. preview).
    // Do not cache its result or share one package's value with an alias.
    private class Consumer(val owner: String, val adapter: io.github.offlineglass.hook.adapters.TargetAdapter?)
    @Volatile private var consumer: Consumer? = null
    private fun pushedConfig(packageName: String): GlassConfig? {
        val last = consumer
        val adapter = if (last?.owner == packageName) last.adapter else TargetAdapterRegistry.forPackage(packageName)
        return adapter?.pushedConfig() ?: committedConfigs.get(packageName)
    }

    // Separate from the compositor worker: slow provider IPC must not hold up frames.
    private val refreshExecutor = java.util.concurrent.ThreadPoolExecutor(
        0, 1, 10L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task ->
            Thread(task, "LiquidTab-Config").apply { isDaemon = true }
        },
    )
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val pendingReads = HashMap<String, MutableList<(GlassConfig?) -> Unit>>()

    // Best effort only. Startup decisions and hook installation never depend on
    // completion, even when a device refuses to create a worker thread.
    internal fun onStartupWorker(task: () -> Unit) {
        runCatching {
            refreshExecutor.execute {
                runCatching(task).onFailure { android.util.Log.w("LiquidTabStartup", "Preparation unavailable", it) }
            }
        }.onFailure { android.util.Log.w("LiquidTabStartup", "Worker unavailable", it) }
    }

    fun readFreshAsync(context: Context, packageName: String, complete: (GlassConfig?) -> Unit) {
        synchronized(pendingReads) {
            pendingReads[packageName]?.let { it.add(complete); return }
            pendingReads[packageName] = mutableListOf(complete)
        }
        val appContext = context.applicationContext ?: context
        refreshExecutor.execute {
            val value = runCatching {
                recentStartup(packageName) ?: readFresh(appContext, packageName)
            }.getOrNull()
            mainHandler.post {
                val callbacks = synchronized(pendingReads) {
                    pendingReads.remove(packageName)?.toList().orEmpty()
                }
                fun deliver(snapshot: GlassConfig?) {
                    callbacks.forEach { callback ->
                        runCatching { callback(snapshot) }.onFailure {
                            android.util.Log.w("LiquidTabConfig", "refresh callback failed", it)
                        }
                    }
                }
                val initial = pushedConfig(packageName) ?: value
                deliver(initial)
                requestConfigSync(appContext, packageName) { reply ->
                    if (reply != null && reply != initial) deliver(reply)
                }
            }
        }
    }

    private data class Cached(val packageName: String, val config: GlassConfig, val time: Long)
    @Volatile private var cached: Cached? = null
    private class ProviderEntry(val owner: String, val id: Long, val revision: Long, val value: GlassConfig)
    @Volatile private var providerEntry: ProviderEntry? = null

    /** Read an available snapshot without polling the provider or disk. */
    fun cachedSnapshot(packageName: String): GlassConfig? =
        pushedConfig(packageName) ?: cached?.takeIf { it.packageName == packageName }?.config

    /**
     * When the module's SettingsProvider is not running (the usual case for a
     * hooked target app), every poll first pays a failing resolver IPC and
     * then falls back to a full XSharedPreferences disk read + XML parse on
     * the UI thread. GlassHostLayout polls once per second from onPreDraw,
     * so back off after a provider failure and serve the last fallback value
     * from memory until the backoff window expires.
     */
    @Volatile private var providerFailedAt = 0L
    @Volatile private var fallbackCache: Cached? = null

    /**
     * Process-load gate for the per-app master switch. This is intentionally
     * evaluated before any target-specific method hook is installed: a
     * disabled app must run with its completely native navigation and layout,
     * not merely with the GlassHost hidden after mutations have begun.
     */
    fun isAppEnabledAtProcessLoad(packageName: String): Boolean =
        startupSnapshot(packageName)?.enabled == true

    /** Only real snapshots may decide cold-start hooks; never promote defaults. */
    fun startupSnapshot(packageName: String): GlassConfig? =
        if (committedConfigs.hasVerifiedRevision(packageName)) committedConfigs.get(packageName)?.also {
            io.github.offlineglass.rendering.GlassEdgeHighlight.transparency = it.highlightTransparency
        } else null

    /** Worker-only fast path for live-rebindable screens. A normal provider check must follow. */
    internal fun primeStartupSnapshot(packageName: String): GlassConfig? {
        check(!android.os.Looper.getMainLooper().isCurrentThread)
        startupSnapshot(packageName)?.let { return it }
        readThroughLsposed(packageName, commitStartup = true)
        return startupSnapshot(packageName)
    }

    fun readStartupConfig(context: Context, packageName: String): GlassConfig? {
        startupSnapshot(packageName)?.let { return it }
        val now = System.currentTimeMillis()
        if (now - providerFailedAt >= PROVIDER_FAILURE_BACKOFF_MS) {
            if (readThroughProvider(context, packageName, startup = true) != null) return startupSnapshot(packageName)
            providerFailedAt = now
        }
        // The module now exports this exact preferences file through LSPosed.
        // All targets must be able to use it, not only adapters with a former opt-in.
        readThroughLsposed(packageName, commitStartup = true)
        if (writtenStartupPreferenceStatus != startupPreferenceStatus) {
            writtenStartupPreferenceStatus = startupPreferenceStatus
            val report = "time=${System.currentTimeMillis()} pid=${android.os.Process.myPid()} pkg=$packageName $startupPreferenceStatus\n"
            android.util.Log.i("LiquidTabStartup", report.trim())
            val dedicated = TargetAdapterRegistry.forPackage(packageName)?.acceptsVersionedStartupPreferences == true
            val app = context.applicationContext ?: context
            onStartupWorker {
                val directory = app.getExternalFilesDir(null) ?: return@onStartupWorker
                runCatching { java.io.File(directory, "startup_preferences_status.txt").writeText(report) }
                if (dedicated) java.io.File(directory, "dy_startup_preferences_status.txt").writeText(report)
            }
        }
        return startupSnapshot(packageName)
    }

    fun read(context: Context, packageName: String): GlassConfig {
        pushedConfig(packageName)?.let {
            requestConfigSync(context, packageName)
            return it
        }
        val now = System.currentTimeMillis()
        cached?.takeIf { it.packageName == packageName && now - it.time < 2_000L }?.let {
            return it.config
        }

        val value = readCurrent(context, packageName)
        io.github.offlineglass.rendering.GlassEdgeHighlight.transparency = value.highlightTransparency
        cached = Cached(packageName, value, now)
        return value
    }

    /** Bypasses the short process-local cache for an already attached glass host. */
    fun readFresh(context: Context, packageName: String): GlassConfig {
        val value = readCurrent(context, packageName)
        // A successful provider call already obtained the ordered receiver's snapshot.
        requestConfigSync(context, packageName)
        io.github.offlineglass.rendering.GlassEdgeHighlight.transparency = value.highlightTransparency
        cached = Cached(packageName, value, System.currentTimeMillis())
        return value
    }

    fun acceptPushedConfig(packageName: String, config: GlassConfig, transient: Boolean = false,
        revision: Long = -1L): Boolean =
        acceptSnapshot(packageName, config, transient, revision, committedConfigs.beginRead())

    @Synchronized
    // Project only runtime copies. Keep the user's preference intact for a return
    // to the classic lens, and leave the two independent system materials alone.
    private fun GlassConfig.forRenderer(packageName: String): GlassConfig {
        if (!postureEffectsEnabled || (liquidGlassEnabled && !solidBarEnabled && !glassmioEnabled) ||
            io.github.offlineglass.config.GlassMaterialMode.usesIndependentSettings(packageName)) return this
        return copy(postureEffectsEnabled = false)
    }

    private fun acceptSnapshot(packageName: String, config: GlassConfig, transient: Boolean,
        revision: Long, sequence: Long, normalizedReply: Boolean = false): Boolean {
        val spec = AppCatalog.forPackage(packageName) ?: return false
        if (!committedConfigs.markRead(packageName, sequence, revision, transient)) return false
        // Only the two replies below have both checked the exact owner and
        // passed GlassConfig.fromBundle, which already normalized for it.
        val value = (if (normalizedReply) config else config.normalized(packageName)).forRenderer(packageName)
        if (!transient && !committedConfigs.acceptVersioned(packageName, value, revision)) return false
        // A push (including temporary preview) invalidates a conditional poll
        // even when the persisted revision did not advance.
        if (providerEntry?.owner == packageName) providerEntry = null
        io.github.offlineglass.rendering.GlassEdgeHighlight.transparency = value.highlightTransparency
        // Adapter-owned storage is optional, not a prerequisite for accepting
        // a committed module snapshot. Otherwise most adapters discarded the
        // push here and the next poll/rebind restored an older fallback value.
        val route = consumer?.takeIf { it.owner == packageName }
            ?: Consumer(packageName, TargetAdapterRegistry.forSpec(spec)).also { consumer = it }
        route.adapter?.acceptPushedConfig(value)
        val snapshot = Cached(packageName, value, System.currentTimeMillis())
        cached = snapshot
        fallbackCache = snapshot
        return true
    }

    // A provider result and an ordered reply both come from LocalSettings.configSnapshot.
    // Track freshness only, never a second copy of the configuration. Only a successful
    // startup GET can cover the first asynchronous poll, never the startup gate itself.
    private class SyncWindow(val at: Long, val provider: Boolean = false, val startup: Boolean = false) {
        val sequence = if (provider) 0L else committedConfigs.beginRead()
        var callbacks: MutableList<(GlassConfig?) -> Unit>? = if (provider) null else ArrayList()
        var confirmedAt: Long? = if (provider) at else null
    }
    private val syncWindows = HashMap<String, SyncWindow>()

    private fun recentStartup(packageName: String): GlassConfig? {
        val window = synchronized(syncWindows) { syncWindows[packageName] } ?: return null
        if (!window.startup || android.os.SystemClock.uptimeMillis() - window.at >= FIRST_POLL_MS) return null
        return pushedConfig(packageName)
    }

    // Only passive GlassHost polling may join a recently completed GET. A
    // resume, explicit refresh or missed push still uses readFreshAsync.
    // A window exists only after the provider package and revision passed
    // validation. Always read the live value so an intervening push wins.
    internal fun recentHostPoll(packageName: String): GlassConfig? {
        val window = synchronized(syncWindows) { syncWindows[packageName] } ?: return null
        if (!window.provider) return null
        val age = android.os.SystemClock.uptimeMillis() - window.at
        if (age >= (if (window.startup) FIRST_POLL_MS else FIRST_POLL_MS / 2)) return null
        return pushedConfig(packageName)
    }

    private val hostRequests = HashSet<String>()

    // Host registration and activity resume often coincide. Join the ordered
    // request (or recent provider result) and publish only for missed replies.
    internal fun requestHostSync(context: Context, complete: (GlassConfig?) -> Unit) {
        val pkg = context.packageName
        val app = context.applicationContext ?: context
        requestConfigSync(app, pkg) { snapshot ->
            val confirmed = synchronized(syncWindows) { syncWindows[pkg]?.confirmedAt }
            if (snapshot == null || confirmed == null ||
                android.os.SystemClock.uptimeMillis() - confirmed >= FIRST_POLL_MS) {
                requestHostBroadcast(app, pkg)
            }
            complete(snapshot)
        }
    }

    private fun requestHostBroadcast(context: Context, pkg: String) {
        if (!synchronized(hostRequests) { hostRequests.add(pkg) }) return
        runCatching {
            refreshExecutor.execute {
                try {
                    context.sendBroadcast(android.content.Intent(ConfigContract.ACTION_CONFIG_REQUEST)
                        .setComponent(android.content.ComponentName(MODULE_PACKAGE,
                            "$MODULE_PACKAGE.config.ConfigRequestReceiver"))
                        .putExtra(ConfigContract.EXTRA_REQUEST_PACKAGE, pkg))
                } catch (error: Throwable) {
                    android.util.Log.w("LiquidTabConfig", "host recovery failed pkg=$pkg", error)
                } finally {
                    mainHandler.post { synchronized(hostRequests) { hostRequests.remove(pkg) } }
                }
            }
        }.onFailure {
            synchronized(hostRequests) { hostRequests.remove(pkg) }
            android.util.Log.w("LiquidTabConfig", "host recovery unavailable pkg=$pkg", it)
        }
    }
    private fun deliverSync(packageName: String, request: SyncWindow, confirmed: Boolean = false) {
        val callbacks = synchronized(syncWindows) {
            if (syncWindows[packageName] !== request) return
            val pending = request.callbacks ?: return
            if (confirmed) request.confirmedAt = android.os.SystemClock.uptimeMillis()
            request.callbacks = null
            pending
        }
        callbacks.forEach { deliverSnapshot(packageName, it) }
    }

    // A recycled host must not prevent live sibling hosts getting their reply.
    private fun deliverSnapshot(packageName: String, complete: (GlassConfig?) -> Unit) {
        runCatching { complete(pushedConfig(packageName)) }.onFailure {
            android.util.Log.w("LiquidTabConfig", "sync callback failed pkg=$packageName", it)
        }
    }
    /** Explicit ordered request: recover a missed push without toggling UI settings. */
    fun requestConfigSync(context: Context, packageName: String,
        complete: ((GlassConfig?) -> Unit)? = null) {
        if (consumer?.owner != packageName && AppCatalog.forPackage(packageName) == null) return
        // Reserve under a short lock. Binder must not block reads, pushes or other packages.
        val request = synchronized(syncWindows) {
            val now = android.os.SystemClock.uptimeMillis()
            val previous = syncWindows[packageName]
            if (previous != null && now - previous.at < SYNC_INTERVAL_MS) {
                if (complete != null) {
                    val pending = previous.callbacks
                    if (pending != null) pending.add(complete)
                    else mainHandler.post { deliverSnapshot(packageName, complete) }
                }
                return
            }
            previous?.callbacks = null
            SyncWindow(now).also {
                if (complete != null) it.callbacks?.add(complete)
                syncWindows[packageName] = it
            }
        }
        val app = context.applicationContext ?: context
        // A committed read can return immediately. Reserve the request above
        // before queuing it so sibling hosts never enqueue duplicate IPC.
        // The result receiver still runs on mainHandler, including UI callbacks.
        if (android.os.Looper.myLooper() == mainHandler.looper &&
            pushedConfig(packageName) != null) {
            runCatching {
                refreshExecutor.execute {
                    if (synchronized(syncWindows) { syncWindows[packageName] === request })
                        sendConfigSync(app, packageName, request)
                }
            }.onSuccess { return }
        }
        sendConfigSync(app, packageName, request)
    }

    private fun sendConfigSync(app: Context, packageName: String, request: SyncWindow) {
        runCatching {
            app.sendOrderedBroadcast(android.content.Intent(ConfigContract.ACTION_CONFIG_REQUEST)
                .setComponent(android.content.ComponentName(MODULE_PACKAGE,
                    "$MODULE_PACKAGE.config.ConfigRequestReceiver"))
                .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND or
                    android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra(ConfigContract.EXTRA_REQUEST_PACKAGE, packageName), null,
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                        if (synchronized(syncWindows) { syncWindows[packageName] !== request }) return
                        val reply = getResultExtras(false)
                        if (reply == null || resultCode != android.app.Activity.RESULT_OK ||
                            reply.getString(ConfigContract.KEY_PACKAGE) != packageName) {
                            deliverSync(packageName, request)
                            return
                        }
                        val revision = reply.getLong(ConfigContract.KEY_REVISION, -1L)
                        if (revision < 0L || !reply.containsKey(ConfigContract.KEY_ENABLED)) {
                            deliverSync(packageName, request)
                            return
                        }
                        val result = runCatching {
                            acceptSnapshot(packageName, GlassConfig.fromBundle(reply), false, revision, request.sequence, normalizedReply = true)
                        }.onFailure { android.util.Log.w("LiquidTabConfig", "invalid reply pkg=$packageName", it) }
                        // A superseding revision already has the authoritative value.
                        deliverSync(packageName, request, confirmed = result.getOrNull() == true)
                    }
                }, mainHandler, android.app.Activity.RESULT_CANCELED, null, null)
        }.onFailure {
            android.util.Log.w("LiquidTabConfig", "sync request failed pkg=$packageName", it)
            mainHandler.post { deliverSync(packageName, request) }
        }
    }

    /**
     * Reads current config — prefers the module's exported SettingsProvider
     * and falls back to XSharedPreferences.
     *
     * LocalSettings exports the writer through xposedsharedprefs and imports
     * existing CE/DE settings by revision. Validated framework reads can decide
     * startup when target-package visibility or background policy blocks IPC.
     */
    private fun readCurrent(context: Context, packageName: String): GlassConfig {
        // Always give authoritative IPC a chance to advance the revision.
        // Only the disk/default fallback is subordinate to a committed push.
        val polled = readUnpushedCurrent(context, packageName)
        return pushedConfig(packageName) ?: polled
    }

    private fun readUnpushedCurrent(context: Context, packageName: String): GlassConfig {
        val now = System.currentTimeMillis()
        if (AppCatalog.forPackage(packageName) != null &&
            now - providerFailedAt >= PROVIDER_FAILURE_BACKOFF_MS
        ) {
            val viaProvider = readThroughProvider(context, packageName)
            if (viaProvider != null) {
                providerFailedAt = 0L
                return viaProvider
            }
            providerFailedAt = now
            XposedBridge.log(
                "[OfflineGlass][CfgDiag] provider unavailable for $packageName, " +
                    "falling back to XSharedPreferences",
            )
        }
        fallbackCache?.takeIf {
            it.packageName == packageName && now - it.time < PROVIDER_FAILURE_BACKOFF_MS
        }?.let { return it.config }
        val value = readThroughLsposed(packageName, commitStartup = true) ?: pushedConfig(packageName)
            ?: GlassConfig(enabled = false, liquidGlassEnabled = false)
        XposedBridge.log(
            "[OfflineGlass][CfgDiag] lsposed read for $packageName: blur=${value.blurRadius} " +
                "liquid=${value.liquidGlassEnabled} enabled=${value.enabled}",
        )
        fallbackCache = Cached(packageName, value, now)
        return value
    }

    private fun readThroughProvider(context: Context, packageName: String, startup: Boolean = false): GlassConfig? {
        val sequence = committedConfigs.beginRead()
        val previous = synchronized(syncWindows) { syncWindows[packageName] }
        val result = runCatching {
            val known = providerEntry?.takeIf {
                !startup && it.owner == packageName && pushedConfig(packageName) === it.value
            }
            val request = known?.let {
                android.os.Bundle().apply {
                    putLong(ConfigContract.KEY_PROVIDER_ENTRY, it.id)
                    putBoolean(ConfigContract.KEY_SYSTEM_DARK, it.value.systemDark)
                }
            }
            val bundle = context.contentResolver.call(
                ConfigContract.URI,
                ConfigContract.METHOD_GET,
                packageName,
                request,
            )
            if (bundle == null) {
                XposedBridge.log("[OfflineGlass][CfgDiag] provider call returned null bundle")
                return@runCatching null
            }
            if (bundle.getString(ConfigContract.KEY_PACKAGE) != packageName) {
                XposedBridge.log(
                    "[OfflineGlass][CfgDiag] provider package mismatch: " +
                        bundle.getString(ConfigContract.KEY_PACKAGE),
                )
                return@runCatching null
            }
            if (!bundle.containsKey(ConfigContract.KEY_REVISION)) return@runCatching null
            val revision = bundle.getLong(ConfigContract.KEY_REVISION, -1L)
            if (revision < 0L) return@runCatching null
            val id = bundle.getLong(ConfigContract.KEY_PROVIDER_ENTRY, 0L)
            val unchanged = bundle.getBoolean(ConfigContract.KEY_PROVIDER_UNCHANGED, false)
            val parsed = if (unchanged) {
                // A short reply must never enter fromBundle (missing settings
                // would be interpreted as defaults). An intervening push wins.
                if (known == null || id != known.id || revision != known.revision ||
                    !bundle.containsKey(ConfigContract.KEY_SYSTEM_DARK) ||
                    bundle.getBoolean(ConfigContract.KEY_SYSTEM_DARK) != known.value.systemDark)
                    return@runCatching null
                synchronized(this@HookConfigReader) {
                    if (providerEntry !== known ||
                        !committedConfigs.markRead(packageName, sequence, revision, false))
                        return@runCatching pushedConfig(packageName)
                }
                known.value
            } else {
                if (!bundle.containsKey(ConfigContract.KEY_ENABLED)) return@runCatching null
                GlassConfig.fromBundle(bundle).forRenderer(packageName)
            }
            val accepted = unchanged || synchronized(this@HookConfigReader) {
                val committed = acceptSnapshot(packageName, parsed, false, revision, sequence, normalizedReply = true)
                if (committed && id != 0L && revision > 0L) {
                    providerEntry = ProviderEntry(packageName, id, revision, parsed)
                }
                committed
            }
            if (accepted && revision >= 0L) {
                synchronized(syncWindows) {
                    val now = android.os.SystemClock.uptimeMillis()
                    val current = syncWindows[packageName]
                    if (current?.callbacks == null || now - current.at >= SYNC_INTERVAL_MS) {
                        current?.callbacks = null
                        syncWindows[packageName] = SyncWindow(now, provider = true, startup = startup)
                    }
                }
            }
            // Per-second success logs can wake both logd and the framework
            // logger during transitions. Keep source changes and failures.
            if (startup || previous?.provider != true) {
                android.util.Log.i("LiquidTabStartup", "SOURCE provider pkg=$packageName revision=$revision")
                XposedBridge.log(
                    "[OfflineGlass][CfgDiag] provider read for $packageName: " +
                        "blur=${parsed.blurRadius} enabled=${parsed.enabled}",
                )
            }
            parsed
        }.onFailure {
            XposedBridge.log("[OfflineGlass][CfgDiag] provider call threw: $it")
        }.getOrNull()
        if (result == null && previous?.provider == true) synchronized(syncWindows) {
            // A failed refresh must still be able to use the ordered recovery path.
            if (syncWindows[packageName] === previous) syncWindows.remove(packageName)
        }
        return result
    }

    fun reportActive(context: Context, packageName: String) {
        // Deliberately no cross-package provider wake-up on HyperOS. Settings are
        // reloaded from XSharedPreferences whenever the target process restarts.
    }

    private fun readThroughLsposed(packageName: String, commitStartup: Boolean = false): GlassConfig? = runCatching {
        val sequence = if (commitStartup) committedConfigs.beginRead() else 0L
        val p = io.github.offlineglass.hook.compat.XposedBridge.framework().getRemotePreferences(PREF_FILE)
        // XSharedPreferences may return an empty map without throwing when CE
        // preferences are unreadable. Such a read is not a factory-default choice.
        if (!p.contains("revision")) {
            if (commitStartup) startupPreferenceStatus = "unreadable-or-no-revision"
            return@runCatching null
        }
        val revision = p.getLong("revision", -1L)
        if (revision < 0L) {
            if (commitStartup) startupPreferenceStatus = "invalid-revision=$revision"
            return@runCatching null
        }
        if (!StartupPreferencesPolicy.usable(true, revision,
                p.contains(ConfigContract.KEY_LIQUID_GLASS_ENABLED))) {
            if (commitStartup) startupPreferenceStatus = "incomplete-global-settings revision=$revision"
            return@runCatching null
        }
        val global = readConfig(p, GLOBAL, GlassConfig())
            .copy(
                liquidGlassEnabled = p.getBoolean(ConfigContract.KEY_LIQUID_GLASS_ENABLED, true),
                solidBarEnabled = p.getBoolean(ConfigContract.KEY_SOLID_BAR_ENABLED, false),
                outlineEnabled = p.getBoolean(ConfigContract.KEY_OUTLINE_ENABLED, true),
            )
        val spec = AppCatalog.forPackage(packageName)
        val canonicalPackage = spec?.packageName ?: packageName
        // An absent app key means the module's own default (enabled), exactly
        // as LocalSettings.configFor does. Do not strand newly adapted apps.
        val independentMaterial = GlassMaterialMode.usesIndependentSettings(canonicalPackage)
        val defaults = global.materialDefaultsFor(canonicalPackage).copy(
            iconOnly = (spec?.defaultIconOnly == true) || global.iconOnly,
            hiddenMask = global.hiddenMask or (spec?.defaultHiddenMask ?: 0),
            customAccentColor = spec?.defaultAccentColor ?: global.customAccentColor,
            detachedPublish = (spec?.defaultDetachedPublish == true) || global.detachedPublish,
        )
        val config = if (p.getBoolean("appcfg_${canonicalPackage}_override", false)) {
            readConfig(p, "appcfg_${canonicalPackage}_", defaults)
        } else {
            defaults
        }
        val systemUi = canonicalPackage == "com.android.systemui"
        val scoped = config.copy(
            enabled = p.getBoolean("app_$canonicalPackage", ConfigContract.defaultAppEnabled(canonicalPackage)),
            blurRadius = if (independentMaterial) config.blurRadius else global.blurRadius,
            cornerRadiusPercent = 50f,
            cornerSmoothing = if (systemUi) config.cornerSmoothing else global.cornerSmoothing,
            glassmioEnabled = global.glassmioEnabled && !independentMaterial && global.liquidGlassEnabled && !global.solidBarEnabled,
            barHeight = if (global.glassmioEnabled && !independentMaterial && global.liquidGlassEnabled && !global.solidBarEnabled)
                global.glasmioBarHeight else global.barHeight,
            glasmioBarHeight = global.glasmioBarHeight,
            glasmioTransparency = global.glasmioTransparency,
            glasmioDiffusionFill = global.glasmioDiffusionFill,
            glasmioBlendWeight = global.glasmioBlendWeight,
            glasmioDarkRollOff = global.glasmioDarkRollOff,
            glasmioBlurRadius = global.glasmioBlurRadius,
            fullBarSideMarginPercent = global.fullBarSideMarginPercent,
            bottomBarMarginPercent = global.bottomBarMarginPercent,
            feedScrollCollapse = global.feedScrollCollapse,
            lightAlpha = if (systemUi) config.lightAlpha else global.lightAlpha,
            darkAlpha = if (systemUi) config.darkAlpha else global.darkAlpha,
            darkBarHighlightStrength = global.darkBarHighlightStrength,
            highlightTransparency = global.highlightTransparency,
        ).normalized(canonicalPackage).forRenderer(canonicalPackage)
        val value = if (canonicalPackage == io.github.offlineglass.hook.adapters.personalassistant.AssistantGlass.PACKAGE) {
            val desktop = DESKTOP_WIDGET_SETTINGS_PACKAGE
            val defaults = global.materialDefaultsFor(desktop)
            val home = if (p.getBoolean("appcfg_${desktop}_override", false)) {
                readConfig(p, "appcfg_${desktop}_", defaults)
            } else defaults
            scoped.copy(assistantBackdropBlurPercent = p.assistantBackdropBlurPercent(),
                assistantDesktopScalePercent = p.assistantDesktopScalePercent(), assistantWidgetTintPercent = p.assistantWidgetTintPercent())
                .withDesktopWidgetAppearance(home.normalized(desktop))
        } else scoped
        if (commitStartup) {
            // A framework mirror can be republished between two field reads.
            // Do not release a mixed payload under the original revision.
            if (p.getLong("revision", -1L) != revision) {
                startupPreferenceStatus = "revision-changed-during-read"
                return@runCatching null
            }
            val accepted = acceptSnapshot(packageName, value, false, revision, sequence)
            startupPreferenceStatus = "accepted=$accepted revision=$revision enabled=${value.enabled} " +
                "detached=${value.detachedPublish} blur=${value.blurRadius} classic=${value.classicNavigation}"
        }
        value
    }.onFailure {
        if (commitStartup) startupPreferenceStatus = "error=${it.javaClass.name}:${it.message}"
        android.util.Log.w("LiquidTabStartup", "Preferences unavailable pkg=$packageName", it)
    }
        .getOrNull()

    private fun readConfig(p: SharedPreferences, prefix: String, defaults: GlassConfig): GlassConfig = GlassConfig(
        postureEffectsEnabled = p.getBoolean(GLOBAL + ConfigContract.KEY_POSTURE_EFFECTS, true),
        indicatorInteractionLightEnabled = p.getBoolean(GLOBAL + ConfigContract.KEY_INDICATOR_INTERACTION_LIGHT, true),
        simplifyTabSwitch = p.getBoolean(GLOBAL + ConfigContract.KEY_SIMPLIFY_TAB_SWITCH, true),
        liquidViscosity = p.getFloat(GLOBAL + ConfigContract.KEY_LIQUID_VISCOSITY, 25f),
        refractionStrength = p.getFloat(GLOBAL + ConfigContract.KEY_REFRACTION_STRENGTH, 100f),
        flowHorizontalStrength = p.getFloat(GLOBAL + ConfigContract.KEY_FLOW_HORIZONTAL, 100f),
        flowVerticalStrength = p.getFloat(GLOBAL + ConfigContract.KEY_FLOW_VERTICAL, 100f),
        classicNavigation = false,
        bottomBarIconOnly = p.getBoolean(GLOBAL + ConfigContract.KEY_BOTTOM_BAR_ICON_ONLY, false),
        topGradientBlurEnabled = p.getBoolean(GLOBAL + ConfigContract.KEY_TOP_GRADIENT_BLUR_ENABLED, false),
        enabled = defaults.enabled,
        themeMode = p.getInt(prefix + ConfigContract.KEY_THEME_MODE, defaults.themeMode),
        tabWidth = p.getFloat(prefix + ConfigContract.KEY_TAB_WIDTH, defaults.tabWidth),
        bottomPadding = p.getFloat(prefix + ConfigContract.KEY_BOTTOM_PADDING, defaults.bottomPadding),
        blurRadius = p.getFloat(prefix + ConfigContract.KEY_BLUR_RADIUS, defaults.blurRadius),
        homeShortcutBlurRadius = p.getFloat(prefix + ConfigContract.KEY_HOME_SHORTCUT_BLUR_RADIUS, defaults.homeShortcutBlurRadius),
        homeShortcutGlassBlurRadius = p.getFloat(prefix + ConfigContract.KEY_HOME_SHORTCUT_GLASS_BLUR_RADIUS, defaults.homeShortcutGlassBlurRadius),
        homeMenuTintOpacity = p.getFloat(prefix + ConfigContract.KEY_HOME_MENU_TINT_OPACITY, defaults.homeMenuTintOpacity),
        homeMenuDimAmount = p.getFloat(prefix + ConfigContract.KEY_HOME_MENU_DIM_AMOUNT, defaults.homeMenuDimAmount),
        homeLiquidGlassEnabled = p.getBoolean(prefix + ConfigContract.KEY_HOME_LIQUID_GLASS_ENABLED, defaults.homeLiquidGlassEnabled),
        homeGlasmioEnabled = p.getBoolean(prefix + ConfigContract.KEY_HOME_GLASMIO_ENABLED, defaults.homeGlasmioEnabled),
        homeGlasmioDiffusion = p.getFloat(prefix + ConfigContract.KEY_HOME_GLASMIO_DIFFUSION, defaults.homeGlasmioDiffusion),
        homeDockEnabled = p.getBoolean(prefix + ConfigContract.KEY_HOME_DOCK_ENABLED, defaults.homeDockEnabled),
        homeNativeDockBlur = p.getFloat(prefix + ConfigContract.KEY_HOME_NATIVE_DOCK_BLUR, defaults.homeNativeDockBlur),
        homeNativeFolderBlur = p.getFloat(prefix + ConfigContract.KEY_HOME_NATIVE_FOLDER_BLUR, defaults.homeNativeFolderBlur),
        homeNativeWidgetBlur = p.getFloat(prefix + ConfigContract.KEY_HOME_NATIVE_WIDGET_BLUR, defaults.homeNativeWidgetBlur),
        homeDockHeightPercent = p.getFloat(prefix + ConfigContract.KEY_HOME_DOCK_HEIGHT_PERCENT, defaults.homeDockHeightPercent),
        homeGlassTintOpacity = p.getFloat(prefix + ConfigContract.KEY_HOME_GLASS_TINT_OPACITY, defaults.homeGlassTintOpacity),
        homeWidgetTintStrength = p.getFloat(prefix + ConfigContract.KEY_HOME_WIDGET_TINT_STRENGTH, defaults.homeWidgetTintStrength),
        homeGlassBlurRadius = p.getFloat(prefix + ConfigContract.KEY_HOME_GLASS_BLUR_RADIUS, defaults.homeGlassBlurRadius),
        homeDockRadiusPercent = p.getFloat(prefix + ConfigContract.KEY_HOME_DOCK_RADIUS_PERCENT, defaults.homeDockRadiusPercent),
        homeLargeFolderRadiusPercent = p.getFloat(prefix + ConfigContract.KEY_HOME_LARGE_FOLDER_RADIUS_PERCENT, defaults.homeLargeFolderRadiusPercent),
        homeDockMarginPercent = p.getFloat(prefix + ConfigContract.KEY_HOME_DOCK_MARGIN_PERCENT, defaults.homeDockMarginPercent),
        homeGlassRefractionPercent = p.getFloat(prefix + ConfigContract.KEY_HOME_GLASS_REFRACTION_PERCENT, p.getFloat(prefix + ConfigContract.KEY_HOME_FOLDER_REFRACTION_PERCENT, defaults.homeGlassRefractionPercent)),
        cornerRadiusPercent = p.getFloat(prefix + ConfigContract.KEY_CORNER_RADIUS_PERCENT, defaults.cornerRadiusPercent),
        cornerSmoothing = p.getFloat(prefix + ConfigContract.KEY_CORNER_SMOOTHING, defaults.cornerSmoothing),
        barHeight = p.getFloat(prefix + ConfigContract.KEY_BAR_HEIGHT, defaults.barHeight),
        glasmioBarHeight = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_BAR_HEIGHT, defaults.glasmioBarHeight),
        glasmioTransparency = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_TRANSPARENCY, defaults.glasmioTransparency),
        glasmioDiffusionFill = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_DIFFUSION_FILL, defaults.glasmioDiffusionFill),
        glasmioBlendWeight = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_BLEND_WEIGHT, defaults.glasmioBlendWeight),
        glasmioDarkRollOff = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_DARK_ROLL_OFF, defaults.glasmioDarkRollOff),
        glasmioBlurRadius = p.getFloat(GLOBAL + ConfigContract.KEY_GLASMIO_BLUR_RADIUS, defaults.glasmioBlurRadius),
        fullBarSideMarginPercent = p.getFloat(GLOBAL + ConfigContract.KEY_FULL_BAR_SIDE_MARGIN_PERCENT, 100f),
        bottomBarMarginPercent = p.getFloat(GLOBAL + ConfigContract.KEY_BOTTOM_BAR_MARGIN_PERCENT, 100f),
        lightAlpha = p.getFloat(prefix + ConfigContract.KEY_LIGHT_ALPHA, defaults.lightAlpha),
        darkAlpha = p.getFloat(prefix + ConfigContract.KEY_DARK_ALPHA, defaults.darkAlpha),
        darkBarHighlightStrength = p.getFloat(prefix + ConfigContract.KEY_DARK_BAR_HIGHLIGHT_STRENGTH, defaults.darkBarHighlightStrength),
        highlightTransparency = p.getFloat(prefix + ConfigContract.KEY_HIGHLIGHT_TRANSPARENCY, defaults.highlightTransparency),
        iconScale = p.getFloat(prefix + ConfigContract.KEY_ICON_SCALE, defaults.iconScale),
        textSize = p.getFloat(prefix + ConfigContract.KEY_TEXT_SIZE, defaults.textSize),
        iconOnly = p.getBoolean(prefix + ConfigContract.KEY_ICON_ONLY, defaults.iconOnly),
        entryOrder = p.getString(prefix + ConfigContract.KEY_ENTRY_ORDER, "").orEmpty(),
        hiddenMask = p.getInt(prefix + ConfigContract.KEY_HIDDEN_MASK, defaults.hiddenMask),
        showPostButton = p.getBoolean(prefix + ConfigContract.KEY_SHOW_POST, defaults.showPostButton),
        detachedPublish = p.getBoolean(prefix + ConfigContract.KEY_DETACHED_PUBLISH, defaults.detachedPublish),
        meituanDetachedXiaotuan = p.getBoolean(prefix + ConfigContract.KEY_MEITUAN_DETACHED_XIAOTUAN, defaults.meituanDetachedXiaotuan),
        bilibiliInDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_BILIBILI_IN_DETACHED_SEARCH, defaults.bilibiliInDetachedSearch),
        bilibiliDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_BILIBILI_DETACHED_SEARCH, defaults.bilibiliDetachedSearch),
        bilibiliInVideoAmbient = p.getBoolean(prefix + ConfigContract.KEY_BILIBILI_IN_VIDEO_AMBIENT, defaults.bilibiliInVideoAmbient),
        bilibiliVideoAmbient = p.getBoolean(prefix + ConfigContract.KEY_BILIBILI_VIDEO_AMBIENT, defaults.bilibiliVideoAmbient),
        hongguoDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_HONGGUO_DETACHED_SEARCH, defaults.hongguoDetachedSearch),
        hongguoAutoCollapse = p.getBoolean(prefix + ConfigContract.KEY_HONGGUO_AUTO_COLLAPSE, defaults.hongguoAutoCollapse),
        hongguoCollapseSeconds = p.getInt(prefix + ConfigContract.KEY_HONGGUO_COLLAPSE_SECONDS, defaults.hongguoCollapseSeconds),
        douyinDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_DOUYIN_DETACHED_SEARCH, defaults.douyinDetachedSearch),
        tiktokDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_TIKTOK_DETACHED_SEARCH, defaults.tiktokDetachedSearch),
        xhsScrollCollapse = p.getBoolean(prefix + ConfigContract.KEY_XHS_SCROLL_COLLAPSE, defaults.xhsScrollCollapse),
        feedScrollCollapse = p.getBoolean(prefix + ConfigContract.KEY_FEED_SCROLL_COLLAPSE, defaults.feedScrollCollapse),
        douyinAutoCollapse = p.getBoolean(prefix + ConfigContract.KEY_DOUYIN_AUTO_COLLAPSE, defaults.douyinAutoCollapse),
        horizontalFeedActions = p.getBoolean(prefix + ConfigContract.KEY_HORIZONTAL_FEED_ACTIONS, defaults.horizontalFeedActions),
        douyinCollapseSeconds = p.getInt(prefix + ConfigContract.KEY_DOUYIN_COLLAPSE_SECONDS, defaults.douyinCollapseSeconds),
        xhsDetachedSearch = p.getBoolean(prefix + ConfigContract.KEY_XHS_DETACHED_SEARCH, defaults.xhsDetachedSearch),
        weiboHomeTopBar = p.getBoolean(prefix + ConfigContract.KEY_WEIBO_HOME_TOP_BAR, defaults.weiboHomeTopBar),
        glassmioEnabled = p.getBoolean(ConfigContract.KEY_GLASSMIO, false),
        managerLanguage = io.github.offlineglass.config.ManagerLanguage.fromValue(
            p.getString(ConfigContract.KEY_MANAGER_LANGUAGE, null)),
        managerEnglishNavigationLabels = if (p.contains(ConfigContract.KEY_MANAGER_LANGUAGE))
            io.github.offlineglass.config.ManagerLanguage.fromValue(p.getString(ConfigContract.KEY_MANAGER_LANGUAGE, null)) ==
                io.github.offlineglass.config.ManagerLanguage.ENGLISH
        else p.getBoolean(GLOBAL + ConfigContract.KEY_MANAGER_ENGLISH_LABELS, false),
        tiktokPinnedTabs = p.getString(prefix + ConfigContract.KEY_TIKTOK_PINNED_TABS, defaults.tiktokPinnedTabs).orEmpty(),
        douyinPinnedTabs = p.getString(prefix + ConfigContract.KEY_DOUYIN_PINNED_TABS, defaults.douyinPinnedTabs).orEmpty(),
        tallVideoFill = p.getBoolean(prefix + ConfigContract.KEY_TALL_VIDEO_FILL, defaults.tallVideoFill),
        customAccentEnabled = p.getBoolean(prefix + ConfigContract.KEY_CUSTOM_ACCENT_ENABLED, defaults.customAccentEnabled),
        customAccentColor = p.getInt(prefix + ConfigContract.KEY_CUSTOM_ACCENT_COLOR, defaults.customAccentColor),
        showChannel = p.getBoolean(prefix + ConfigContract.KEY_SHOW_CHANNEL, defaults.showChannel),
        backdropCapture = p.getBoolean(prefix + ConfigContract.KEY_BACKDROP_CAPTURE, defaults.backdropCapture),
        nativeBlur = p.getBoolean(prefix + ConfigContract.KEY_NATIVE_BLUR, defaults.nativeBlur),
        selectedAccent = p.getBoolean(prefix + ConfigContract.KEY_SELECTED_ACCENT, defaults.selectedAccent),
        spotifyBarOpacity = p.getFloat(prefix + ConfigContract.KEY_SPOTIFY_BAR_OPACITY, defaults.spotifyBarOpacity),
        shortVideoBarOpacity = p.getFloat(prefix + ConfigContract.KEY_SHORT_VIDEO_BAR_OPACITY, defaults.shortVideoBarOpacity),
        shortVideoBarCustom = p.getBoolean(prefix + ConfigContract.KEY_SHORT_VIDEO_BAR_CUSTOM, defaults.shortVideoBarCustom),
        spotifyProgressFill = p.getBoolean(prefix + ConfigContract.KEY_SPOTIFY_PROGRESS_FILL, defaults.spotifyProgressFill),
        wechatShortcut = p.getInt(prefix + ConfigContract.KEY_WECHAT_SHORTCUT,
            if (p.getBoolean(prefix + ConfigContract.KEY_WECHAT_DETACHED_FOLD_BUTTON, false)) WeChatShortcut.FOLD else defaults.wechatShortcut),
        wechatRebuildMenu = p.getBoolean(prefix + ConfigContract.KEY_WECHAT_REBUILD_MENU, defaults.wechatRebuildMenu),
        appleMusicClassicAccent = p.getBoolean(prefix + ConfigContract.KEY_APPLE_MUSIC_CLASSIC_ACCENT, defaults.appleMusicClassicAccent),
        xAutoHideBar = p.getBoolean(prefix + ConfigContract.KEY_X_AUTO_HIDE_BAR, defaults.xAutoHideBar),
        miHealthSimplifyMine = p.getBoolean(prefix + ConfigContract.KEY_MI_HEALTH_SIMPLIFY_MINE, defaults.miHealthSimplifyMine),
        miHealthIosIcons = p.getBoolean(prefix + ConfigContract.KEY_MI_HEALTH_IOS_ICONS, defaults.miHealthIosIcons),
        spotifyThreeTabFullWidth = p.getBoolean(prefix + ConfigContract.KEY_SPOTIFY_THREE_TAB_FULL_WIDTH, defaults.spotifyThreeTabFullWidth),
        spotifyPremiumAvailable = p.getBoolean(prefix + ConfigContract.KEY_SPOTIFY_PREMIUM_AVAILABLE, defaults.spotifyPremiumAvailable),
        spotifyCreateCommand = p.getBoolean(prefix + ConfigContract.KEY_SPOTIFY_CREATE_COMMAND, false),
        liquidGlassEnabled = defaults.liquidGlassEnabled,
        bottomGradientBlurEnabled = p.getBoolean(GLOBAL + ConfigContract.KEY_BOTTOM_GRADIENT_BLUR_ENABLED, false),
        solidBarEnabled = defaults.solidBarEnabled,
        outlineEnabled = defaults.outlineEnabled,
    ).withStoredSystemUiSettings(p, prefix, defaults).normalized()

    private const val MODULE_PACKAGE = "io.github.offlineglass"
    private const val QQ_PACKAGE = "com.tencent.mobileqq"
    private const val PREF_FILE = "offline_glass"
    private const val GLOBAL = "glass_"
    private const val FIRST_POLL_MS = 1_000L
    private const val SYNC_INTERVAL_MS = 5_000L
    private const val PROVIDER_FAILURE_BACKOFF_MS = 5_000L
}

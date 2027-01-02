package io.github.offlineglass.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.hook.adapters.personalassistant.AssistantGlass
import io.github.offlineglass.hook.adapters.personalassistant.AssistantReload
import io.github.offlineglass.hook.adapters.systemui.FusionProcessReload

class HookEntry {
    fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!io.github.offlineglass.targets.XiaomiSystemTargets.isAvailable(lpparam.packageName)) return
        if (lpparam.packageName == io.github.offlineglass.config.ConfigContract.PERMISSION_CONTROLLER_PACKAGE) {
            if (lpparam.processName == lpparam.packageName)
                io.github.offlineglass.hook.adapters.permissiondialog.permissionDialog.install()
            return
        }
        // Security Core shares a system UID. It owns only the dual-app chooser here.
        if (lpparam.packageName == io.github.offlineglass.config.ConfigContract.SECURITY_CORE_PACKAGE) {
            if (lpparam.processName == lpparam.packageName)
                io.github.offlineglass.hook.adapters.securitycore.DualAppDialog.install()
            return
        }
        if (lpparam.packageName in io.github.offlineglass.config.WallpaperSwitches.packages) {
            if (lpparam.packageName == io.github.offlineglass.config.WallpaperSwitches.THEME) return
            io.github.offlineglass.hook.adapters.mi_wallpaper.WallpaperHooks.install(lpparam.processName)
            return
        }
        if (lpparam.packageName == io.github.offlineglass.config.ConfigContract.MI_SETTINGS_PACKAGE) {
            // Settings owns its list. Never install the generic navigation, locale or
            // process-stop hooks in this system process, including when toggled live.
            if (lpparam.processName == lpparam.packageName) runCatching {
                io.github.offlineglass.hook.adapters.mi_settings.SettingsCards.install()
            }.onFailure { XposedBridge.log("LiquidTab Settings lifecycle unavailable: $it") }
            return
        }
        val miHome = lpparam.packageName == FusionProcessReload.MI_HOME && lpparam.processName == lpparam.packageName
        val fusionService = lpparam.packageName == FusionProcessReload.MI_LINK && lpparam.processName == FusionProcessReload.MI_LINK_UI
        if ((miHome || fusionService) && io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI &&
            io.github.offlineglass.targets.XiaomiSystemTargets.isAvailable("com.android.systemui")) {
            runCatching {
                FusionProcessReload.install(lpparam.packageName, lpparam.processName)
            }.onFailure { XposedBridge.log("LiquidTab fusion reload contract unavailable: $it") }
            // Archived: leave the Device Center page and hosted cards entirely native.
            // if (fusionService) runCatching {
            //     io.github.offlineglass.hook.adapters.systemui.SystemUiFusionDetailMaterial(lpparam.classLoader, false).install()
            // }.onFailure { XposedBridge.log("LiquidTab fusion detail contract unavailable: $it") }
            // if (miHome) runCatching {
            //     io.github.offlineglass.hook.adapters.systemui.SystemUiFusionDetailMaterial(lpparam.classLoader, true).install()
            // }.onFailure { XposedBridge.log("LiquidTab fusion detail contract unavailable: $it") }
            if (fusionService) return
        }
        if (lpparam.packageName == "com.miui.securitycenter") {
            if (lpparam.processName == io.github.offlineglass.hook.adapters.securitycenter.PermissionWindow.PROCESS) {
                io.github.offlineglass.hook.adapters.securitycenter.PermissionWindow.install()
            }
            if (lpparam.processName == "com.miui.securitycenter:ui") runCatching {
                io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.install(lpparam.classLoader)
            }.onFailure { XposedBridge.log("LiquidTab sidebar material unavailable: $it") }
            return
        }
        if (lpparam.packageName == "com.miui.home" && lpparam.processName == "com.miui.home") {
            io.github.offlineglass.hook.adapters.mi_home.HomeLspBootstrap.install(lpparam)
            return
        }
        if (io.github.offlineglass.BuildConfig.INCLUDE_SYSTEM_UI && lpparam.packageName == "com.android.systemui" && lpparam.processName == lpparam.packageName) {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.install(lpparam.classLoader)
            return
        }
        val spec = AppCatalog.forPackage(lpparam.packageName) ?: return
        if (lpparam.processName != lpparam.packageName &&
            spec.uiProcessSuffixes.none { lpparam.processName == "${lpparam.packageName}:$it" }
        ) return
        if (io.github.offlineglass.BuildConfig.INCLUDE_ASSISTANT &&
            lpparam.packageName == io.github.offlineglass.hook.adapters.personalassistant.AssistantStepHandoff.HEALTH &&
            io.github.offlineglass.targets.XiaomiSystemTargets.isAvailable(AssistantGlass.PACKAGE) &&
            lpparam.processName == lpparam.packageName) {
            runCatching {
                io.github.offlineglass.hook.adapters.personalassistant.AssistantStepHandoff.installRouter(lpparam.classLoader)
            }.onFailure { XposedBridge.log("Assistant step router handoff unavailable: $it") }
        }
        android.util.Log.i(
            "LiquidTabInject",
            "HOOK-ENTRY pkg=${lpparam.packageName} key=${spec.key}",
        )

        val gate = StartupConfigGate()
        val syncNativeLocale = lpparam.processName == spec.packageName && spec.installUiHooks &&
            spec.packageName != AssistantGlass.PACKAGE
        val adapter = TargetAdapterRegistry.forSpec(spec)
        val supportsEnglish = adapter?.supportsNativeEnglishLocale == true
        var navigationReady = false
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var foreground: java.lang.ref.WeakReference<Activity>? = null
        var retryScheduled = false
        val assistantOverlay = spec.packageName == AssistantGlass.PACKAGE
        var overlayRetries = 0
        var startupReceiver: android.content.BroadcastReceiver? = null
        var startupReceiverContext: Context? = null

        fun resumeNavigation(activity: Activity) {
            if (adapter?.isBlockingOverlayActivity(activity) == true) {
                GlassInstaller.setAdapterBlockingOverlayVisible(activity.packageName, true)
            }
            HookCoordinator.onActivityResumed(activity, spec)
        }

        fun applyVerified(context: Context): Boolean {
            val config = HookConfigReader.startupSnapshot(spec.packageName)
            if (config == null) return gate.isResolved
            if (syncNativeLocale) {
                runCatching {
                    TargetAppLanguageSync.apply(context, spec.packageName,
                        config, supportsEnglish)
                }.onFailure { android.util.Log.w("LiquidTabLanguage", "App locale sync failed for ${spec.packageName}", it) }
            }
            // Continue applying locale changes from configuration pushes even
            // after the UI hook gate has already been resolved for this process.
            if (gate.isResolved) return true
            if (!gate.resolve(config.enabled)) return true
            if (!syncNativeLocale) {
                startupReceiver?.let { receiver -> runCatching { startupReceiverContext?.unregisterReceiver(receiver) } }
                startupReceiver = null
                startupReceiverContext = null
            }
            android.util.Log.i("LiquidTabStartup", "READY pkg=${spec.packageName} enabled=${config.enabled} " +
                "detached=${config.detachedPublish} blur=${config.blurRadius} " +
                "base=${io.github.offlineglass.BuildConfig.FORK_BASE} " +
                "vc=${io.github.offlineglass.BuildConfig.VERSION_CODE} " +
                "fork=${io.github.offlineglass.BuildConfig.FORK_PATCH}")
            runCatching {
                if (!config.enabled) {
                    if (spec.processHooksAlwaysEnabled) spec.processHookInstaller?.invoke(context, lpparam.classLoader)
                } else {
                    if (syncNativeLocale && !spec.ownsFloatingWindowHooks &&
                        config.glassmioEnabled && config.liquidGlassEnabled && !config.solidBarEnabled &&
                        !io.github.offlineglass.config.GlassMaterialMode.usesIndependentSettings(spec.packageName)
                    ) {
                        val app = context.applicationContext ?: context
                        HookConfigReader.onStartupWorker {
                            io.github.offlineglass.hook.glasmio.GlasmioContext.prefetch(app)
                        }
                    }
                    val resumed = foreground?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                    XposedBridge.duringInstallation {
                        adapter?.onConfigurationReady(resumed ?: context, lpparam)
                        installEnabledHooks(context, lpparam, spec) { navigationReady = true }
                    }
                    // Rebind an already resumed page, without fabricating lifecycle events.
                    resumed?.let { activity ->
                        if (spec.installUiHooks && !spec.ownsFloatingWindowHooks) {
                            if (spec.key == SYSTEM_PICKER_KEY) GlassInstaller.applySystemPickerBottomBar(activity)
                            else if (navigationReady) resumeNavigation(activity)
                        }
                    }
                }
            }.onFailure { error ->
                android.util.Log.e("LiquidTabStartup", "Initialization failed pkg=${spec.packageName}", error)
                XposedBridge.log("[LiquidTabStartup] initialization failed ${spec.packageName}: $error")
            }
            return true
        }

        lateinit var resolveStartup: (Context) -> Unit
        resolveStartup = resolve@{ context ->
            if (gate.isResolved) return@resolve
            HookConfigReader.readStartupConfig(context, spec.packageName)
            if (applyVerified(context)) return@resolve
            android.util.Log.i("LiquidTabStartup", "WAITING pkg=${spec.packageName}; defaults not applied")
            HookConfigReader.requestConfigSync(context, spec.packageName) {
                applyVerified(context)
            }
            if (!retryScheduled && (foreground?.get() != null || (assistantOverlay && overlayRetries < 3))) {
                retryScheduled = true
                val app = context.applicationContext ?: context
                handler.postDelayed({
                    retryScheduled = false
                    if (!gate.isResolved) {
                        val resumed = foreground?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                        if (resumed != null) resolveStartup(resumed)
                        else if (assistantOverlay && overlayRetries < 3) {
                            overlayRetries++
                            resolveStartup(app)
                        }
                    }
                }, 5_000L)
            }
        }

        // Lightweight lifecycle observation only; no target layout mutation
        // before a verified config, even if Provider/LSPosed reads are unavailable.
        hookActivity("onPostResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (!spec.covers(activity.packageName)) return
                foreground = java.lang.ref.WeakReference(activity)
                AppMasterSwitchReceiver.ensureRegistered(activity, spec.packageName)
                if (!gate.isResolved) {
                    // A synchronous resolution already hands this activity to
                    // resumeNavigation. A delayed reply uses the weak foreground.
                    resolveStartup(activity)
                    return
                }
                if (navigationReady) resumeNavigation(activity)
                if (syncNativeLocale) {
                    val appContext = activity.applicationContext
                    HookConfigReader.requestConfigSync(appContext, spec.packageName) {
                        applyVerified(appContext)
                    }
                }
            }
        })
        hookActivity("onStop", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (foreground?.get() === activity) foreground = null
                if (!navigationReady || !spec.covers(activity.packageName)) return
                HookCoordinator.onActivityStopped(activity)
                if (adapter?.isBlockingOverlayActivity(activity) == true) {
                    GlassInstaller.setAdapterBlockingOverlayVisible(activity.packageName, false)
                }
            }
        })

        // Bootstrap implementations may register observers/compatibility only.
        adapter?.installBootstrapHooks(lpparam)
        var attached = false
        XposedBridge.hookAllMethods(Application::class.java, "attach", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (attached) return
                val context = param.args.firstOrNull() as? Context ?: return
                attached = true
                // The assistant overlay can run without opening an Activity.
                if (spec.packageName == AssistantGlass.PACKAGE) {
                    AppMasterSwitchReceiver.ensureRegistered(context, spec.packageName)
                    AssistantReload.register(context)
                }
                // Receive a normal module push even before a GlassHost exists.
                // Otherwise a failed initial request leaves no listener at all.
                val receiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                        val extras = intent?.extras ?: return
                        val contract = io.github.offlineglass.config.ConfigContract
                        val sourcePackage = extras.getString(contract.KEY_PACKAGE)
                        if (sourcePackage != spec.packageName && sourcePackage != context.packageName) return
                        if (!extras.containsKey(contract.KEY_REVISION)) return
                        HookConfigReader.acceptPushedConfig(spec.packageName,
                            io.github.offlineglass.config.GlassConfig.fromBundle(extras),
                            revision = extras.getLong(contract.KEY_REVISION, -1L))
                        applyVerified(context)
                    }
                }
                runCatching {
                    context.registerReceiver(receiver,
                        android.content.IntentFilter(io.github.offlineglass.config.ConfigContract.ACTION_CONFIG_RESPONSE),
                        io.github.offlineglass.config.ConfigContract.CONFIG_SYNC_PERMISSION,
                        handler, Context.RECEIVER_EXPORTED)
                    startupReceiver = receiver
                    startupReceiverContext = context
                }.onFailure { android.util.Log.w("LiquidTabStartup", "Startup listener unavailable", it) }
                resolveStartup(context)
                val app = context.applicationContext ?: context
                HookConfigReader.onStartupWorker { ModernHookDiagnostics.report(app) }
            }
        })
    }

    private fun installEnabledHooks(
        context: Context,
        lpparam: XC_LoadPackage.LoadPackageParam,
        spec: io.github.offlineglass.targets.TargetSpec,
        onNavigationReady: () -> Unit,
    ) {
        spec.processHookInstaller?.invoke(context, lpparam.classLoader)
        if (!spec.installUiHooks || spec.ownsFloatingWindowHooks) return
        if (spec.key == SYSTEM_PICKER_KEY) {
            installSystemPickerHooks(lpparam, spec)
            return
        }
        runCatching {
            val adapter = TargetAdapterRegistry.forSpec(spec)
            TargetHooks.install(lpparam, spec)
            onNavigationReady()
            hookActivity("onDestroy", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    (param.thisObject as? Activity)?.let { activity ->
                        if (adapter?.isBlockingOverlayActivity(activity) == true) {
                            GlassInstaller.setAdapterBlockingOverlayVisible(activity.packageName, false)
                        }
                        HookCoordinator.onActivityDestroyed(activity)
                    }
                }
            })
            // Adapter-owned window gesture observation without replacing target listeners.
            if (adapter?.observeWindowTouches == true) {
                WindowTouchDispatch.observeAdapter()
            }
            // Hook Activity.finish() — intercept back-from-video on the main
            // tab activity only, so sub-activities (post detail, etc.) can
            // finish normally.
            if (adapter != null && adapter.backPeekDurationMs > 0L) hookActivity("finish", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty()) return
                    val activity = param.thisObject as? Activity ?: return
                    if (spec.covers(activity.packageName) && adapter.isBackPeekActivity(activity)) {
                        if (GlassInstaller.isAdapterBackPeekTabActive(activity)) {
                            HookCoordinator.onActivityBackPressed(activity)
                            param.setResult(null)
                        }
                    }
                }
            })
            if (adapter != null && adapter.backPeekDurationMs > 0L) hookActivity("moveTaskToBack", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    if (spec.covers(activity.packageName) && adapter.isBackPeekActivity(activity)) {
                        if (GlassInstaller.isAdapterBackPeekTabActive(activity)) {
                            HookCoordinator.onActivityBackPressed(activity)
                            param.setResult(false)
                        }
                    }
                }
            })
            XposedBridge.log("[OfflineGlass] loaded ${spec.packageName} via ${spec.source}")
        }.onFailure {
            XposedBridge.log("[OfflineGlass] hook install failed for ${spec.packageName}: $it")
        }
    }

    /**
     * Lightweight handling for the system "open with / share" chooser card.
     * This spec carries no liquid-bar adapter; it only re-seats the card's
     * bottom gesture bar (undoing any immersive/climbing effect) so the white
     * scrive sits flush against the screen. The module switch toggles whether
     * this process is hooked at all, so flipping it is enough to enable or
     * disable the behaviour during development.
     */
    private fun installSystemPickerHooks(
        lpparam: XC_LoadPackage.LoadPackageParam,
        spec: io.github.offlineglass.targets.TargetSpec,
    ) {
        hookActivity("onPostResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (spec.covers(activity.packageName)) {
                    AppMasterSwitchReceiver.ensureRegistered(activity, spec.packageName)
                    GlassInstaller.applySystemPickerBottomBar(activity)
                }
            }
        })
        XposedBridge.log("[OfflineGlass] loaded ${spec.packageName} (system picker lightweight)")
    }

    private fun findViewByClass(root: android.view.View, className: String): android.view.View? {
        if (root.javaClass.simpleName == className) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findViewByClass(root.getChildAt(i), className)
                if (found != null) return found
            }
        }
        return null
    }

    private companion object {
        const val SYSTEM_PICKER_KEY = "system_picker"

        // Bootstrap and enabled hooks share the same framework class. Preserve
        // vendor overloads, but retain only the handful of methods we hook.
        val activityMethods by lazy {
            Activity::class.java.declaredMethods.filter {
                when (it.name) {
                    "onPostResume", "onStop", "onDestroy",
                    "finish", "moveTaskToBack" -> true
                    else -> false
                }
            }.groupBy { it.name }
        }

        fun hookActivity(name: String, callback: XC_MethodHook) {
            activityMethods[name]?.forEach { XposedBridge.hookMethod(it, callback) }
        }
    }
}

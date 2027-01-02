package io.github.offlineglass

import io.github.offlineglass.config.GlasmioFace
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import io.github.offlineglass.config.ColorMode
import io.github.offlineglass.config.LocalSettings
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.SystemUiEditorStore
import io.github.offlineglass.config.UiMode
import io.github.offlineglass.ui.ManagerRoot
import io.github.offlineglass.ui.OfflineGlassTheme
import io.github.offlineglass.ui.UiActions
import io.github.offlineglass.hook.AppMasterSwitchReceiver
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var settingsState: MutableState<ManagerSettings>
    private val previewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingGlassFace: GlasmioFace? = null
    private val sendGlassFace = Runnable {
        pendingGlassFace?.let { sendFacePreview(it) }
        pendingGlassFace = null
    }

    // One small, targeted preview per frame. Never persist intermediate values.
    private fun sendFacePreview(face: GlasmioFace) {
        val keys = io.github.offlineglass.config.ConfigContract
        sendBroadcast(android.content.Intent(keys.ACTION_GLASMIO_PREVIEW)
            .addFlags(android.content.Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(keys.KEY_PREVIEW_TIME, android.os.SystemClock.elapsedRealtimeNanos())
            .putExtra(keys.KEY_GLASMIO_TRANSPARENCY, face.transparency)
            .putExtra(keys.KEY_GLASMIO_DIFFUSION_FILL, face.diffusionFill)
            .putExtra(keys.KEY_GLASMIO_BLEND_WEIGHT, face.blendWeight)
            .putExtra(keys.KEY_GLASMIO_DARK_ROLL_OFF, face.darkRollOff)
            .putExtra(keys.KEY_GLASMIO_BLUR_RADIUS, face.blurRadius))
    }

    private fun cancelFaceFrame() {
        previewHandler.removeCallbacks(sendGlassFace)
        pendingGlassFace = null
    }

    override fun onStop() {
        cancelFaceFrame()
        super.onStop()
    }

    private var resumedOnce = false
    private var inventoryJob: kotlinx.coroutines.Job? = null

    private val editorChanged: () -> Unit = {
        val target = SystemUiEditorStore.OWNER
        val settings = settingsState.value
        val current = settings.appConfigs[target]
        if (current != null) {
            // Pull the latest two values instead of replaying a queued edit over a newer save.
            val latest = LocalSettings.configFor(this, target)
            val merged = current.copy(systemUiControlArrangement = latest.systemUiControlArrangement,
                systemUiControlRadii = latest.systemUiControlRadii)
            if (current != merged) settingsState.value = settings.copy(
                appConfigs = settings.appConfigs + (target to merged), appOverrides = settings.appOverrides + target)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LocalSettings.applyFormalDefaultsOnce(this)
        val known = installed
        settingsState = mutableStateOf(LocalSettings.snapshot(this, known.packages, known.versions))
        if (BuildConfig.INCLUDE_SYSTEM_UI) SystemUiEditorStore.observe(editorChanged)
        val uiActions = actions()

        setContent {
            val settings = settingsState.value
            OfflineGlassTheme(settings) {
                ManagerRoot(settings, uiActions)
            }
        }
    }

    override fun onDestroy() {
        if (BuildConfig.INCLUDE_SYSTEM_UI) SystemUiEditorStore.forget(editorChanged)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.DEBUG) diagnosticActivity = java.lang.ref.WeakReference(this)
        io.github.offlineglass.hook.adapters.mi_gallery.GalleryRootController.synchronize(this, fromResume = true)
        io.github.offlineglass.hook.adapters.mi_home.HomeRootController.synchronize(this)
        if (resumedOnce) refresh()
        resumedOnce = true
        inventoryJob?.cancel()
        inventoryJob = lifecycleScope.launch {
            val app = applicationContext
            val result = withContext(Dispatchers.IO) {
                val apps = LocalSettings.installedApps(app)
                io.github.offlineglass.ui.warmAppSortKeys()
                apps
            }
            installed = result
            // Merge into current state so a concurrent switch/slider commit cannot be rolled back.
            val current = settingsState.value
            if (current.installedPackages != result.packages || current.installedVersions != result.versions) {
                settingsState.value = current.copy(installedPackages = result.packages, installedVersions = result.versions)
            }
        }
        io.github.offlineglass.config.InstalledDouyinChannels.refresh(this) {
            if (!isFinishing && !isDestroyed && ::settingsState.isInitialized) refresh()
        }
        io.github.offlineglass.hook.adapters.tiktok.TikTokInstalledTopChannels.refresh(this) {
            if (!isFinishing && !isDestroyed && ::settingsState.isInitialized) refresh()
        }
    }

    private fun actions() = UiActions(
        setLanguage = { LocalSettings.setLanguage(this, it); refresh() },
        setUiMode = { LocalSettings.setUiMode(this, it); refresh() },
        setColorMode = { LocalSettings.setColorMode(this, it); refresh() },
        setDynamicColor = { LocalSettings.setDynamicColor(this, it); refresh() },
        selectGlassmio = { LocalSettings.setLiquidGlassEnabled(this, true, glassmio = true); refresh() },
        setLiquidGlassEnabled = { LocalSettings.setLiquidGlassEnabled(this, it); refresh() },
        setFrostedGlassEnabled = { LocalSettings.setFrostedGlassEnabled(this, it); refresh() },

        setSolidBarEnabled = { LocalSettings.setSolidBarEnabled(this, it); refresh() },
        setOutlineEnabled = { LocalSettings.setOutlineEnabled(this, it); refresh() },
        setAppEnabled = { packageName, enabled ->
            LocalSettings.setAppEnabled(this, packageName, enabled)
            if (packageName == "com.miui.gallery")
                io.github.offlineglass.hook.adapters.mi_gallery.GalleryRootController.synchronize(this)
            refresh()
            if (packageName != "com.miui.home") stopTargetAfterSwitch(packageName)
        },
        setMiMarketTabEnabled = { key, enabled ->
            LocalSettings.setMiMarketTabEnabled(this, key, enabled)
            refresh()
            stopTargetAfterSwitch("com.xiaomi.market")
        },
        setGlassConfig = { config ->
            cancelFaceFrame()
            val changed = config.glassmioEnabled && config.glasmioFace != settingsState.value.glass.glasmioFace
            LocalSettings.setGlassConfig(this, config)
            if (changed) sendFacePreview(config.glasmioFace)
            refresh()
        },
        // Manager UIs forward only Glasmio face changes here.
        previewGlassConfig = { config ->
            if (pendingGlassFace == null) previewHandler.postDelayed(sendGlassFace, 16)
            pendingGlassFace = config.glasmioFace
        },
        setAppConfig = { packageName, config ->
            LocalSettings.setAppConfig(this, packageName, config)
            refresh()
        },
        restoreAssistant = { LocalSettings.restoreAssistant(this); refresh() },
        restoreSidebar = { LocalSettings.restoreSidebar(this); refresh() },
        setSidebarMode = { LocalSettings.setSidebarMode(this, it); refresh() },
        setAssistantDesktopScale = { percent ->
            LocalSettings.setAssistantDesktopScale(this, percent)
            refresh()
        },
        setAssistantWidgetTint = { percent ->
            LocalSettings.setAssistantWidgetTint(this, percent)
            refresh()
        },
        setSidebarGlassBlur = { dp ->
            LocalSettings.setSidebarGlassBlur(this, dp)
            refresh()
        },
        setSidebarGlassRefractionRange = { dp ->
            LocalSettings.setSidebarGlassRefractionRange(this, dp)
            refresh()
        },
        setSidebarGlassRefractionStrength = { percent ->
            LocalSettings.setSidebarGlassRefractionStrength(this, percent)
            refresh()
        },
        setAssistantBackdropBlur = { percent ->
            LocalSettings.setAssistantBackdropBlur(this, percent)
            refresh()
        },
        setHomeDockMargin = { value ->
            LocalSettings.setHomeDockGeometry(this, margin = value)
            io.github.offlineglass.hook.adapters.mi_home.HomeNativeSettings.publish(this)
            refresh()
        },
        setHomeDockHeight = { value ->
            LocalSettings.setHomeDockGeometry(this, height = value)
            io.github.offlineglass.hook.adapters.mi_home.HomeNativeSettings.publish(this)
            refresh()
        },
        setHomeWidgetTransparency = { percent ->
            LocalSettings.setHomeGlassOptics(this, widgetTint = 100f - percent)
            refresh()
        },
        setHomeGlassBlur = { value ->
            LocalSettings.setHomeGlassOptics(this, blurRadius = value)
            refresh()
        },
        clearAppConfig = { packageName -> LocalSettings.clearAppConfig(this, packageName); refresh() },
        applyChanges = {
            LocalSettings.applyChanges(this)
            refresh()
            // Recreate only the manager UI. Target applications already poll
            // the shared revision and receive the new parameters live.
            recreate()
        },
    )

    private fun refresh() {
        val current = settingsState.value
        settingsState.value = LocalSettings.snapshot(this, current.installedPackages, current.installedVersions)
    }

    /**
     * Existing target processes may already have irreversible app-specific
     * layout hooks installed. Restarting at the master-switch boundary is the
     * only deterministic way to return to a pristine native hierarchy (and is
     * equally important when enabling again). The package name is accepted
     * only when it comes from our fixed catalog.
     */
    private fun stopTargetAfterSwitch(packageName: String) {
        // These switches are live. Never stop a wallpaper renderer or interrupt a draft.
        if (packageName in io.github.offlineglass.config.WallpaperSwitches.packages) return
        // Settings restores its native cards in place. Never stop the system app for a style change.
        if (packageName == io.github.offlineglass.config.ConfigContract.MI_SETTINGS_PACKAGE) return
        // The dialog applies configuration in place. Never interrupt a permission request.
        if (packageName == io.github.offlineglass.config.ConfigContract.PERMISSION_CONTROLLER_PACKAGE) return
        // The application shares a system UID and runs a separate remote service.
        // Never route it through the ordinary package-wide force-stop path.
        if (packageName == io.github.offlineglass.config.ConfigContract.SECURITY_CORE_PACKAGE) {
            io.github.offlineglass.ui.requestSecurityCoreReload(this)
            return
        }
        if (packageName == io.github.offlineglass.hook.adapters.securitycenter.SECURITY_PACKAGE) return
        if (io.github.offlineglass.targets.AppCatalog.forPackage(packageName) == null) return
        if (packageName == io.github.offlineglass.hook.adapters.personalassistant.AssistantGlass.PACKAGE) {
            io.github.offlineglass.ui.requestAssistantReload(this)
            return
        }
        sendBroadcast(
            android.content.Intent(AppMasterSwitchReceiver.ACTION_DISABLE_APP)
                .setPackage(packageName)
                .putExtra(AppMasterSwitchReceiver.EXTRA_PACKAGE, packageName)
                .addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
        )
        targetRestartExecutor.execute {
            // Compatibility fallback for a target process started before the
            // self-stop receiver was introduced or registered.
            Thread.sleep(350L)
            val stoppedByRoot = runCatching {
                ProcessBuilder(
                    "su",
                    "-c",
                    "cmd activity force-stop --user current $packageName",
                ).start().waitFor() == 0
            }.getOrDefault(false)
            if (!stoppedByRoot) {
                runCatching {
                    getSystemService(android.app.ActivityManager::class.java)
                        ?.killBackgroundProcesses(packageName)
                }
            }
        }
    }

    companion object {
        private var installed = LocalSettings.InstalledApps(emptySet(), emptyMap())
        internal var diagnosticActivity = java.lang.ref.WeakReference<MainActivity>(null)
        private val targetRestartExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "LiquidTab-AppSwitch").apply { isDaemon = true }
        }
    }
}

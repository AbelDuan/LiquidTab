package io.github.offlineglass.hook

import android.os.Handler
import android.os.Looper
import io.github.offlineglass.targets.XiaomiSystemTargets
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.hook.adapters.personalassistant.AssistantWidgetTaskBridge
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.compat.callbacks.XC_LoadPackage

/** Routes application entry points and the optional Xiaomi framework entry. */
class ModernHookEntry : XposedModule() {
    private var processName = ""
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        XposedBridge.initialize(this)
        if (!XiaomiSystemTargets.isAvailable(processName.substringBefore(':'))) return
        if (processName == io.github.offlineglass.config.ConfigContract.PERMISSION_CONTROLLER_PACKAGE) {
            io.github.offlineglass.hook.adapters.permissiondialog.permissionDialog.install()
        }
        if (processName == io.github.offlineglass.config.ConfigContract.SECURITY_CORE_PACKAGE) {
            io.github.offlineglass.hook.adapters.securitycore.DualAppDialog.install()
        }
        if (processName == io.github.offlineglass.config.WallpaperSwitches.SERVICE ||
            processName == io.github.offlineglass.config.WallpaperSwitches.EDITOR_PROCESS) {
            io.github.offlineglass.hook.adapters.mi_wallpaper.WallpaperHooks.install(processName)
        }
        if (processName == io.github.offlineglass.config.ConfigContract.MI_SETTINGS_PACKAGE) {
            runCatching { io.github.offlineglass.hook.adapters.mi_settings.SettingsCards.install() }
                .onFailure { XposedBridge.log("LiquidTab Settings process entry failed: $it") }
        }
        if (processName == "com.android.systemui" && XiaomiSystemTargets.isAvailable(processName)) runCatching {
            io.github.offlineglass.hook.adapters.systemui.SystemUiBootstrap.atProcessStart()
        }.onFailure { XposedBridge.log("LiquidTab SystemUI process entry failed: $it") }
        if (processName == io.github.offlineglass.hook.adapters.securitycenter.PermissionWindow.PROCESS &&
            XiaomiSystemTargets.isAvailable("com.miui.securitycenter")) {
            io.github.offlineglass.hook.adapters.securitycenter.PermissionWindow.install()
        }
        if (processName == "com.miui.securitycenter:ui" &&
            XiaomiSystemTargets.isAvailable("com.miui.securitycenter")) {
            io.github.offlineglass.hook.adapters.securitycenter.SidebarGlass.installAtAttach()
        }
        android.util.Log.i("LiquidTabModern", "api=$apiVersion framework=$frameworkName process=$processName")
        // HyperOS's native launcher APK can have no DEX: its Java shell lives
        // in a platform shared library, so PackageReady is not a reliable sole
        // entry. Framework scope still decides whether this callback is loaded.
        if (processName == "com.miui.home" &&
            XiaomiSystemTargets.isAvailable(processName)
        ) runCatching {
            io.github.offlineglass.hook.adapters.mi_home.HomeLspBootstrap.installProcess(processName)
        }.onFailure { XposedBridge.log("LiquidTab native launcher process entry failed: $it") }
    }
    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        if (!BuildConfig.INCLUDE_ASSISTANT) return
        // Package manager is published during system-server startup. Check
        // the installed launcher only once the main loop can service work.
        val loop = Looper.getMainLooper() ?: return
        val loader = param.classLoader
        Handler(loop).post {
            if (!XiaomiSystemTargets.isAvailable("com.miui.personalassistant")) return@post
            runCatching { AssistantWidgetTaskBridge.install(loader) }
                .onFailure { XposedBridge.log("Assistant widget task bridge unavailable: $it") }
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val input = XC_LoadPackage.LoadPackageParam().apply {
            packageName = param.packageName
            processName = this@ModernHookEntry.processName
            classLoader = param.classLoader
        }
        HookEntry().handleLoadPackage(input)
    }
}

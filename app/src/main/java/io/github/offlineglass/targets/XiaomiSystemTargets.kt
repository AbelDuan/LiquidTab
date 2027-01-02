package io.github.offlineglass.targets

import android.content.pm.ApplicationInfo
import android.os.Process
import io.github.offlineglass.BuildConfig
import io.github.offlineglass.config.ConfigContract
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** These adapters target Xiaomi system software, including Xiaomi's SystemUI implementation. */
internal object XiaomiSystemTargets {
    const val LAUNCHER_PACKAGE = "com.miui.home"

    val groupedPackages = listOf(
        "com.android.systemui", LAUNCHER_PACKAGE, "com.miui.personalassistant", "com.miui.securitycenter",
        ConfigContract.SECURITY_CORE_PACKAGE, ConfigContract.PERMISSION_CONTROLLER_PACKAGE, ConfigContract.MI_SETTINGS_PACKAGE,
        "com.android.deskclock", "com.android.calendar", "com.android.fileexplorer", "com.xiaomi.market", "com.miui.gallery",
    ) + io.github.offlineglass.config.WallpaperSwitches.packages

    val xiaomiRom by lazy {
        hasXiaomiFramework() && (
            android.os.Build.VERSION.INCREMENTAL.startsWith("OS") ||
            readProperty("ro.mi.os.version.name").startsWith("OS"))
    }

    fun isAvailable(packageName: String): Boolean = when (packageName) {
        "com.android.systemui" -> BuildConfig.INCLUDE_SYSTEM_UI && hasXiaomiLauncher()
        "com.miui.personalassistant" -> BuildConfig.INCLUDE_ASSISTANT && hasXiaomiLauncher()
        in groupedPackages, "com.milink.service" -> hasXiaomiLauncher()
        else -> true
    }

    fun isVisibleInManager(target: TargetSpec, installedPackages: Set<String>): Boolean = when (target.packageName) {
        "com.android.systemui" -> BuildConfig.INCLUDE_SYSTEM_UI && LAUNCHER_PACKAGE in installedPackages
        "com.miui.securitycenter", ConfigContract.SECURITY_CORE_PACKAGE -> target.packageName in installedPackages
        in groupedPackages -> xiaomiRom && LAUNCHER_PACKAGE in installedPackages
        else -> target.alwaysShowInManager || target.packageName in installedPackages
    }

    // ModuleLoaded and PackageReady may run before an Application exists.
    // Ask the platform package manager for this user's installed package.
    @Volatile private var launcherVerifiedUntil = 0L
    private fun hasXiaomiLauncher(): Boolean {
        if (!xiaomiRom) return false
        val now = android.os.SystemClock.elapsedRealtime()
        // ModuleLoaded, PackageReady and the process-specific bootstrap can
        // all check the same user in one burst. Never pin a not-ready result.
        if (now < launcherVerifiedUntil) return true
        if (!queryLauncher()) return false
        launcherVerifiedUntil = now + 5_000L
        return true
    }

    private fun queryLauncher(): Boolean = runCatching {
        val globals = Class.forName("android.app.AppGlobals", false, null)
        val manager = HiddenApiBypass.invoke(globals, null, "getPackageManager") ?: return@runCatching false
        val contract = Class.forName("android.content.pm.IPackageManager", false, null)
        val info = HiddenApiBypass.invoke(
            contract, manager, "getApplicationInfo", LAUNCHER_PACKAGE, 0L, Process.myUid() / 100_000,
        ) as? ApplicationInfo ?: return@runCatching false
        info.packageName == LAUNCHER_PACKAGE && info.flags and ApplicationInfo.FLAG_INSTALLED != 0
    }.getOrDefault(false)

    private fun hasXiaomiFramework(): Boolean = runCatching {
        Class.forName("miui.os.Build", false, null)
    }.isSuccess || listOf("/system/framework", "/system_ext/framework").any { directory ->
        java.io.File(directory, "miui-framework.jar").isFile
    }

    private fun readProperty(name: String): String = runCatching {
        val properties = Class.forName("android.os.SystemProperties", false, null)
        (HiddenApiBypass.invoke(properties, null, "get", name) as? String)?.trim().orEmpty()
    }.getOrDefault("")
}

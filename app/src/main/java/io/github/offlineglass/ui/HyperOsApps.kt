package io.github.offlineglass.ui

import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.WallpaperSwitches
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.AppCatalog
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.targets.XiaomiSystemTargets

internal val TargetSpec.isMiSettings get() = packageName == ConfigContract.MI_SETTINGS_PACKAGE
private const val CHOOSER_TITLE = "双开选择弹窗底部对齐"
private const val PERMISSION_TITLE = "权限申请弹窗底部对齐"

// The single-purpose system service is otherwise indistinguishable by its package label.
internal val TargetSpec.managerListTitle: String
    get() = when (packageName) {
        ConfigContract.SECURITY_CORE_PACKAGE -> CHOOSER_TITLE
        ConfigContract.PERMISSION_CONTROLLER_PACKAGE -> PERMISSION_TITLE
        else -> displayName
    }

internal data class HyperOsSwitch(val title: String, val summary: String)
internal val TargetSpec.hyperOsSwitch: HyperOsSwitch?
    get() = when (packageName) {
        ConfigContract.MI_SETTINGS_PACKAGE -> HyperOsSwitch(MI_SETTINGS_CARDS_TITLE, MI_SETTINGS_CARDS_SUMMARY)
        ConfigContract.SECURITY_CORE_PACKAGE -> HyperOsSwitch(CHOOSER_TITLE,
            "手势导航下，弹窗底部与左右等距。需在 LSPosed 勾选 com.miui.securitycore。")
        ConfigContract.PERMISSION_CONTROLLER_PACKAGE -> HyperOsSwitch(PERMISSION_TITLE,
            "手势导航下，弹窗底部与左右等距。需在 LSPosed 勾选 com.android.permissioncontroller / com.miui.securitycenter。")
        WallpaperSwitches.SERVICE -> HyperOsSwitch("跟随系统深浅色切换壁纸",
            "自动切换已保存的锁屏和桌面壁纸。关闭后保留两套配置，超级壁纸由系统管理。")
        WallpaperSwitches.AOD -> HyperOsSwitch("深浅色壁纸编辑",
            "在壁纸编辑器顶部显示浅色和深色按钮。关闭后仍可自动切换已保存的壁纸。")
        WallpaperSwitches.THEME -> HyperOsSwitch("系统个性化入口",
            "从「系统个性化」进入编辑器时显示深浅色按钮。需同时开启「万象息屏」中的壁纸编辑。")
        else -> null
    }

internal fun TargetSpec.managerEnabled(appEnabled: Map<String, Boolean>): Boolean =
    if (key == HyperOsApps.dialogRoute) HyperOsApps.dialogs.any { it.managerEnabled(appEnabled) }
    else appEnabled[packageName] ?: ConfigContract.defaultAppEnabled(packageName)

/** Manager-only group. Member switches still write to the actual app packages. */
internal object HyperOsApps {
    const val route = "hyperos"
    const val dialogRoute = "system_dialogs"
    private val dialogEntry = TargetSpec(dialogRoute, dialogRoute, "系统弹窗", AdapterSource.DEDICATED)
    private val dialogPackages = setOf(ConfigContract.SECURITY_CORE_PACKAGE, ConfigContract.PERMISSION_CONTROLLER_PACKAGE)
    private const val launcher = XiaomiSystemTargets.LAUNCHER_PACKAGE
    private val packages = XiaomiSystemTargets.groupedPackages
    private val entry = TargetSpec(route, route, "HyperOS", AdapterSource.DEDICATED)
    val members by lazy {
        packages.mapNotNull { packageName ->
            AppCatalog.uiTargets.firstOrNull { it.packageName == packageName }
        }
    }

    val dialogs by lazy { members.filter { it.packageName in dialogPackages } }
    private val groupedMembers by lazy {
        members.flatMap { target ->
            when {
                target == dialogs.firstOrNull() -> listOf(dialogEntry)
                target in dialogs -> emptyList()
                else -> listOf(target)
            }
        }
    }

    fun isVisible(installedPackages: Set<String>): Boolean = launcher in installedPackages && XiaomiSystemTargets.xiaomiRom

    fun targetForRoute(detailRoute: String): TargetSpec? =
        if (detailRoute == route) entry
        else if (detailRoute == dialogRoute) dialogEntry
        else AppCatalog.uiTargets.firstOrNull { it.key == detailRoute.substringBefore('/') }

    fun listTargets(settings: ManagerSettings, query: String, insideHyperOs: Boolean): List<TargetSpec> {
        if (insideHyperOs) return if (isVisible(settings.installedPackages)) groupedMembers else emptyList()
        val apps = AppCatalog.uiTargets.filter {
            it.packageName !in packages &&
                XiaomiSystemTargets.isVisibleInManager(it, settings.installedPackages) &&
                (query.isBlank() || it.displayName.contains(query, true) ||
                    ManagerTranslations.translate(it.displayName, settings.language).contains(query, true) || it.packageName.contains(query, true))
        }
        val showGroup = isVisible(settings.installedPackages) && (
            query.isBlank() || entry.displayName.contains(query, true) ||
                dialogEntry.displayName.contains(query, true) || ManagerTranslations.translate(dialogEntry.displayName, settings.language).contains(query, true) ||
                members.any { it.displayName.contains(query, true) || it.packageName.contains(query, true) ||
                    ManagerTranslations.translate(it.displayName, settings.language).contains(query, true) ||
                    (it.managerListTitle != it.displayName &&
                        (it.managerListTitle.contains(query, true) ||
                            ManagerTranslations.translate(it.managerListTitle, settings.language).contains(query, true))) }
            )
        return if (showGroup) listOf(entry) + apps else apps
    }

    fun isEnabled(target: TargetSpec, settings: ManagerSettings): Boolean =
        if (target == entry) members.any { it.managerEnabled(settings.appEnabled) }
        else target.managerEnabled(settings.appEnabled)

    fun setEnabled(target: TargetSpec, enabled: Boolean, settings: ManagerSettings, actions: UiActions) {
        if (target != entry && target != dialogEntry) {
            actions.setAppEnabled(target.packageName, enabled)
            return
        }
        val targets = if (target == dialogEntry) dialogs else members
        targets.forEach { member ->
            if (isEnabled(member, settings) != enabled) actions.setAppEnabled(member.packageName, enabled)
        }
    }
}

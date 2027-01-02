package io.github.offlineglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.offlineglass.config.ModernSettingsBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.ManagerSettings
import io.github.offlineglass.config.DESKTOP_WIDGET_SETTINGS_PACKAGE

@Composable
private fun GroupDivider() {
    if (LocalDemoScene.current == null) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun FeatureRow(
    title: String, miuix: Boolean, summary: String? = null, first: Boolean = false,
    checked: Boolean? = null, onToggle: (Boolean) -> Unit = {}, onOpen: () -> Unit,
) {
    if (!first) GroupDivider()
    if (miuix || LocalDemoScene.current != null) {
        ManagerArrowPreference(title, summary, showTopSeparator = !first, onClick = onOpen,
            endActions = checked?.let { value -> { ManagerStyleSwitch(value, onToggle) } })
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ListItem(
                headlineContent = { Text(managerText(title)) },
                supportingContent = summary?.let { { Text(managerText(it)) } },
                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                modifier = Modifier.weight(1f).clickable(onClick = onOpen),
            )
            if (checked != null) {
                ManagerFeedbackMaterialSwitch(checked, onToggle)
                Spacer(Modifier.width(16.dp))
            }
        }
    }
}

@Composable
internal fun SystemUiFeatureRows(config: GlassConfig, save: (GlassConfig) -> Unit, onNavigate: (String) -> Unit, miuix: Boolean) {
    SystemUiSection.entries.filter { SystemUiSection.parentRoute(it.route) == "systemui" }.forEachIndexed { i, feature ->
        FeatureRow(feature.title, miuix, feature.summary, first = i == 0,
            checked = if (feature.hasSwitch) feature.enabled(config) else null,
            onToggle = { save(feature.update(config, it)) }, onOpen = { onNavigate(feature.route) })
    }
}

@Composable
internal fun LauncherFeatureRows(settings: ManagerSettings, config: GlassConfig, actions: UiActions,
    onNavigate: (String) -> Unit, miuix: Boolean) {
    FeatureRow("长按菜单", miuix, "菜单模糊、底色与桌面背景效果", first = true) { onNavigate("mi_home/shortcut-menu") }
    // Glasmio contributes a choice row directly to this card.
    HomeMaterialMenu(settings, config, actions) { selected, open ->
        FeatureRow("材质", miuix, selected, onOpen = open)
    }
    for (section in HomeParameterSection.entries) {
        if (section == HomeParameterSection.MATERIAL && !config.homeLiquidGlassEnabled) continue
        FeatureRow(section.title, miuix,
            checked = if (section == HomeParameterSection.DOCK) config.homeDockEnabled else null,
            onToggle = { actions.setAppConfig(DESKTOP_WIDGET_SETTINGS_PACKAGE, config.copy(homeDockEnabled = it)) },
            onOpen = { onNavigate(section.route) })
    }
}

@Composable
internal fun SystemDialogRows(settings: ManagerSettings, actions: UiActions, miuix: Boolean) {
    HyperOsApps.dialogs.forEachIndexed { i, target ->
        val option = checkNotNull(target.hyperOsSwitch)
        if (i > 0) GroupDivider()
        val checked = HyperOsApps.isEnabled(target, settings)
        val change: (Boolean) -> Unit = { HyperOsApps.setEnabled(target, it, settings, actions) }
        if (miuix) ManagerStyleSwitchPreference(option.title, option.summary, checked, change)
        else MaterialSwitchRow(option.title, option.summary, checked, onChecked = change)
    }
}

// A scope request is a user action. Detection alone must never change grants.
@Composable
internal fun HyperOsScopeRow(settings: ManagerSettings, miuix: Boolean) {
    if (LocalDemoScene.current != null || !HyperOsApps.isVisible(settings.installedPackages)) return
    val app = LocalContext.current.applicationContext
    val installed = settings.installedPackages
    val scope = rememberCoroutineScope()
    var count by remember(installed) { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    suspend fun refresh() {
        count = withContext(Dispatchers.IO) { ModernSettingsBridge.missingHyperOsScope(app, installed).size }
    }
    LaunchedEffect(installed) { refresh() }
    if (count == 0) return
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
        FeatureRow("HyperOS 作用域", miuix, when {
            failed -> "请在 LSPosed 中手动勾选所需应用"
            pending -> "请在 LSPosed 中确认"
            else -> "向 LSPosed 申请未勾选的系统应用"
        }, first = true) {
            if (!pending) {
                pending = true
                failed = false
                scope.launch(Dispatchers.IO) {
                    ModernSettingsBridge.requestHyperOsScope(app, installed) { approved ->
                        scope.launch {
                            pending = false
                            failed = !approved
                            refresh()
                        }
                    }
                }
            }
        }
    }
}

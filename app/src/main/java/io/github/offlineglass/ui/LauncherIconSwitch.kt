package io.github.offlineglass.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Only toggle the launcher alias. LSPosed still resolves the real activity. */
@Composable
internal fun LauncherIconSwitch(miuix: Boolean) {
    val context = LocalContext.current
    val pm = context.packageManager
    val alias = remember(context) { ComponentName(context.packageName, context.packageName + ".LauncherIcon") }
    fun isHidden() = pm.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    var hidden by remember(alias) { mutableStateOf(isHidden()) }
    val title = "隐藏桌面图标"
    val summary = "隐藏后可从 LSPosed 打开 LiquidTab。"
    val error = managerText("无法更改桌面图标状态")
    val toggle: (Boolean) -> Unit = { hide ->
        runCatching {
            pm.setComponentEnabledSetting(alias, if (hide) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
            hidden = isHidden()
            check(hidden == hide)
        }.onFailure { Toast.makeText(context, error, Toast.LENGTH_SHORT).show() }
    }
    if (miuix) ManagerStyleSwitchPreference(title, summary, hidden, toggle)
    else MaterialSwitchRow(title, summary, hidden, onChecked = toggle)
}

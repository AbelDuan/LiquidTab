package io.github.offlineglass.hook.adapters.securitycore

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.Process
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.ConfigContract.SECURITY_CORE_PACKAGE
import io.github.offlineglass.hook.adapters.dialogs.BottomDialog
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = "mi_securitycore",
    packageName = SECURITY_CORE_PACKAGE,
    displayName = "系统功能组件",
    source = AdapterSource.DEDICATED,
    ownsFloatingWindowHooks = true,
)

internal object DualAppDialog {
    private val dialog = BottomDialog(SECURITY_CORE_PACKAGE, "LiquidTabDualApps", ChooserViews::resolve, ::registerReload)

    fun install() = dialog.install()

    // Only Security Core supports an explicit reload, even when its chooser is disabled.
    private fun registerReload(app: Application) {
        val main = Handler(Looper.getMainLooper())
        app.registerReceiver(object : BroadcastReceiver() {
            private var pending = false
            override fun onReceive(context: Context, intent: Intent) {
                if (!isOrderedBroadcast || intent.action != ConfigContract.ACTION_RELOAD_SECURITY_CORE ||
                    intent.`package` != SECURITY_CORE_PACKAGE || Application.getProcessName() != SECURITY_CORE_PACKAGE) return
                resultCode = Activity.RESULT_OK
                if (pending) return
                pending = true
                main.postDelayed({ Process.killProcess(Process.myPid()) }, 250L)
            }
        }, IntentFilter(ConfigContract.ACTION_RELOAD_SECURITY_CORE), ConfigContract.CONFIG_SYNC_PERMISSION,
            main, Context.RECEIVER_EXPORTED)
    }
}

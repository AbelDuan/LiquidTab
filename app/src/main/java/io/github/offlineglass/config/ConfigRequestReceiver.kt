package io.github.offlineglass.config

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.offlineglass.targets.AppCatalog

/** Replies with current settings when a hooked app cannot resolve the provider. */
class ConfigRequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ConfigContract.ACTION_CONFIG_REQUEST) return
        val packageName = intent.getStringExtra(ConfigContract.EXTRA_REQUEST_PACKAGE).orEmpty()
        if (AppCatalog.forPackage(packageName) == null) return
        if (packageName == "com.reddit.frontpage" && intent.hasExtra(ConfigContract.KEY_NAVIGATION_LABELS)) {
            // An explicit ordered report works even when the provider isn't visible.
            // Check Android's authenticated sender before accepting any display data.
            if (!isOrderedBroadcast || sentFromUid < 0 ||
                packageName !in context.packageManager.getPackagesForUid(sentFromUid).orEmpty()) return
            val labels = intent.getStringArrayListExtra(ConfigContract.KEY_NAVIGATION_LABELS) ?: return
            if (labels.size != 5 || labels[2] !in listOf("", "创建") ||
                labels.any { it.length > 40 || it.any(Char::isISOControl) } ||
                listOf(0, 3, 4).any { labels[it].isBlank() }) return
            LocalSettings.reportNavigationLabels(context, packageName, labels)
            setResult(android.app.Activity.RESULT_OK, null, null)
            return
        }
        if (isOrderedBroadcast) {
            // A direct result channel avoids a second background broadcast,
            // package-visibility restrictions and response registration races.
            setResult(android.app.Activity.RESULT_OK, null, LocalSettings.configSnapshot(context, packageName, request = true))
        } else {
            LocalSettings.publishConfig(context, packageName)
        }
    }
}

package io.github.offlineglass.hook.adapters.chatgpt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader

/** Same protected configuration broadcasts as the shared glass host; no polling or sensors. */
internal object ChatGptLiveConfig {
    private var installed = false
    private var nextSyncAt = 0L
    private const val PACKAGE = "com.openai.chatgpt"
    private const val SYNC_INTERVAL = 5_000L
    private var raw: GlassConfig? = null
    private var projected: GlassConfig? = null

    // All surfaces read the current pushed value. Only one surface per sync
    // interval needs to enter the shared recovery path for a missed broadcast.
    fun snapshot(context: Context): GlassConfig {
        val now = android.os.SystemClock.uptimeMillis()
        if (now < nextSyncAt) HookConfigReader.cachedSnapshot(PACKAGE)?.let { return it }
        nextSyncAt = now + SYNC_INTERVAL
        return HookConfigReader.read(context, PACKAGE)
    }

    // Use the same policy and five face parameters as the navigation host.
    // Cache per immutable snapshot, never copy a config per control per frame.
    fun material(context: Context): GlassConfig {
        val source = snapshot(context)
        if (source !== raw) {
            val normalized = source.normalized().copy(backdropCapture = true, nativeBlur = false)
            projected = io.github.offlineglass.config.GlassMaterialMode.forHost(
                normalized, ChatGptAdapter.normalizeConfig(normalized), "com.openai.chatgpt")
            raw = source
        }
        return checkNotNull(projected)
    }

    fun install(context: Context) {
        if (installed) return
        val app = context.applicationContext ?: context
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val bundle = intent?.extras ?: return
                if (bundle.getString(ConfigContract.KEY_PACKAGE) != "com.openai.chatgpt") return
                HookConfigReader.acceptPushedConfig("com.openai.chatgpt", GlassConfig.fromBundle(bundle),
                    revision = bundle.getLong(ConfigContract.KEY_REVISION, -1L))
                ChatGptComposerGlass.refreshConfig()
            }
        }, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE), ConfigContract.CONFIG_SYNC_PERMISSION,
            null, Context.RECEIVER_EXPORTED)
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                ChatGptComposerGlass.refreshConfig(appearanceChanged = true)
            }
        }, IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED), Context.RECEIVER_EXPORTED)
        installed = true
        HookConfigReader.requestConfigSync(app, "com.openai.chatgpt") { ChatGptComposerGlass.refreshConfig() }
    }
}

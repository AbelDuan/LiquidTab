package io.github.offlineglass.hook.adapters.systemui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XposedBridge

/** Routes the manager's SystemUI snapshot to its independent consumers. */
internal object SystemUiConfig {
    const val ACTION_RESTART = "io.github.offlineglass.action.RESTART_SYSTEM_UI"
    private const val PACKAGE = "com.android.systemui"
    @Volatile var islandEnabled = false
        private set
    private var islandAudio = false
    @Volatile private var connected = false
    private var applied: GlassConfig? = null

    // Read the revision-checked mirror in parallel with contract discovery.
    // If the Application arrives first, publish on main as soon as it is ready,
    // independently of a slow provider. Never capture an old reply in the post.
    fun prepare() {
        HookConfigReader.onStartupWorker {
            if (HookConfigReader.primeStartupSnapshot(PACKAGE) != null && connected) {
                Handler(Looper.getMainLooper()).post { applyVerified() }
            }
        }
    }

    private fun applyVerified() {
        val snapshot = HookConfigReader.startupSnapshot(PACKAGE) ?: return
        if (snapshot === applied) return
        runCatching { apply(snapshot) }
            .onSuccess { applied = snapshot }
            .onFailure { XposedBridge.log("LiquidTab SystemUI configuration failed: $it") }
    }

    fun connect(context: Context) {
        // A mirror can complete between Application.attach and onCreate,
        // before the main looper can service its posted callback.
        if (connected) return applyVerified()
        SystemUiKeyguardWallpaper.connect(context)
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != ACTION_RESTART || !isOrderedBroadcast) return
                resultCode = android.app.Activity.RESULT_OK
                Handler(Looper.getMainLooper()).postDelayed({
                    android.os.Process.killProcess(android.os.Process.myPid())
                }, 250)
            }
        }, IntentFilter(ACTION_RESTART), ConfigContract.CONFIG_SYNC_PERMISSION,
            Handler(Looper.getMainLooper()), Context.RECEIVER_EXPORTED)
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val extras = intent.extras ?: return
                if (extras.getString(ConfigContract.KEY_PACKAGE) != PACKAGE ||
                    !extras.containsKey(ConfigContract.KEY_REVISION)) return
                HookConfigReader.acceptPushedConfig(PACKAGE, GlassConfig.fromBundle(extras),
                    revision = extras.getLong(ConfigContract.KEY_REVISION))
                applyVerified()
            }
        }, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE), ConfigContract.CONFIG_SYNC_PERMISSION,
            Handler(Looper.getMainLooper()), Context.RECEIVER_EXPORTED)
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                SystemUiKeyguardWallpaper.invalidate()
            }
        }, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED).apply {
            addAction("android.intent.action.USER_SWITCHED")
        }, Context.RECEIVER_NOT_EXPORTED)
        SystemUiControlArrangement.connect(context)
        SystemUiControlOrder.connect(context)
        connected = true
        applyVerified()
        // readFreshAsync also requests the ordered fallback on a provider miss.
        // Its raw fallback can be an unverified default, so consume only the store.
        HookConfigReader.readFreshAsync(context, PACKAGE) { applyVerified() }
    }

    private fun apply(value: GlassConfig?) {
        val config = value?.normalized()
        val island = config?.let { it.enabled && it.systemUiIslandEnabled } == true
        if (islandEnabled != island) {
            islandEnabled = island
            if (island) runCatching {
                io.github.offlineglass.hook.adapters.bilibili_island.BilibiliIslandBridge.islandEnabled()
            }.onFailure { XposedBridge.log("LiquidTab island eligibility refresh unavailable: $it") }
            android.util.Log.i("LiquidTab-SystemUI", "island enabled=$island")
        }
        val audio = islandEnabled && config?.systemUiIslandAudio == true
        SystemUiGlass.applyConfig(config)
        SystemUiKeyguardWallpaper.configure(config?.let { it.enabled && it.usesLockGlass } == true)
        val shade = config?.takeIf { it.controlsShade }
        SystemUiControlOrder.configure(shade != null)
        SystemUiControlArrangement.configure(shade?.systemUiControlArrangement.orEmpty())
        SystemUiFusionLayout.configurePreview(shade?.systemUiFusionPreviewCount ?: 0)
        SystemUiIslandShape.configure(
            continuous = islandEnabled && config?.systemUiIslandContinuousCorners == true,
            alwaysStroke = islandEnabled && config?.systemUiIslandAlwaysStroke == true,
        )
        if (audio != islandAudio) {
            islandAudio = audio
            runCatching { SystemUiIslandAudio.configure(audio) }
                .onFailure { XposedBridge.log("LiquidTab island audio configuration failed: $it") }
        }
        SystemUiGestureHint.configure(config?.let { it.enabled && it.gestureHint } == true,
            mode = config?.gestureHintMode ?: io.github.offlineglass.config.GestureHintMode.SHOWN,
            follow = config?.gestureHintFollowWindow != false)
    }
}

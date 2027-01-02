package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.WallpaperSwitches
import io.github.offlineglass.hook.HookConfigReader

/** Only verified module revisions can enable a feature. Pushes are signature protected.
 * The renderer only consumes its own flag. The editor is also the caller-specific UI host. */
internal class WallpaperSettings(
    private val app: Application,
    private val changed: (WallpaperSwitches, WallpaperSwitches) -> Unit
) {
    private val serviceOnly = app.packageName == WallpaperSwitches.SERVICE
    private val keys = if (serviceOnly)
        listOf(WallpaperSwitches.SERVICE) else WallpaperSwitches.packages
    @Volatile var current = WallpaperSwitches()
        private set

    fun start() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                runCatching {
                    val extras = intent.extras ?: return
                    val key = extras.getString(ConfigContract.KEY_PACKAGE) ?: return
                    if (key !in keys || !extras.containsKey(ConfigContract.KEY_ENABLED)) return
                    val revision = extras.getLong(ConfigContract.KEY_REVISION, -1L)
                    if (revision < 0) return
                    HookConfigReader.acceptPushedConfig(key, GlassConfig.fromBundle(extras), revision = revision)
                    publish()
                }.onFailure { report("Switch push", it) }
            }
        }
        runCatching {
            app.registerReceiver(receiver, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
                ConfigContract.CONFIG_SYNC_PERMISSION, null, Context.RECEIVER_EXPORTED)
        }.onFailure { report("Switch receiver", it) }
        // A service wake-up only needs auto-follow. The activity refreshes
        // the two selector gates on resume, including the launch source.
        refresh()
    }

    // Service wake-ups only need auto-follow. Prime the two visual gates
    // when an actual editor is being created, never to decide wallpaper writes.
    fun prepareEditor() {
        HookConfigReader.onStartupWorker {
            HookConfigReader.primeStartupSnapshot(WallpaperSwitches.AOD)
            HookConfigReader.primeStartupSnapshot(WallpaperSwitches.THEME)
            main.post { publish() }
        }
    }

    fun refresh(editor: Boolean = false) {
        if (editor) {
            HookConfigReader.readFreshAsync(app, WallpaperSwitches.AOD) { publish() }
            HookConfigReader.readFreshAsync(app, WallpaperSwitches.THEME) { publish() }
        }
        HookConfigReader.readFreshAsync(app, WallpaperSwitches.SERVICE) { publish() }
    }

    private fun publish() {
        val follow = HookConfigReader.isAppEnabledAtProcessLoad(WallpaperSwitches.SERVICE)
        // The renderer has no editor. Reading both unrelated startup snapshots
        // here took two extra configuration locks even for a service-only wake.
        val editor = !serviceOnly && HookConfigReader.isAppEnabledAtProcessLoad(WallpaperSwitches.AOD)
        val personalization = !serviceOnly && HookConfigReader.isAppEnabledAtProcessLoad(WallpaperSwitches.THEME)
        val previous = current
        if (previous.follow == follow && previous.editor == editor && previous.personalization == personalization) return
        val next = WallpaperSwitches(follow, editor, personalization)
        current = next
        changed(previous, next)
    }
}

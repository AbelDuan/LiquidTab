package io.github.offlineglass.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import java.util.WeakHashMap

/** UI-thread only. Top bar, navigation, menus and companions share a single
 * protected registration per application. Never keep a window in this table. */
internal class HostConfigSubscription private constructor(
    private val app: Context,
    private val owner: String,
) : BroadcastReceiver() {
    private val hosts = WeakHashMap<GlassHostLayout, Unit>()

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ConfigContract.ACTION_CONFIG_RESPONSE || active[app] !== this) return
        val extras = intent.extras ?: return
        if (extras.getString(ConfigContract.KEY_PACKAGE) != owner) return
        val snapshot = GlassConfig.fromBundle(extras)
        if (!HookConfigReader.acceptPushedConfig(owner, snapshot,
                revision = extras.getLong(ConfigContract.KEY_REVISION, -1L))) return
        // Applying a material can detach a sibling. Snapshot membership and
        // recheck before each call, without retaining hosts between pushes.
        for (host in hosts.keys.toList()) {
            if (host.isAttachedToWindow && hosts.containsKey(host)) {
                runCatching { host.onHostConfig(snapshot) }.onFailure {
                    android.util.Log.w("LiquidTabConfig", "Host update failed", it)
                }
            }
        }
    }

    fun unsubscribe(host: GlassHostLayout) {
        hosts.remove(host)
        if (hosts.isNotEmpty() || active[app] !== this) return
        active.remove(app)
        runCatching { app.unregisterReceiver(this) }
    }

    companion object {
        private val active = java.util.IdentityHashMap<Context, HostConfigSubscription>()

        fun subscribe(host: GlassHostLayout): HostConfigSubscription {
            val context = host.context
            val app = context.applicationContext ?: error("Application not ready")
            val owner = context.packageName
            check(app.packageName == owner)
            val receiver = active[app] ?: HostConfigSubscription(app, owner).also {
                app.registerReceiver(it, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
                    ConfigContract.CONFIG_SYNC_PERMISSION, null, Context.RECEIVER_EXPORTED)
                active[app] = it
            }
            receiver.hosts[host] = Unit
            return receiver
        }
    }
}

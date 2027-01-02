package io.github.offlineglass.config

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/** Private local settings stay authoritative; atomically mirror their revision to the framework. */
object ModernSettingsBridge {
    @Volatile private var service: XposedService? = null
    @Volatile private var started = false
    private var publishedRevision = Long.MIN_VALUE
    private var publishedStore: SharedPreferences? = null
    private val mirrorLock = Any()

    // Invoked off the main thread only while the HyperOS settings page is open.
    internal fun missingHyperOsScope(context: Context, installed: Set<String>): List<String> {
        val targets = io.github.offlineglass.targets.XiaomiSystemTargets
        if (targets.LAUNCHER_PACKAGE !in installed || !targets.xiaomiRom) return emptyList()
        val current = service ?: return emptyList()
        return runCatching {
            val granted = current.scope.toSet()
            context.assets.open("liquidtab_hyperos_scope").bufferedReader().useLines { lines ->
                lines.filter { pkg ->
                    pkg.isNotBlank() && pkg !in granted && when (pkg) {
                        "android" -> "com.miui.personalassistant" in installed && "system" !in granted
                        "com.milink.service" -> "com.android.systemui" in installed &&
                            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
                        else -> pkg in installed
                    }
                }.toList()
            }
        }.getOrDefault(emptyList())
    }

    internal fun requestHyperOsScope(context: Context, installed: Set<String>, complete: (Boolean) -> Unit) {
        val current = service ?: return complete(false)
        val missing = missingHyperOsScope(context, installed)
        if (missing.isEmpty()) return complete(false)
        runCatching {
            current.requestScope(missing, object : XposedService.OnScopeEventListener {
                override fun onScopeRequestApproved(packages: List<String>) = complete(true)
                override fun onScopeRequestFailed(message: String) = complete(false)
            })
        }.onFailure { complete(false) }
    }

    internal fun wallpaperScopeStatus(): String = runCatching {
        service?.scope?.let { allowed ->
            listOf("com.miui.aod", "com.miui.miwallpaper").joinToString { pkg ->
                pkg + "=" + if (pkg in allowed) "granted" else "absent"
            }
        }
    }.getOrNull() ?: "unavailable"

    internal fun settingsScopeStatus(): String = runCatching {
        service?.scope?.let { if (ConfigContract.MI_SETTINGS_PACKAGE in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun dialogScopeStatus(owner: String): String = runCatching {
        service?.scope?.let { if (owner in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun healthScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.mi.health" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun systemUiScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.android.systemui" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun deviceCenterScopeStatus(): String = runCatching {
        service?.scope?.let { scope ->
            listOf("com.milink.service", "com.xiaomi.smarthome").joinToString { owner ->
                "$owner=${if (owner in scope) "granted" else "absent"}"
            }
        }
    }.getOrNull() ?: "unavailable"

    internal fun sidebarScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.miui.securitycenter" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    internal fun facebookScopeStatus(): String = runCatching {
        service?.scope?.let { if ("com.facebook.katana" in it) "granted" else "absent" }
    }.getOrNull() ?: "unavailable"

    @Synchronized fun initialize(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(value: XposedService) {
                synchronized(LocalSettings) {
                    synchronized(mirrorLock) {
                        service = value
                        publishedRevision = Long.MIN_VALUE
                        publishedStore = null
                    }
                    LocalSettings.applyFormalDefaultsOnce(app)
                    publish(LocalSettings.exportPreferences(app))
                }
            }
            override fun onServiceDied(value: XposedService) {
                synchronized(mirrorLock) {
                    if (service === value) {
                        service = null
                        publishedRevision = Long.MIN_VALUE
                        publishedStore = null
                    }
                }
            }
        })
    }

    /** Serialized independently of UI commits. Copy one consistent local revision. */
    internal fun publish(prefs: SharedPreferences): Unit = synchronized(mirrorLock) {
        val current = service ?: return
        // Provider, Application and Activity may all initialize in one launch.
        // Do not copy the entire preferences map again on a proven hit.
        if (publishedStore === prefs && prefs.getLong("revision", -1L) == publishedRevision) return
        val snapshot = prefs.all
        val revision = snapshot["revision"] as? Long ?: -1L
        if (revision < 0L || (publishedStore === prefs && revision == publishedRevision)) return
        runCatching {
            val remote = current.getRemotePreferences("offline_glass")
            val edit = remote.edit().clear()
            snapshot.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            check(edit.commit()) { "Framework settings commit failed" }
            publishedRevision = revision
            publishedStore = prefs
            Log.i("LiquidTabModern", "remote settings published revision=$revision")
        }.onFailure { Log.e("LiquidTabModern", "Remote settings export failed; local settings retained", it) }
    }
}

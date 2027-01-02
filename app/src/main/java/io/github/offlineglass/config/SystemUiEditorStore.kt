package io.github.offlineglass.config

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Bundle
import android.os.UserManager
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshots.Snapshot
import io.github.offlineglass.BuildConfig

/** The native editor owns geometry only. Neither package nor material is supplied by the caller. */
internal object SystemUiEditorStore {
    const val METHOD = "commit_systemui_control_editor"
    const val OWNER = "com.android.systemui"
    private const val ARRANGEMENT = ConfigContract.KEY_SYSTEM_UI_CONTROL_ARRANGEMENT
    private const val RADII = ConfigContract.KEY_SYSTEM_UI_CONTROL_RADII
    private const val BASE = "base_"
    private const val ACCEPTED = "accepted"
    private const val RELOAD = "confirmed_editor_reload"

    // Created only in the manager process. The SystemUI hook only calls save().
    private object Manager {
        val revision = mutableLongStateOf(0L)
        val observers = mutableSetOf<() -> Unit>()
    }

    val revision: Long get() = Manager.revision.longValue
    fun observe(observer: () -> Unit) { Manager.observers.add(observer) }
    fun forget(observer: () -> Unit) { Manager.observers.remove(observer) }

    internal fun committed(context: Context) {
        context.mainExecutor.execute {
            // A shade can cover a still-resumed manager. Rebuild editor drafts only
            // after the matching settings are available, even without onResume.
            Snapshot.withMutableSnapshot {
                Manager.observers.forEach { it() }
                Manager.revision.longValue++
            }
        }
    }

    // Call from the editor worker with the host application's context.
    fun save(context: Context, baseline: GlassConfig, updated: GlassConfig, reload: Boolean): Boolean {
        if (!BuildConfig.INCLUDE_SYSTEM_UI || !baseline.controlsShade) return false
        val payload = Bundle().apply {
            if (reload) putBoolean(RELOAD, true)
            if (baseline.systemUiControlArrangement != updated.systemUiControlArrangement) {
                putString(BASE + ARRANGEMENT, baseline.systemUiControlArrangement)
                putString(ARRANGEMENT, updated.systemUiControlArrangement)
            }
            if (baseline.systemUiControlRadii != updated.systemUiControlRadii) {
                putString(BASE + RADII, baseline.systemUiControlRadii)
                putString(RADII, updated.systemUiControlRadii)
            }
        }
        if (payload.isEmpty) return true
        return runCatching {
            context.contentResolver.call(ConfigContract.URI, METHOD, null, payload)?.getBoolean(ACCEPTED) == true
        }.getOrDefault(false)
    }

    fun receive(context: Context, caller: String?, extras: Bundle?): Bundle {
        if (!BuildConfig.INCLUDE_SYSTEM_UI || caller != OWNER || extras == null) return Bundle.EMPTY
        val owner = runCatching { context.packageManager.getApplicationInfo(OWNER, 0) }.getOrNull()
            ?: return Bundle.EMPTY
        if (owner.uid != Binder.getCallingUid() || owner.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
            context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return Bundle.EMPTY
        val layout = extras.getString(ARRANGEMENT)
        val radii = extras.getString(RADII)
        val reload = extras.getBoolean(RELOAD)
        if (layout == null && radii == null && !reload) return Bundle.EMPTY
        if (layout != null && layout.isNotEmpty() && ControlCenterArrangement.decode(layout) == null)
            return Bundle.EMPTY
        if (radii != null && !validRadii(radii)) return Bundle.EMPTY
        val token = Binder.clearCallingIdentity()
        try {
            val accepted = LocalSettings.commitSystemUiEditor(context,
                extras.getString(BASE + ARRANGEMENT), layout, extras.getString(BASE + RADII), radii)
            if (accepted && reload &&
                context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false) {
                // Only the manager can send the signed request. Target packages
                // and reload behavior are fixed by its existing command.
                context.mainExecutor.execute { io.github.offlineglass.ui.requestSystemUiRestart(context) }
            }
            return Bundle().apply { putBoolean(ACCEPTED, accepted) }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun validRadii(raw: String): Boolean {
        if (raw.isEmpty()) return true
        // Reject partial parses, duplicate keys and values outside the editor's format.
        if (raw.length > 36_000) return false
        return ControlCenterLayout.overrides(raw).entries.joinToString(";") { "${it.key}=${it.value}" } == raw
    }
}

package io.github.offlineglass.hook.adapters.bilibili

import android.content.Context
import io.github.offlineglass.hook.HookConfigReader

/** The caller snapshots view state. Never retain a home session for file I/O. */
internal fun writeHomeReport(context: Context, name: String, message: String) {
    val app = context.applicationContext ?: return
    HookConfigReader.onStartupWorker {
        app.getExternalFilesDir(null)?.resolve(name)?.writeText(message)
    }
}

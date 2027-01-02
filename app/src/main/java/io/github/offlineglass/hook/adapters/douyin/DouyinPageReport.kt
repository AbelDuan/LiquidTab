package io.github.offlineglass.hook.adapters.douyin

import android.content.Context
import io.github.offlineglass.hook.HookConfigReader

/** Snapshot UI values at the caller. No view, activity or mutable buffer crosses threads. */
internal fun writePageReport(context: Context, name: String, text: String) {
    val app = context.applicationContext ?: return
    HookConfigReader.onStartupWorker {
        app.getExternalFilesDir(null)?.resolve(name)?.writeText(text)
    }
}

package io.github.offlineglass.hook.adapters.chatgpt

import android.content.Context
import io.github.offlineglass.hook.HookConfigReader
import java.io.File

/** Bounded adapter-only diagnostics; contains no conversation text or image data. */
internal object ChatGptDiagnostics {
    private val states = linkedMapOf<String, String>()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var scheduled = false
    @Synchronized fun report(context: Context, stage: String, status: String) {
        if (states[stage] == status) return
        val app = context.applicationContext ?: return
        states[stage] = status
        if (scheduled) return
        scheduled = true
        handler.postDelayed({
            val snapshot = synchronized(this) {
                scheduled = false
                states.toMap()
            }
            HookConfigReader.onStartupWorker {
                val directory = app.getExternalFilesDir(null) ?: return@onStartupWorker
                File(directory, "liquidtab-chatgpt-status.txt").writeText(
                    snapshot.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                )
            }
        }, 500L)
    }
}

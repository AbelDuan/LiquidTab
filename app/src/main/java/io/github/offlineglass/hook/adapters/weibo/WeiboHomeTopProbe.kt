package io.github.offlineglass.hook.adapters.weibo

import android.content.Context
import android.os.SystemClock
import io.github.offlineglass.hook.HookConfigReader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** Probe on first use, then recheck a missing request only on a later event.
 * Keep the cold path, pre-draw and gesture callbacks free of storage access. */
internal class WeiboProbeRequest(private val name: String) {
    @Volatile private var file: File? = null
    private var probeAt = 0L
    @Volatile var written = 0
        private set

    fun due() = file != null || SystemClock.uptimeMillis() >= probeAt

    fun write(context: Context, line: String, limit: Int) {
        val app = context.applicationContext ?: return
        probeAt = SystemClock.uptimeMillis() + 15_000L
        // Only immutable diagnostics and the application context cross threads.
        HookConfigReader.onStartupWorker {
            if (written >= limit) return@onStartupWorker
            val target = file ?: app.getExternalFilesDir(null)?.resolve(name) ?: return@onStartupWorker
            // APPEND alone never creates a request that the user has removed.
            file = target.takeIf {
                it.isFile && runCatching {
                    Files.write(target.toPath(), line.toByteArray(), StandardOpenOption.APPEND)
                }.isSuccess
            }
            if (file != null) written++
        }
    }
}

internal object WeiboHomeTopProbe {
    private val request = WeiboProbeRequest("liquidtab-weibo-home-top-probe.txt")
    private var last = ""
    fun due() = request.written < 24 && request.due()

    fun record(context: Context, status: String) {
        if (!due() || request.written > 0 && last == status) return
        last = status
        request.write(context, "\n$status", 24)
    }
}

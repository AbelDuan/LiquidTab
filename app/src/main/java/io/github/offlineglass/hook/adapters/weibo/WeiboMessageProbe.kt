package io.github.offlineglass.hook.adapters.weibo

import android.content.Context

internal object WeiboMessageProbe {
    private val request = WeiboProbeRequest("liquidtab-weibo-message-probe.txt")
    fun record(context: Context, status: String) {
        val limit = if (status.startsWith("applied")) 32 else 16
        if (request.written >= limit) return
        if (!request.due()) return
        request.write(context, "\n$status", limit)
    }
}

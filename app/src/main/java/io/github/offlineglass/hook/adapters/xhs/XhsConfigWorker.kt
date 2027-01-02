package io.github.offlineglass.hook.adapters.xhs

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Configuration only. Keep provider reads off drawing and media work. */
internal val xhsConfigWorker = ThreadPoolExecutor(
    0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
    java.util.concurrent.ThreadFactory { task ->
        Thread(task, "LiquidTab-XhsConfig").apply { isDaemon = true }
    },
)

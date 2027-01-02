package io.github.offlineglass.hook.adapters.shortfeed

/** Uptime based, one deadline per uninterrupted stay. A pager item is not a page key. */
internal class FeedChromeDelay {
    companion object {
        const val BOTTOM_DIM = .6f
        // Keep both sets of glyphs on the same animated fraction, with distinct final opacities.
        fun topInk(bottom: Float): Float = 1f - .5f * ((1f - bottom) / (1f - BOTTOM_DIM)).coerceIn(0f, 1f)
    }

    private var page: Any? = null
    private var startedAt = 0L
    private var scheduled = 0L

    fun reset() {
        page = null
        scheduled = 0L
    }

    /** Returns elapsed milliseconds after the deadline or -1 while waiting. */
    fun elapsed(now: Long, key: Any, seconds: Int, wake: (Long) -> Unit): Long {
        if (key != page) {
            page = key
            startedAt = now
        }
        val deadline = startedAt + seconds.coerceIn(15, 120) * 1_000L
        if (scheduled != deadline) {
            scheduled = deadline
            if (now < deadline) wake(deadline - now)
        }
        return (now - deadline).coerceAtLeast(-1L)
    }
}

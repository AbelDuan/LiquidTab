package io.github.offlineglass.hook.adapters.douyin

/** Per-host invalidation of a missing action row. Never retain recycled pages. */
internal class DouyinActionPage {
    private var owner = java.lang.ref.WeakReference<Any>(null)
    private var wasSettled = false
    private var wasCompact = false
    private var neighbor = java.lang.ref.WeakReference<Any>(null)

    fun changed(page: Any?, settled: Boolean, compact: Boolean, incoming: Any? = null): Boolean {
        // Also handle a newly attached pager before its viewport is registered.
        val started = compact != wasCompact
        wasCompact = compact
        val entering = neighbor.get() !== incoming
        if (entering) neighbor = java.lang.ref.WeakReference(incoming)
        if (page == null) return started || entering
        val moved = owner.get() !== page
        if (moved) owner = java.lang.ref.WeakReference(page)
        val landed = !wasSettled && settled
        wasSettled = settled
        return moved || landed || entering || started
    }

    fun reset() {
        owner.clear()
        neighbor.clear()
        wasSettled = false
        wasCompact = false
    }
}

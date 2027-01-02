package io.github.offlineglass.hook.adapters.mi_gallery

/** Worker-owned. One external provider reference per connection. Never
 * confuse a missing reply with the explicit "disabled" configuration. */
internal class GallerySettingsLink<P: Any, V: Any>(
    private val acquire: () -> P,
    private val release: (P) -> Unit,
    private val query: (P, Boolean) -> V,
) {
    private var provider: P? = null
    private var backoff = 100L
    var retryAt = 0L
        private set
    var disconnected = false
        private set
    fun read(now: Long): V? {
        if (now < retryAt) return null
        val fresh = provider == null
        try {
            val endpoint = provider ?: acquire().also { provider = it }
            val value = query(endpoint, fresh)
            if (disconnected) println("gallery-footer settings reconnected")
            disconnected = false
            retryAt = 0L
            backoff = 100L
            return value
        } catch (failure: Exception) {
            val stale = provider
            provider = null
            if (stale != null) runCatching { release(stale) }
            if (!disconnected) {
                val reason = generateSequence<Throwable>(failure) { it.cause }.take(8).last()
                println("gallery-footer settings unavailable ${reason.javaClass.simpleName}, reconnecting")
            }
            disconnected = true
            retryAt = now + backoff
            backoff = (backoff * 2).coerceAtMost(5000L)
            return null
        }
    }
}

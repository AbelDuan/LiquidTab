package io.github.offlineglass.config

/** One immutable value. Concurrent cold readers may compute independently.
 * No setting lock, IPC, Activity reference, or wait on the publication worker. */
internal class SettingsRevisionCache<T : Any> {
    private class Entry<T>(val store: Any, val version: Long, val value: T)
    @Volatile private var entry: Entry<T>? = null

    fun read(store: Any, revision: () -> Long, load: () -> T): T {
        val before = revision()
        val cached = entry
        if (before > 0L && cached != null && store === cached.store && before == cached.version)
            return cached.value
        val next = load()
        if (before > 0L && before == revision()) entry = Entry(store, before, next)
        return next
    }
}

package io.github.offlineglass.hook.navigation

/** Window-session geometry, independent of focus, listeners and Android animators. */
internal class FeedCollapseMotion {
    private var retainedKey: Any? = null
    val retainsPageShape get() = retainedKey != null

    // A missing page stops gesture and dwell observation. Keep only the
    // opt-in page's immutable key, including across a suspended/recreated host.
    fun continuesPage(page: FeedCollapsePage?): Boolean {
        if (page == null) return retainsPageShape
        val same = page.retainOnHide && page.key == retainedKey
        retainedKey = if (page.retainOnHide) page.key else null
        return same
    }

    var progress = 0f
        private set
    var target = 0f
        private set

    fun request(collapsed: Boolean): Boolean {
        val next = if (collapsed) 1f else 0f
        if (next == target) return false
        target = next
        return true
    }

    fun advance(value: Float): Boolean {
        if (value == progress) return false
        progress = value
        return true
    }

    fun reset(): Boolean {
        retainedKey = null
        target = 0f
        return advance(0f)
    }
}

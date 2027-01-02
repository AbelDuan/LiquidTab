package io.github.offlineglass.hook.adapters.spotify

import android.os.SystemClock
import android.util.SparseArray
import android.view.View

/** Only the session's fixed content IDs. Each layout invalidates the
 * references before the next pre-draw, including rotation and page swaps. */
internal class SpotifyTopViews(private val content: View) {
    private val controls = SparseArray<View>()
    private val owners = SparseArray<View>()
    private var drawerRetryAt = 0L

    fun clear() {
        controls.clear()
        owners.clear()
        drawerRetryAt = 0L
    }

    fun find(root: View, id: Int, drawer: Boolean): View? {
        if (!root.isAttachedToWindow) return root.findViewById(id)
        val prior = controls[id]
        if (prior != null) {
            if (owners[id] === root && prior.id == id && prior.isAttachedToWindow) {
                var current: View? = prior
                while (current != null) {
                    if (current === root) return prior
                    current = current.parent as? View
                }
            }
            controls.remove(id)
            owners.remove(id)
        } else if (drawer && SystemClock.uptimeMillis() < drawerRetryAt) return null
        val view = root.findViewById<View>(id)
        if (view != null) { controls.put(id, view); owners.put(id, root) }
        // Only the stable drawer placeholder can miss repeatedly across
        // identical frames. New page toolbars need immediate discovery.
        if (drawer) drawerRetryAt = if (view == null) SystemClock.uptimeMillis() + 120L else 0L
        return view
    }
}

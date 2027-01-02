package io.github.offlineglass.hook.adapters.spotify

import android.os.SystemClock
import android.util.SparseArray
import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference

/** Fixed set of window-owned chrome IDs. Never used for a page's scrolling contents. */
internal class SpotifyWindowViews : ViewTreeObserver.OnGlobalLayoutListener {
    private val bindings = SparseArray<WeakReference<View>?>()
    private var root: WeakReference<View>? = null
    private var observer: ViewTreeObserver? = null
    private var recheckAt = 0L

    override fun onGlobalLayout() {
        bindings.clear()
        recheckAt = 0L
    }

    fun find(window: View, id: Int): View? {
        if (id == 0) return null
        if (!window.isAttachedToWindow || window.rootView !== window) return window.findViewById(id)
        if (root?.get() !== window || observer?.isAlive != true) {
            clear()
            root = WeakReference(window)
            observer = window.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
        }
        val index = bindings.indexOfKey(id)
        if (index >= 0) {
            val ref = bindings.valueAt(index)
            if (ref == null && SystemClock.uptimeMillis() < recheckAt) return null
            val view = ref?.get()
            if (view != null && view.id == id && view.isAttachedToWindow && view.rootView === window) return view
        }
        val view = window.findViewById<View>(id)
        if (view == null) {
            // Layout invalidates immediately. Also handle an in-place ID
            // change without forcing another draw or posting a timer.
            val now = SystemClock.uptimeMillis()
            if (now >= recheckAt) {
                for (i in bindings.size() - 1 downTo 0) if (bindings.valueAt(i) == null) bindings.removeAt(i)
                recheckAt = now + 250L
            }
        }
        bindings.put(id, view?.let(::WeakReference))
        return view
    }

    fun clear() {
        observer?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
        observer = null
        root = null
        onGlobalLayout()
    }
}

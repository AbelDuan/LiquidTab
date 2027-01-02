package io.github.offlineglass.hook.adapters.tiktok

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Navigation capability is independent of version-sensitive player factories. */
internal object TikTokNativeNavigation {
    private val schemas = HashMap<Class<*>, Boolean>()
    private val rows = WeakHashMap<View, WeakReference<ViewGroup>>()
    private val missUntil = WeakHashMap<View, Long>()
    private val position = IntArray(2)

    private fun cellSchema(type: Class<*>): Boolean = schemas.getOrPut(type) {
        runCatching {
            ImageView::class.java.isAssignableFrom(type.getMethod("getTabIcon").returnType) &&
                TextView::class.java.isAssignableFrom(type.getMethod("getTabTitleView").returnType) &&
                type.getMethod("getIconTabLogic").returnType != Void.TYPE &&
                ImageView::class.java.isAssignableFrom(type.getMethod("getRedDotVIew").returnType)
        }.getOrDefault(false)
    }

    /** Secondary observers can run before the host is installed or while the native
     * row is temporarily hidden. The actual first-layout scan never waits on them. */
    fun observe(root: View): ViewGroup? {
        val previous = rows[root]?.get()
        if (previous != null && previous.isAttachedToWindow && previous.rootView === root &&
            previous.childCount == 5 && previous.isShown) return previous
        val now = android.os.SystemClock.uptimeMillis()
        if (now < (missUntil[root] ?: 0L)) return null
        val value = find(root)
        if (value == null) missUntil[root] = now + 96L
        return value
    }

    fun find(root: View): ViewGroup? {
        rows[root]?.get()?.takeIf { it.isAttachedToWindow && it.isShown && it.rootView === root && it.childCount == 5 }
            ?.let { return it }
        val row = AdapterNavigationSearch.findFirst(root) { candidate ->
            if (!candidate.isAttachedToWindow || !candidate.isShown || candidate.childCount != 5 ||
                candidate.width < root.width * .8f || candidate.height <= 0 || candidate.height > root.height * .2f)
                return@findFirst false
            candidate.getLocationInWindow(position)
            if (position[1] < root.height * .65f) return@findFirst false
            val type = candidate.getChildAt(0).javaClass
            (1 until 5).all { candidate.getChildAt(it).javaClass === type } && cellSchema(type)
        }
        if (row != null) {
            rows[root] = WeakReference(row)
            missUntil.remove(root)
        }
        return row
    }
}

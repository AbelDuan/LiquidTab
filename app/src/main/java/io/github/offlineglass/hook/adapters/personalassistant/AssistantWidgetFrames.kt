package io.github.offlineglass.hook.adapters.personalassistant

import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** One passive listener per overlay window. Membership only changes at material bind/unbind. */
internal class AssistantWidgetFrames(private val once: Boolean = false, private val includeHidden: Boolean = false,
    private val update: (View) -> Unit) {
    private val groups = WeakHashMap<ViewTreeObserver, Group>()
    private val observed = WeakHashMap<View, Group>()

    private inner class Group(observer: ViewTreeObserver) : ViewTreeObserver.OnPreDrawListener {
        val tree = WeakReference(observer)
        var members = emptyArray<WeakReference<View>>()

        override fun onPreDraw(): Boolean {
            val batch = members
            val observer = tree.get()
            if (once) {
                unregister(this)
                for (ref in batch) ref.get()?.let { if (observed[it] === this) observed.remove(it) }
            }
            for (ref in batch) {
                val view = ref.get() ?: continue
                if (!view.isAttachedToWindow || view.viewTreeObserver !== observer) continue
                if (once || view.windowVisibility == View.VISIBLE && (includeHidden || view.isShown)) update(view)
            }
            return true
        }
    }

    fun add(view: View): Boolean {
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return false
        val previous = observed[view]
        if (previous?.tree?.get() === observer) return false
        if (previous != null) remove(view)
        val group = groups.getOrPut(observer) { Group(observer).also(observer::addOnPreDrawListener) }
        group.members += WeakReference(view)
        observed[view] = group
        return true
    }

    fun remove(view: View) {
        val group = observed.remove(view) ?: return
        val previous = group.members
        if (previous.size == 1) {
            group.members = emptyArray()
            unregister(group)
            return
        }
        // A draw in progress may still be iterating the previous array. Keep
        // snapshot semantics and size the temporary list once for bulk removal.
        val retained = ArrayList<WeakReference<View>>(previous.size - 1)
        for (ref in previous) {
            val member = ref.get() ?: continue
            if (member !== view) retained.add(ref)
        }
        group.members = retained.toTypedArray()
        if (retained.isEmpty()) unregister(group)
    }

    private fun unregister(group: Group) {
        group.tree.get()?.let { tree ->
            if (tree.isAlive) tree.removeOnPreDrawListener(group)
            if (groups[tree] === group) groups.remove(tree)
        }
    }
}

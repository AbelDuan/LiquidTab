package io.github.offlineglass.hook.adapters.huawei_health

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.ScrollView

/** Only the outer vertical viewport of each main page owns the end space. */
internal class HealthPageSpacing {
    private class Padding(var original: Int, val clip: Boolean, var applied: Int)
    private val owned = mutableMapOf<ViewGroup, Padding>()
    private var pager: ViewGroup? = null
    private var observedRoot: ViewGroup? = null
    private var observer: ViewTreeObserver? = null
    private var observedCount = -1
    private var dirty = true
    private val changed = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }
    private val position = IntArray(2)
    private var previousTop = -1
    private var budget = 0
    private val scrollTypes = mutableMapOf<Class<*>, Boolean>()

    fun update(host: View, source: ViewGroup?, enabled: Boolean, density: Float) {
        val root = source?.parent?.parent as? ViewGroup
        if (!enabled || root == null || !host.isShown || host.height <= 0) {
            clear()
            return
        }
        if (root !== observedRoot || observer?.isAlive != true) {
            clear()
            observedRoot = root
            observer = root.viewTreeObserver.also { it.addOnGlobalLayoutListener(changed) }
        }
        if (dirty || observedCount != root.childCount || (pager != null && pager?.parent !== root)) {
            observedCount = root.childCount
            var match: ViewGroup? = null
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index) as? ViewGroup ?: continue
                if (child.id == View.NO_ID || runCatching {
                        child.resources.getResourceEntryName(child.id)
                    }.getOrNull() != "hw_health_main_viewpager") continue
                if (match != null) { match = null; break }
                match = child
            }
            if (pager !== match) {
                owned.forEach { (view, state) -> restore(view, state) }
                owned.clear()
                previousTop = -1
            }
            pager = match
            dirty = match != null
        }
        val pages = pager ?: return
        host.getLocationInWindow(position)
        val top = position[1] - (8f * density).toInt()
        if (!dirty && previousTop == top) return
        dirty = false
        previousTop = top
        owned.entries.removeAll { (view, state) ->
            var parent = view.parent
            while (parent != null && parent !== pages) parent = parent.parent
            if (parent === pages) false else {
                restore(view, state)
                true
            }
        }
        budget = 320
        visit(pages, pages.width, pages.height, top, 0)
    }

    private fun visit(view: ViewGroup, width: Int, height: Int, top: Int, depth: Int) {
        if (--budget < 0 || depth > 18 || view.visibility != View.VISIBLE ||
            view.width < width * .7f || view.height < height * .35f) return
        val scroll = scrollTypes.getOrPut(view.javaClass) {
            view is ScrollView || view is AbsListView ||
                generateSequence<Class<*>>(view.javaClass) { it.superclass }.take(12).any {
                    it.name == "androidx.recyclerview.widget.RecyclerView" ||
                        it.name == "androidx.core.widget.NestedScrollView"
                }
        }
        if (scroll) {
            view.getLocationInWindow(position)
            val overlap = position[1] + view.height - top
            if (overlap > height / 2) return
            val state = owned.getOrPut(view) { Padding(view.paddingBottom, view.clipToPadding, view.paddingBottom) }
            if (view.paddingBottom != state.applied) state.original = view.paddingBottom
            state.applied = maxOf(state.original, overlap)
            val clip = state.clip && state.applied == state.original
            if (view.clipToPadding != clip) view.clipToPadding = clip
            if (view.paddingBottom != state.applied) {
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, state.applied)
            }
            return
        }
        for (i in 0 until minOf(view.childCount, 64)) {
            if (budget <= 0) break
            val child = view.getChildAt(i) as? ViewGroup ?: continue
            visit(child, width, height, top, depth + 1)
        }
    }

    private fun restore(view: ViewGroup, state: Padding) {
        if (view.paddingBottom == state.applied && state.applied != state.original) {
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, state.original)
        }
        if (!view.clipToPadding && state.clip) view.clipToPadding = true
    }

    fun clear() {
        observer?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(changed)
        observer = null
        observedRoot = null
        observedCount = -1
        pager = null
        owned.forEach { (view, state) -> restore(view, state) }
        owned.clear()
        dirty = true
    }
}

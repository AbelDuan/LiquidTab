package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup

/** Owns only the native home feed's old header reservation, never the controls. */
internal class XhsTopViewport {
    private data class Layout(
        val params: ViewGroup.MarginLayoutParams, val margin: Int,
        val fields: Constraints?, val top: Int?, val below: Int?,
    )
    private val layouts = LinkedHashMap<View, Layout>()
    private data class Padding(val top: Int, val clip: Boolean)
    private val padding = LinkedHashMap<ViewGroup, Padding>()
    private var targets = emptyList<View>()
    private var lists = emptyList<ViewGroup>()
    private var pager: ViewGroup? = null
    private val channels = LinkedHashMap<View, ViewGroup?>()
    private var checkPages = true

    fun layoutChanged() { checkPages = true }

    // Each Explore page has its own refresh container. Ordinary channels and live
    // use a plain RecyclerView. Never descend into cards or the panel's list.
    private fun channelList(page: View): ViewGroup? {
        var remaining = 64
        var match: ViewGroup? = null
        fun visit(view: View, depth: Int): Boolean {
            if (--remaining < 0 || depth > 10) return false
            if (view !is ViewGroup || XhsTopBinding.isRecycler(view)) return true
            if (generateSequence(view.javaClass as Class<*>?) { it.superclass }
                    .any { it.name == "androidx.swiperefreshlayout.widget.SwipeRefreshLayout" }) {
                for (index in 0 until view.childCount) {
                    val child = view.getChildAt(index) as? ViewGroup ?: continue
                    if (!XhsTopBinding.isRecycler(child)) continue
                    if (match != null) return false
                    match = child
                }
                return true
            }
            for (index in 0 until view.childCount) if (!visit(view.getChildAt(index), depth + 1)) return false
            return true
        }
        return if (visit(page, 0)) match else null
    }

    private fun updatePages() {
        if (!checkPages) return
        checkPages = false
        val owner = pager?.takeIf { it.isAttachedToWindow }
        channels.keys.removeAll { owner == null || it.parent !== owner }
        if (owner != null) for (index in 0 until owner.childCount) {
            val page = owner.getChildAt(index)
            if (channels[page]?.isAttachedToWindow != true) channels[page] = channelList(page)
        }
        val iterator = padding.entries.iterator()
        while (iterator.hasNext()) {
            val (view, saved) = iterator.next()
            if (view !in lists && view !in channels.values) {
                restorePadding(view, saved)
                iterator.remove()
            }
        }
    }
    private data class Constraints(val top: java.lang.reflect.Field, val below: java.lang.reflect.Field)
    private val constraints = HashMap<Class<*>, Constraints?>()
    fun discover(root: ViewGroup) {
        val found = ArrayList<View>()
        val scrolling = ArrayList<ViewGroup>()
        var explore: ViewGroup? = null
        fun walk(view: View) {
            if (view is io.github.offlineglass.hook.adapters.AdapterOwnedOverlay || view is io.github.offlineglass.hook.GlassHostLayout) return
            when (view.javaClass.name) {
                "com.xingin.xhs.homepage.explorefeed.smoothexplore.SmoothExploreView" ->
                    XhsTopBinding.find(view) { it.javaClass.name == "androidx.coordinatorlayout.widget.CoordinatorLayout" }
                        ?.let(found::add)
                "com.xingin.xhs.homepage.followfeed.page.feed.BiserialFollowView" -> found.add(view)
                "com.xingin.xhs.homepage.homechannel.viewpager.ExploreViewPager" -> {
                    explore = view as? ViewGroup
                    return
                }
                "com.xingin.xhs.homepage.explorefeed.mainfeed.view.FeedRecyclerView",
                "com.xingin.xhs.homepage.followfeed.widgets.view.FollowFeedRecyclerView" ->
                    (view as? ViewGroup)?.let(scrolling::add)
            }
            if (view is ViewGroup && !XhsTopBinding.isRecycler(view))
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root); targets = found; lists = scrolling
        pager = explore
        channels.clear()
        checkPages = true
    }
    fun update(headerBottom: Int) {
        for (view in targets) {
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            // CoordinatorLayout lives inside SmoothExploreView's ConstraintLayout.
            val type = lp.javaClass
            if (!constraints.containsKey(type)) constraints[type] = runCatching {
                Constraints(type.getField("topToTop"), type.getField("topToBottom"))
            }.getOrNull()
            val fields = constraints[type]
            if (fields == null && view.javaClass.name == "androidx.coordinatorlayout.widget.CoordinatorLayout") continue
            if (layouts[view]?.params !== lp) {
                // The generic LayoutParams copy constructor loses native constraint anchors.
                layouts[view] = Layout(lp, lp.topMargin, fields, fields?.top?.getInt(lp), fields?.below?.getInt(lp))
            }
            var changed = false
            if (lp.topMargin != 0) { lp.topMargin = 0; changed = true }
            fields?.let {
                if (fields.top.getInt(lp) != 0) { fields.top.setInt(lp, 0); changed = true }
                if (fields.below.getInt(lp) != -1) { fields.below.setInt(lp, -1); changed = true }
            }
            if (changed) view.layoutParams = lp
        }
        updatePages()
        for (list in lists) applyInset(list, headerBottom)
        for (list in channels.values) if (list != null) applyInset(list, headerBottom)
    }
    private fun applyInset(list: ViewGroup, headerBottom: Int) {
        if (!list.isAttachedToWindow) return
        val saved = padding.getOrPut(list) { Padding(list.paddingTop, list.clipToPadding) }
        XhsFeedInset.apply(list, saved.top + headerBottom)
        if (list.clipToPadding) list.clipToPadding = false
    }
    private fun restorePadding(view: ViewGroup, saved: Padding) {
        view.setPadding(view.paddingLeft, saved.top, view.paddingRight, view.paddingBottom)
        view.clipToPadding = saved.clip
    }
    fun restore() {
        layouts.forEach { (view, saved) ->
            val params = saved.params
            if (view.layoutParams !== params) return@forEach
            if (params.topMargin == 0) params.topMargin = saved.margin
            saved.fields?.let {
                if (it.top.getInt(params) == 0 && saved.top != null) it.top.setInt(params, saved.top)
                if (it.below.getInt(params) == -1 && saved.below != null) it.below.setInt(params, saved.below)
            }
            view.layoutParams = params
        }
        layouts.clear()
        padding.forEach(::restorePadding)
        channels.clear()
        checkPages = true
        padding.clear()
    }
}

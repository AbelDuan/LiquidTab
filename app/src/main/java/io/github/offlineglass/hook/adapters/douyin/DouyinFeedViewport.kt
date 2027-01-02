package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout

/** Expand only the verified feed pager's viewport ancestors, never its controls/player texture. */
internal object DouyinFeedViewport {
    private val viewportLayers = java.util.WeakHashMap<View, Boolean>()
    private data class PagerApi(val current: java.lang.reflect.Method?, val adapter: java.lang.reflect.Method?)
    private val apis = object : ClassValue<PagerApi>() {
        override fun computeValue(type: Class<*>): PagerApi = runCatching {
            val current = type.getMethod("getCurrentItem")
            val adapter = type.getMethod("getAdapter")
            require(current.returnType == Int::class.javaPrimitiveType && !adapter.returnType.isPrimitive)
            PagerApi(current, adapter)
        }.getOrDefault(PagerApi(null, null))
    }
    private class Chain(val layers: List<java.lang.ref.WeakReference<View>>, val boundary: java.lang.ref.WeakReference<View>) {
        fun matches(pager: ViewGroup): Boolean {
            var node: View? = pager
            for (ref in layers) {
                val layer = ref.get() ?: return false
                if (node !== layer || !layer.isAttachedToWindow) return false
                node = layer.parent as? View
            }
            return node != null && node === boundary.get()
        }
    }
    private val chains = java.util.WeakHashMap<ViewGroup, Chain>()

    // A unique, still attached chain narrows discovery. The holder and its
    // interactive row must independently pass the structural tests.
    fun actionPager(root: View, bounds: android.graphics.Rect): ViewGroup? {
        if (chains.size > 8) return null
        var owner: ViewGroup? = null
        for (pager in chains.keys) {
            if (!pager.isAttachedToWindow || pager.rootView !== root || !pager.isShown ||
                !pager.getGlobalVisibleRect(bounds) || bounds.width() < root.width * .75f ||
                bounds.height() < root.height * .6f || pager.childCount !in 1..12) continue
            if (chains[pager]?.matches(pager) != true) continue
            if (owner != null) return null
            owner = pager
        }
        return owner
    }
    fun owns(view: View): Boolean = viewportLayers.containsKey(view)

    // The mall can restore the native reservation while the video pager is
    // offscreen. Repair the verified layers before its first exposed strip.
    fun refreshDuringHandoff(window: View, release: (View) -> Unit) {
        if (chains.size > 8) return
        for ((pager, chain) in chains) {
            if (pager.rootView !== window || !pager.isShown || !chain.matches(pager) ||
                pager.childCount !in 1..12 || (0 until pager.childCount).none {
                    pager.getChildAt(it).javaClass.name == HOLDER
                }) continue
            for (ref in chain.layers) ref.get()?.let { fill(it, release) }
        }
    }

    private const val HOLDER = "com.ss.android.ugc.aweme.ad.feed.VideoViewHolderRootView"
    fun fillFromPage(page: View, release: (View) -> Unit) {
        if (page.javaClass.name != HOLDER) return
        val pager = page.parent as? ViewGroup ?: return
        chains[pager]?.let { cached ->
            if (cached.matches(pager)) {
                for (ref in cached.layers) ref.get()?.let { fill(it, release) }
                return
            }
            chains.remove(pager)
        }
        // Native pager capabilities + actual native holder ownership confirm this chain.
        val api = apis.get(pager.javaClass)
        if (api.current == null || runCatching { api.adapter?.invoke(pager) != null }.getOrDefault(false).not()) return
        val chain = ArrayList<View>()
        var node: View? = pager
        repeat(12) {
            val current = node ?: return@repeat
            // Two verified containers: the ordinary tab and a nested full-feed
            // tab with an extra touch layer. Stop at its outer page boundary.
            val fullFeed = current.javaClass.name == "com.ss.android.ugc.aweme.views.CheckHiddenFrameLayout" &&
                chain.lastOrNull()?.javaClass?.simpleName == "SkyLightTouchEventFrameLayout"
            if (fullFeed || current.javaClass.name == "com.ss.android.ugc.aweme.feed.ui.LayoutCheckFrameLayout") {
                if (chain.none { it.javaClass.name == "com.ss.android.ugc.aweme.feed.ui.LayoutCheckRefreshLayout" }) return
                if (chain.any { it.width < pager.width * .8f || it.height < pager.height * .6f }) return
                if (fullFeed) chain.add(current)
                val boundary = if (fullFeed) current.parent as? View ?: return else current
                chains[pager] = Chain(chain.map { java.lang.ref.WeakReference(it) }, java.lang.ref.WeakReference(boundary))
                chain.forEach { fill(it, release) }
                return
            }
            chain.add(current)
            node = current.parent as? View
        }
    }
    private fun fill(layer: View, release: (View) -> Unit) {
        viewportLayers[layer] = true
        release(layer)
        val lp = layer.layoutParams ?: return
        var changed = false
        if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT) { lp.height = -1; changed = true }
        if (lp is ViewGroup.MarginLayoutParams && lp.bottomMargin != 0) { lp.bottomMargin = 0; changed = true }
        if (lp is RelativeLayout.LayoutParams && lp.getRule(RelativeLayout.ABOVE) != 0) {
            lp.removeRule(RelativeLayout.ABOVE); changed = true
        }
        if (changed) layer.layoutParams = lp
        if (layer is ViewGroup && layer.paddingBottom != 0)
            layer.setPadding(layer.paddingLeft, layer.paddingTop, layer.paddingRight, 0)
    }
}

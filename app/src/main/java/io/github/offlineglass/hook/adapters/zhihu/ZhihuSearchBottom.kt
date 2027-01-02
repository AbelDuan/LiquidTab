@file:Suppress("DEPRECATION")

package io.github.offlineglass.hook.adapters.zhihu

import android.graphics.Color
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ScrollView

/** HostActivity reserves systemBars.bottom on the keyboard host and draws
 * a separate bottom fill. Leave that inset listener and the sibling overlay
 * and snackbar measurements alone. Only expand the search fragment. */
internal class ZhihuSearchBottom(
    private val host: ViewGroup,
    private val window: Window,
    private val ids: SearchIds,
) {
    private var frame: FrameLayout? = null
    private var fragment: ViewGroup? = null
    private var fill: View? = null
    private var margin = 0
    private var clipping = true
    private var opacity = 1f
    private var navColor = Color.TRANSPARENT
    private var contrast = false
    private var inset = 0
    private var list: ViewGroup? = null
    private var padding = 0
    private var clipList = true
    private var extra = 0
    private var warned = false

    fun update(scroll: ViewGroup?) {
        val insets = host.rootWindowInsets ?: return
        val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        if (bottom == 0 || insets.isVisible(WindowInsets.Type.ime()) ||
            insets.getInsets(WindowInsets.Type.ime()).bottom > bottom) {
            release()
            return
        }
        val root = host.direct(ids.id("content_container")) as? FrameLayout
        val page = root?.direct(ids.id("fragment_container")) as? ViewGroup
        val params = page?.layoutParams as? FrameLayout.LayoutParams
        if (root == null || page == null || params == null || root.height != host.height ||
            root.paddingBottom < bottom || params.height != ViewGroup.LayoutParams.MATCH_PARENT ||
            host.childCount > 16) {
            release()
            return
        }
        val strip = (0 until host.childCount).map { host.getChildAt(it) }.singleOrNull {
            val lp = it.layoutParams as? FrameLayout.LayoutParams
            it !is ViewGroup && it.id == View.NO_ID && !it.isClickable && !it.isFocusable &&
                it.parent === root.parent && it.width == root.width && it.bottom == host.height &&
                it.height == bottom && lp != null && (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM
        }
        if (strip == null) {
            if (!warned) Log.w(ZhihuSearchPage.TAG, "Missing or ambiguous navigation inset backing")
            warned = true
            release()
            return
        }
        warned = false
        if (fragment !== page || fill !== strip || frame !== root) {
            release()
            frame = root
            fragment = page
            fill = strip
            margin = params.bottomMargin
            clipping = root.clipToPadding
            opacity = strip.alpha
            navColor = window.navigationBarColor
            contrast = window.isNavigationBarContrastEnforced
        }
        inset = bottom
        if (params.bottomMargin != margin - bottom) {
            params.bottomMargin = margin - bottom
            page.requestLayout()
        }
        if (root.clipToPadding) root.clipToPadding = false
        if (strip.alpha != 0f) strip.alpha = 0f
        if (window.isNavigationBarContrastEnforced) window.isNavigationBarContrastEnforced = false
        if (window.navigationBarColor != Color.TRANSPARENT) window.navigationBarColor = Color.TRANSPARENT
        attach(scroll)
    }

    fun attach(scroll: ViewGroup?) {
        if (inset == 0) return
        if (list !== scroll) {
            restoreList()
            list = scroll
            if (scroll != null) {
                padding = scroll.paddingBottom
                clipList = scroll.clipToPadding
            }
        }
        if (scroll == null) return
        // Keep the final row reachable above the handle. Android ScrollView
        // includes this padding in maxScrollY. RecyclerView's top inset and
        // clipToPadding are already owned by SearchInput.
        if (scroll is ScrollView && scroll.clipToPadding) scroll.clipToPadding = false
        if (scroll.paddingBottom != padding + extra) padding = scroll.paddingBottom
        extra = inset
        if (scroll.paddingBottom != padding + extra)
            scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, padding + extra)
    }

    private fun restoreList() {
        list?.let {
            if (it.paddingBottom == padding + extra)
                it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, padding)
            if (it is ScrollView) it.clipToPadding = clipList
        }
        list = null
        extra = 0
    }

    fun release() {
        restoreList()
        val page = fragment ?: return
        val params = page.layoutParams as? FrameLayout.LayoutParams
        if (params != null && params.bottomMargin == margin - inset) {
            params.bottomMargin = margin
            page.requestLayout()
        }
        frame?.clipToPadding = clipping
        fill?.let { if (it.alpha == 0f) it.alpha = opacity }
        if (window.navigationBarColor == Color.TRANSPARENT) window.navigationBarColor = navColor
        if (!window.isNavigationBarContrastEnforced) window.isNavigationBarContrastEnforced = contrast
        frame = null
        fill = null
        fragment = null
        inset = 0
    }
}

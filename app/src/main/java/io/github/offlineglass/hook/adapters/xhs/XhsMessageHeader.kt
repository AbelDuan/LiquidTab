package io.github.offlineglass.hook.adapters.xhs

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.glasmio.TopGradientView
import kotlin.math.roundToInt

/** Keep the native title, menu, search and their click/accessibility handlers.
 * Only the disjoint refresh subtree supplies the glass and progressive blur. */
internal class XhsMessageHeader private constructor(
    private val column: ViewGroup,
    private val title: RelativeLayout,
    private val search: View,
    private val menu: View,
    private val pager: ViewGroup,
    private val status: View?,
    private val refresh: ViewGroup,
    private val feed: ViewGroup,
    config: GlassConfig,
) {
    private val pagerMargin = (pager.layoutParams as? LinearLayout.LayoutParams)?.topMargin ?: 0
    private val titleMargin = (title.layoutParams as LinearLayout.LayoutParams).topMargin
    private val listMargin = (refresh.layoutParams as LinearLayout.LayoutParams).topMargin
    private val padding = feed.paddingTop
    private val z = title.translationZ
    private val clip = title.clipChildren
    private val clipPadding = title.clipToPadding
    private var background = title.background
    private var dark: Boolean? = null
    private val context = title.context
    private val gradient = TopGradientView(context)
    private val layers = listOf(refresh)
    private val glass = XhsTopMaterial.create(context, config, column, { layers })
    private var snapshot = config
    private val underlay = object : FrameLayout(context), AdapterOwnedOverlay {
        override fun dispatchTouchEvent(ev: MotionEvent) = false
    }.apply {
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(gradient, FrameLayout.LayoutParams(-1, 1))
        addView(glass, FrameLayout.LayoutParams(1, 1))
    }

    init {
        title.addView(underlay, 0, RelativeLayout.LayoutParams(-1, -1))
        title.clipChildren = false
        title.clipToPadding = false
        title.translationZ = maxOf(z, refresh.z + 1f)
    }

    fun valid() = title.parent === column && underlay.parent === title && search.parent === title &&
        menu.parent === title && refresh.parent === column && feed.parent === refresh &&
        (status == null || status.isAttachedToWindow)

    private fun dp(value: Int) = (value * title.resources.displayMetrics.density).roundToInt()

    private fun setMargin(view: View, margin: Int) {
        val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
        if (params.topMargin != margin) {
            params.topMargin = margin
            view.layoutParams = params
        }
    }

    fun update(config: GlassConfig) {
        if (title.background != null) {
            background = title.background
            title.background = null
        }
        // This page normally starts below a separate status spacer. Transfer its
        // reservation to the title, then let the list occupy the entire column.
        // StatusBarView measures itself to the system inset even with a zero
        // LayoutParams height. Use its measured extent exactly once.
        val inset = if (status?.visibility == View.VISIBLE) status.height else 0
        if (status != null) setMargin(pager, pagerMargin - inset)
        val top = inset + titleMargin
        val extent = top + title.height
        setMargin(title, top)
        setMargin(refresh, listMargin - extent)
        val wanted = padding + extent
        XhsFeedInset.apply(feed, wanted)
        val night = XhsTopTheme.dark(context, config.themeMode)
        if (night != dark) {
            dark = night
            gradient.background = XhsTopTheme.statusGradient(night)
        }
        val height = extent + dp(6)
        if (gradient.layoutParams.height != height) gradient.layoutParams = gradient.layoutParams.apply { this.height = height }
        gradient.translationY = -top.toFloat()
        gradient.updateBlur(config.topGradientBlurEnabled, refresh)
        if (snapshot !== config) {
            glass.syncAdapterConfig(config)
            snapshot = config
        }
        val left = (minOf(search.left, menu.left) - dp(9)).coerceAtLeast(0)
        val right = (maxOf(search.right, menu.right) + dp(9)).coerceAtMost(title.width)
        val h = minOf(dp(40), title.height)
        val params = glass.layoutParams as FrameLayout.LayoutParams
        if (params.width != right - left || params.height != h || params.leftMargin != left ||
            params.topMargin != (title.height - h) / 2) {
            params.leftMargin = left
            params.topMargin = (title.height - h) / 2
            params.width = right - left
            params.height = h
            glass.layoutParams = params
        }
    }

    fun restore() {
        title.removeView(underlay)
        title.translationZ = z
        title.clipChildren = clip
        title.clipToPadding = clipPadding
        if (title.background == null) title.background = background
        if (status != null) setMargin(pager, pagerMargin)
        setMargin(title, titleMargin)
        setMargin(refresh, listMargin)
        feed.setPadding(feed.paddingLeft, padding, feed.paddingRight, feed.paddingBottom)
    }

    companion object {
        fun bind(page: ViewGroup, column: ViewGroup, refresh: ViewGroup, feed: ViewGroup,
                 config: GlassConfig): XhsMessageHeader? {
            if (column !is LinearLayout || column.orientation != LinearLayout.VERTICAL ||
                refresh.layoutParams !is LinearLayout.LayoutParams) return null
            val title = column.uniqueChild { it is RelativeLayout && it.isShown && it.bottom <= refresh.top }
                as? RelativeLayout ?: return null
            if (title.height <= 0 || title.layoutParams !is LinearLayout.LayoutParams) return null
            val label = title.uniqueChild { it is TextView && it.isShown } ?: return null
            val search = title.uniqueChild { it is ImageView && it.isClickable && it.left >= label.right } ?: return null
            val menu = title.uniqueChild { it is ViewGroup && it.left >= search.right && it.isShown } ?: return null
            val pager = page.parent as? ViewGroup ?: return null
            val content = pager.parent as? ViewGroup ?: return null
            val status = content.uniqueChild { it.javaClass.name == "com.xingin.matrix.base.widgets.StatusBarView" }
                ?.takeIf { pager.layoutParams is LinearLayout.LayoutParams && content.indexOfChild(it) + 1 == content.indexOfChild(pager) }
            return XhsMessageHeader(column, title, search, menu, pager, status, refresh, feed, config)
        }
    }
}

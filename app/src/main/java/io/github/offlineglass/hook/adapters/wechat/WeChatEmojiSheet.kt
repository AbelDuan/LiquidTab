package io.github.offlineglass.hook.adapters.wechat

import android.content.res.ColorStateList
import android.graphics.Rect
import android.widget.Button
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.offlineglass.config.GlassConfig
import kotlin.math.roundToInt

/** A single Glasmio sheet behind the native category strip and scrolling emoji pages. */
internal class WeChatEmojiSheet(private val host: ViewGroup, private val scene: View) {
    private inner class Parts(
        val panel: ViewGroup, val column: LinearLayout, val tabs: ViewGroup, val tabFill: View,
        val categories: ViewGroup, val bounce: ViewGroup, val pages: ViewGroup,
    ) {
        val backgrounds = mutableListOf<View>(panel, column, tabs, tabFill, categories, bounce, pages)
        val keys = mutableListOf<Key>()

        init {
            // The pager can replace its page on category switches. Inspect only
            // the mounted page shells and never descend into either recycler.
            if (pages.childCount <= 8) for (i in 0 until pages.childCount) {
                val page = pages.getChildAt(i) as? ViewGroup ?: continue
                val handle = page.only { it.javaClass.name == "com.tencent.mm.view.EmojiPanelSlideIndicatorView" }
                    ?: continue
                val list = page.only { it.javaClass.name == "com.tencent.mm.emoji.panel.EmojiPanelRecyclerView" }
                    ?: continue
                backgrounds.add(page)
                backgrounds.add(handle)
                backgrounds.add(list)
                val send = page.only { it is Button } ?: continue
                val delete = page.only { it.javaClass == View::class.java && !it.isClickable } ?: continue
                keys.add(Key(send))
                keys.add(Key(delete))
            }
        }

        fun valid(host: ViewGroup) = panel.parent === host && column.parent === panel &&
            tabs.parent === column && bounce.parent === column && pages.parent === bounce &&
            categories.parent === tabs && tabFill.parent === tabs
    }

    private class Key(private val view: View) {
        private val original = view.backgroundTintList
        private var applied: ColorStateList? = null

        fun update(dark: Boolean) {
            if (view.isEnabled) return restore()
            val tint = if (dark) DARK_KEY else LIGHT_KEY
            if (view.backgroundTintList === tint) return
            view.backgroundTintList = tint
            applied = tint
        }

        fun restore() {
            if (applied != null && view.backgroundTintList === applied) view.backgroundTintList = original
            applied = null
        }
    }

    private var parts: Parts? = null
    private var glass: WeChatConversationGlassPanel? = null
    private val bounds = Rect()
    private var dirty = true
    private var missed = false
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> dirty = true }

    init { host.addOnLayoutChangeListener(layout) }

    fun update(footer: FrameLayout, settings: GlassConfig): Boolean {
        if (!host.isShown || host.width <= 0 || host.height <= 0) return hide()
        if (dirty || parts?.valid(host) == false) {
            dirty = false
            val candidate = resolve()
            val previous = parts
            if (candidate?.backgrounds != previous?.backgrounds || previous?.valid(host) == false) {
                hide()
                previous?.pages?.removeOnLayoutChangeListener(layout)
                parts = candidate
                candidate?.pages?.addOnLayoutChangeListener(layout)
            }
        }
        val current = parts ?: return false
        val panel = current.panel
        if (!panel.isShown || !current.column.isShown || panel.width <= 0 || panel.height <= 0) return hide()

        // ChattingScrollLayout moves the whole footer. Stay in footer coordinates
        // so expansion and IME handoff need no independent position animation.
        bounds.set(0, 0, panel.width, panel.height)
        footer.offsetDescendantRectToMyCoords(panel, bounds)
        val density = panel.resources.displayMetrics.density
        val gap = minOf((4f * density).roundToInt(), current.tabs.height / 12)
        bounds.top += gap
        val short = minOf(bounds.width(), bounds.height())
        if (short <= 0) return hide()
        val radius = minOf(16f * density, short / 2f)
        val corners = (radius * 100f / short).coerceAtMost(50f)
        val surface = glass ?: WeChatConversationGlassPanel(
            footer.context, scene, settings, bounds.height() / density, corners, shadowOpacity = .5f
        ).also {
            footer.addView(it, 0, FrameLayout.LayoutParams(-1, -1))
            it.layout(0, 0, footer.width, footer.height)
            glass = it
        }
        // Preserve item backgrounds (selection, badges and pressed/disabled states).
        WeChatChatComposerGlass.refreshBackgroundMask(host)
        for (view in current.backgrounds) WeChatChatComposerGlass.refreshBackgroundMask(view)
        surface.alpha = host.alpha * panel.alpha * current.column.alpha
        surface.update(settings, bounds.left, bounds.top, bounds.width(), bounds.height(), corners)
        surface.updateComposerShape(false, false, radius, continuousInput = true)
        for (key in current.keys) key.update(surface.isDarkGlass())
        return true
    }

    fun hide(): Boolean {
        val old = glass ?: return false
        glass = null
        parts?.keys?.forEach(Key::restore)
        parts?.backgrounds?.forEach(WeChatChatComposerGlass::restoreBackground)
        WeChatChatComposerGlass.restoreBackground(host)
        (old.parent as? ViewGroup)?.removeView(old)
        return false
    }

    fun dispose() {
        host.removeOnLayoutChangeListener(layout)
        parts?.pages?.removeOnLayoutChangeListener(layout)
        hide()
        parts = null
    }

    // Only the small, fixed shell is inspected. No traversal of stickers, grid
    // cells, user text or the recycler's recycled children.
    private fun resolve(): Parts? {
        val panel = host.only { it.javaClass.name == "com.tencent.mm.view.SmileyPanelImpl" } as? ViewGroup
            ?: return null
        val column = panel.only { it is LinearLayout && it.orientation == LinearLayout.VERTICAL }
            as? LinearLayout ?: return missing()
        if (column.childCount != 2) return missing()
        val tabs = column.getChildAt(0) as? ViewGroup ?: return missing()
        val bounce = column.getChildAt(1) as? ViewGroup ?: return missing()
        val fill = tabs.only { it.javaClass == View::class.java && !it.isClickable } ?: return missing()
        val categories = tabs.only { it.javaClass.name == "androidx.recyclerview.widget.RecyclerView" }
            as? ViewGroup ?: return missing()
        val pages = bounce.only { it.javaClass.name == "com.tencent.mm.emoji.panel.EmojiPanelGroupView" }
            as? ViewGroup ?: return missing()
        missed = false
        return Parts(panel, column, tabs, fill, categories, bounce, pages)
    }

    private fun missing(): Parts? {
        if (!missed) Log.d("LiquidTabWeChat", "Emoji category strip or page group missing/ambiguous")
        missed = true
        return null
    }

    private companion object {
        val LIGHT_KEY = ColorStateList.valueOf(0x13000000)
        val DARK_KEY = ColorStateList.valueOf(0x20ffffff)
    }

    private inline fun ViewGroup.only(test: (View) -> Boolean): View? {
        if (childCount > 12) return null
        var result: View? = null
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!test(child)) continue
            if (result != null) return null
            result = child
        }
        return result
    }
}

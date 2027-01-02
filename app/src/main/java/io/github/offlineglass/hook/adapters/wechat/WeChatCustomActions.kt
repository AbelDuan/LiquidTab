package io.github.offlineglass.hook.adapters.wechat

import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.globalGlassBottomGapPx
import io.github.offlineglass.hook.scaleBottomBarMarginPx

/** Native custom menu stays in its weighted chat layout, above the message scene. */
internal class WeChatCustomActions {
    private var bound: Binding? = null
    private var nextProbe = 0L

    fun clear() {
        val old = bound ?: return
        bound = null
        WeChatUiStartup.attempt("custom footer release") { old.restore() }
    }

    fun update(scroll: ViewGroup, scene: View, source: ViewGroup?, settings: GlassConfig, width: Int, ime: Boolean, now: Long): View? {
        // Sampling a parent of the panel creates a cyclic hardware display list.
        // Only accept the direct native branch owning the verified message list.
        if (ime || scene !is FrameLayout || source == null || source.parent !== scene || width <= 0) {
            clear()
            return null
        }
        return try {
            val active = bound?.takeIf { it.source === source && it.valid(scroll) } ?: run {
                clear()
                if (now < nextProbe) return null
                nextProbe = now + 400L
                bind(scroll, scene, source)?.also { bound = it } ?: return null
            }
            active.render(settings, width)
        } catch (error: Throwable) {
            clear()
            nextProbe = now + 5000L
            android.util.Log.w("LiquidTabWeChat", "Custom action row unavailable", error)
            null
        }
    }

    private fun bind(scroll: ViewGroup, scene: FrameLayout, source: ViewGroup): Binding? {
        if (scroll.childCount > 32) return null
        val row = (0 until scroll.childCount).map(scroll::getChildAt).filterIsInstance<LinearLayout>()
            .singleOrNull { WeChatChatInsets.hasType(it, "com.tencent.mm.ui.chatting.ChatFooterCustom") }
            ?: return null
        if (row.orientation != LinearLayout.HORIZONTAL || row.childCount !in 1..8) return null
        val groups = (0 until row.childCount).map(row::getChildAt).filterIsInstance<LinearLayout>()
        val strip = groups.singleOrNull {
            it.orientation == LinearLayout.HORIZONTAL && it.childCount in 1..12 &&
                (it.layoutParams as? LinearLayout.LayoutParams)?.weight?.let { w -> w > 0f } == true
        } ?: return null
        return Binding(scene, source, row, groups, strip)
    }

    private class Binding(
        val scene: FrameLayout, val source: ViewGroup, val row: LinearLayout, val groups: List<LinearLayout>, val strip: LinearLayout,
    ) {
        private val count = row.childCount
        private val left = row.paddingLeft
        private val right = row.paddingRight
        private val originalY = row.translationY
        private val position = IntArray(2)
        private val backgrounds = groups + row + (0 until strip.childCount).map(strip::getChildAt)
        private var panel: WeChatConversationGlassPanel? = null
        private var shift = 0f

        fun valid(scroll: ViewGroup) = row.parent === scroll && row.childCount == count &&
            groups.all { it.parent === row } && strip.childCount == backgrounds.size - groups.size - 1 &&
            (0 until strip.childCount).all { strip.getChildAt(it) === backgrounds[groups.size + 1 + it] }

        fun render(settings: GlassConfig, width: Int): View? {
            if (!row.isShown || row.height <= 0 || row.width <= 0 || !strip.isShown ||
                (0 until strip.childCount).none { strip.getChildAt(it).let { cell ->
                    cell.isShown && cell.hasOnClickListeners()
                } }) {
                if (panel != null) restore()
                return null
            }
            val root = row.rootView
            val base = globalGlassBottomGapPx(root) * if (settings.classicNavigation) 2 else 1
            val buttons = root.rootWindowInsets?.getInsets(WindowInsets.Type.tappableElement())?.bottom ?: 0
            val gap = maxOf(buttons, scaleBottomBarMarginPx(base, settings.bottomBarMarginPercent))
            val inset = ((row.width - width) / 2).coerceAtLeast(0)
            val glass = panel ?: WeChatConversationGlassPanel(row.context, source, settings,
                row.height / row.resources.displayMetrics.density, 50f).also {
                panel = it
                scene.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, row.height))
                backgrounds.forEach(WeChatChatComposerGlass::maskBackground)
            }
            if (row.paddingLeft != inset || row.paddingRight != inset)
                row.setPadding(inset, row.paddingTop, inset, row.paddingBottom)
            val parent = row.parent as ViewGroup
            parent.getLocationInWindow(position)
            val desiredTop = root.height - gap - row.height
            shift = desiredTop - position[1] - row.top + parent.scrollY - originalY
            if (row.translationY != originalY + shift) row.translationY = originalY + shift
            // The scene draws behind the original row. Leave the native child order,
            // action listeners and message viewport height untouched.
            scene.getLocationInWindow(position)
            val y = (desiredTop - position[1] - glass.top).toFloat()
            if (glass.translationY != y) glass.translationY = y
            glass.update(settings, inset, 0, row.width - 2 * inset, row.height, 50f)
            return row
        }

        fun restore() {
            val old = panel ?: return
            panel = null
            scene.removeView(old)
            backgrounds.forEach(WeChatChatComposerGlass::restoreBackground)
            if (row.translationY == originalY + shift) row.translationY = originalY
            shift = 0f
            row.setPadding(left, row.paddingTop, right, row.paddingBottom)
        }
    }
}

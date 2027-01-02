package io.github.offlineglass.hook.adapters.zhihu

import android.graphics.Rect
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem as Item
import io.github.offlineglass.hook.glasmio.CascadingPopup
import io.github.offlineglass.hook.glasmio.CascadingPrograms

/** The filter trigger belongs to the first tab. The separate action to the
 * right of the rail opens another page. React keeps the filter options mounted
 * in a sibling of the pager even while its sheet is collapsed. */
internal class ZhihuSearchFilters(
    private val tabs: HorizontalScrollView,
    private val feed: ViewGroup,
) {
    private val programs = CascadingPrograms()
    private var trigger: ViewGroup? = null
    private var menu: CascadingPopup? = null
    private var reported = false
    private val hit = Rect()

    private fun ViewGroup.groups(max: Int = 16): List<ViewGroup> {
        if (childCount !in 1..max) return emptyList()
        return (0 until childCount).mapNotNull { getChildAt(it) as? ViewGroup }
    }

    private fun ViewGroup.title(): TextView? {
        if (childCount !in 1..4) return null
        return (0 until childCount).mapNotNull { getChildAt(it) as? TextView }.singleOrNull()
    }

    private fun anchor(): ViewGroup? {
        val row = tabs.groups(1).singleOrNull() ?: return null
        val buttons = row.groups(32).filter { it.isClickable }
        val left = buttons.minOfOrNull { it.left } ?: return null
        val button = buttons.singleOrNull { it.left == left } ?: return null
        val inner = button.groups(1).singleOrNull() ?: return null
        val title = inner.title() ?: return null
        if (title.text.toString().trim() != "综合" || !button.isEnabled || !button.isShown) return null
        // The chevron is present on the active tab. Other taps switch tabs.
        if (inner.groups().none { it.left >= title.right && it.width > 0 && it.isShown }) return null
        return button
    }

    private fun inside(view: View, event: MotionEvent) = view.getGlobalVisibleRect(hit) &&
        hit.contains(event.rawX.toInt(), event.rawY.toInt())

    fun down(event: MotionEvent, enabled: Boolean) {
        trigger = if (enabled && menu == null && inside(tabs, event))
            anchor()?.takeIf { inside(it, event) } else null
        if (trigger != null) programs.prepare()
    }

    fun open(event: MotionEvent, scroll: ScrollView?, dark: Boolean): Boolean {
        val button = trigger ?: return false
        trigger = null
        if (menu != null || anchor() !== button || !inside(button, event) || !feed.isShown ||
            !feed.hasWindowFocus() || feed.rootView !== tabs.rootView) return false
        val host = feed.rootView.findViewById<FrameLayout>(android.R.id.content) ?: return false
        val groups = options(button)
        if (groups == null) {
            if (!reported) Log.w(ZhihuSearchPage.TAG, "No unique mounted type, order and time filter rows")
            reported = true
            return false
        }
        reported = false
        return runCatching {
            val popup = CascadingPopup(host, button, "筛选")
            menu = popup
            popup.show(feed, scroll, programs, dark, groups) { if (menu === popup) close() }
            true
        }.getOrElse {
            Log.w(ZhihuSearchPage.TAG, "Cannot open result filters", it)
            close()
            false
        }
    }

    fun close() {
        trigger = null
        val popup = menu ?: return
        menu = null
        popup.dispose()
    }

    private data class Choice(val target: ViewGroup, val label: TextView, val text: String)

    private fun panel(): ViewGroup? {
        // Scope discovery to the full-height overlay and its direct sheet.
        // Do not descend into cards, which can have unrelated horizontal rails.
        val branches = feed.groups(6)
        val wrapper = branches.singleOrNull()?.takeIf { it.width == feed.width && it.height == feed.height }
        return (wrapper?.groups(6) ?: branches).flatMap { overlay ->
            val children = overlay.groups(6)
            if (children.count { it.isClickable && it.height == overlay.height } != 1) emptyList()
            else children.filter { sheet ->
                sheet.width == feed.width && sheet.height in 1 until overlay.height &&
                    sheet.groups(8).count { it is HorizontalScrollView } == 3
            }
        }.singleOrNull()
    }

    private fun options(button: ViewGroup): List<Item>? {
        val sheet = panel() ?: return null
        val rows = sheet.groups(8).filterIsInstance<HorizontalScrollView>().sortedBy { it.top }
        val names = mapOf("不限类型" to "内容类型", "综合排序" to "排序方式", "不限时间" to "时间范围")
        val used = HashSet<String>()
        val result = ArrayList<Item>()
        for (row in rows) {
            val track = row.groups(1).singleOrNull() ?: return null
            val parts = track.groups(32)
            val choices = parts.filter { it.isClickable }.map { target ->
                val label = target.groups(1).singleOrNull()?.title() ?: return null
                val text = label.text.toString().trim()
                if (text.isEmpty() || !target.hasOnClickListeners()) return null
                Choice(target, label, text)
            }
            if (choices.size < 2 || choices.map { it.text }.distinct().size != choices.size) return null
            val title = names[choices.first().text] ?: return null
            if (!used.add(title)) return null
            val highlight = parts.singleOrNull { !it.isClickable && it.width > 0 }
            val selected = choices.singleOrNull { it.target.isSelected || it.label.isSelected }
                ?: choices.singleOrNull {
                    val color = it.label.currentTextColor
                    android.graphics.Color.blue(color) - android.graphics.Color.red(color) > 50
                } ?: highlight?.let { mark ->
                    val center = mark.x + mark.width * .5f
                    choices.singleOrNull { center >= it.target.x && center < it.target.x + it.target.width }
                } ?: return null
            val items = choices.map { item ->
                val target = item.target
                Item(item.text, checked = item === selected, enabled = target.isEnabled, onClick = {
                    // Revalidate after the closing spring. React can replace
                    // the sheet, or reuse a row for a different option.
                    if (button.isAttachedToWindow && anchor() === button && feed.isShown &&
                        panel() === sheet && row.parent === sheet && track.parent === row &&
                        target.parent === track && target.isEnabled && target.hasOnClickListeners() &&
                        (item.label.parent as? View)?.parent === target &&
                        item.label.text.toString().trim() == item.text) target.performClick()
                })
            }
            result.add(Item(title, subtitle = selected.text, children = items))
        }
        return result.takeIf { used.size == names.size }
    }
}

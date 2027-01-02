package io.github.offlineglass.hook.adapters.bilibili

import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem as Item

internal class BilibiliSearchFilters(private val icon: View, private val tabs: View) {
    private val owner = BilibiliSearchFilterOwner(PopupWindow::class.java)
    private fun id(name: String) = icon.resources.getIdentifier(name, "id", icon.context.packageName)
    private val fragmentTag = id("fragment_container_view_tag")
    private val groupId = id("filter_flow_layout")
    private val tag = id("tag_search_filter_view_type")
    private val labelId = id("content_tv")

    // AndroidX tags the direct pager child with its Fragment. Only that live
    // Fragment can tell us which of several controllers using this strip won.
    private fun current(pager: ViewGroup): PopupWindow? {
        if (fragmentTag == 0 || pager.childCount !in 1..32 || !pager.isShown ||
            !icon.isShown || !tabs.isAttachedToWindow || icon.rootView !== pager.rootView ||
            tabs.rootView !== pager.rootView) return null
        var match: PopupWindow? = null
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i)
            if (!child.isAttachedToWindow || child.visibility != View.VISIBLE ||
                child.right <= pager.scrollX || child.left >= pager.scrollX + pager.width) continue
            val fragment = child.getTag(fragmentTag) ?: continue
            val candidate = owner.current(fragment, icon, tabs) as? PopupWindow ?: continue
            if (match != null && candidate !== match) return null
            match = candidate
        }
        return match
    }

    fun items(pager: ViewGroup): List<Item>? {
        val popup = current(pager) ?: return null
        if (groupId == 0 || tag == 0 || labelId == 0) return null
        val flow = popup.contentView?.findViewById<ViewGroup>(groupId) ?: return null
        if (flow.childCount !in 2..256) return null
        val result = ArrayList<Item>()
        var heading = ""
        var detail: String? = null
        var choices = ArrayList<Item>()
        fun finish(): Boolean {
            if (heading.isBlank()) return false
            // The server may supply a category explanation without any actions.
            if (choices.isNotEmpty() || !detail.isNullOrBlank())
                result.add(Item(heading, children = choices, subtitle = detail, enabled = choices.isNotEmpty()))
            return true
        }
        fun option(row: View, target: View, label: TextView, prefix: String = ""): Boolean {
            val text = label.text.toString()
            if (!target.hasOnClickListeners() || text.isBlank()) return false
            choices += Item(prefix + text, checked = label.isSelected, enabled = target.isEnabled, onClick = {
                // The library calls this after its closing spring. Recheck ownership then.
                if (runCatching { current(pager) }.getOrNull() === popup &&
                    popup.contentView?.findViewById<View>(groupId) === flow &&
                    row.parent === flow && target.isEnabled && target.hasOnClickListeners() &&
                    label.text.toString() == text
                ) target.performClick()
            })
            return true
        }
        for (n in 0 until flow.childCount) {
            val child = flow.getChildAt(n)
            when {
                child is TextView && !child.isClickable -> {
                    // Native tag_search_filter_view_type distinguishes title (0)
                    // from explanatory text (3), even between two empty groups.
                    if (child.getTag(tag) == 3 && heading.isNotEmpty() && choices.isEmpty()) {
                        detail = child.text.toString()
                        continue
                    }
                    if (n > 0 && !finish()) return null
                    heading = child.text.toString()
                    detail = null
                    choices = ArrayList()
                }
                child.getTag(tag) != null && child is ViewGroup -> {
                    val label = child.findViewById<View>(labelId) as? TextView
                    if (label != null && child.hasOnClickListeners()) {
                        if (!option(child, child, label)) return null
                    } else {
                        // Native custom date range has two independent picker actions.
                        val dates = ArrayList<TextView>()
                        fun collect(v: View, depth: Int) {
                            if (v is TextView && v.hasOnClickListeners()) dates += v
                            if (v is ViewGroup && depth < 3 && v.childCount <= 12)
                                for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                        }
                        collect(child, 0)
                        if (dates.size != 2 || !option(child, dates[0], dates[0], "从 ") ||
                            !option(child, dates[1], dates[1], "至 ")) return null
                    }
                }
                else -> return null
            }
        }
        if (!finish() || result.none { it.children.isNotEmpty() }) return null
        return result
    }
}

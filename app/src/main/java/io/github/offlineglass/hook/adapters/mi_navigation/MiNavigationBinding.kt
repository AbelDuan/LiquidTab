package io.github.offlineglass.hook.adapters.mi_navigation

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch.resourceEntryName
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal fun View.ready() = isAttachedToWindow && visibility == View.VISIBLE && width > 0 && height > 0
private fun View.readyOrMasked(masked: View?) = ready() ||
    (this === masked && visibility == View.INVISIBLE && isAttachedToWindow && width > 0 && height > 0)

/** Only a real page change may bridge a disappearing shell. Never renew from a draw. */
internal class MiTabHandoff {
    private var until = 0L
    var holding = false
        private set

    fun routed(now: Long, pageChange: Boolean) {
        until = if (pageChange) now + 360L else 0L
        holding = false
    }

    fun hold(now: Long, host: View): Boolean {
        if (now >= until) return false
        // Recheck even if MIUIX stops traversing after a failed page construction.
        if (!holding) host.postInvalidateDelayed(until - now)
        holding = true
        return true
    }

    fun ready() { holding = false }
}

internal inline fun <reified T : View> ViewGroup.onlyChild(match: (T) -> Boolean): T? {
    if (childCount !in 1..16) return null
    var found: T? = null
    for (i in 0 until childCount) {
        val v = getChildAt(i) as? T ?: continue
        if (!match(v)) continue
        if (found != null) return null
        found = v
    }
    return found
}

internal class MiTab(val view: ViewGroup, val icon: ImageView, val title: TextView) {
    private val children = Array(view.childCount) { view.getChildAt(it) }
    private val ids = IntArray(children.size) { children[it].id }
    private val cellId = view.id
    private val iconId = icon.id
    private val titleId = title.id
    fun sameChildren() = view.childCount == children.size && children.indices.all {
        view.getChildAt(it) === children[it] && children[it].id == ids[it]
    }
    fun usable() = view.ready() && view.isClickable && view.childCount == children.size && view.id == cellId &&
        icon.parent === view && title.parent === view && icon.id == iconId && title.id == titleId &&
        icon.ready() && icon.drawable != null && title.ready() && title.text.isNotBlank()
}

internal class MiNavigationBinding(
    val shell: ViewGroup, private val navigator: ViewGroup, val pill: ViewGroup,
    val row: ViewGroup, val tabs: List<MiTab>, val action: ImageView?,
) {
    private val shellId = shell.id
    private val shellCount = shell.childCount
    private val count = navigator.childCount
    private val pillCount = pill.childCount
    var owned = false
    fun selected(): Int? {
        var selected = -1
        for (i in tabs.indices) {
            val tab = tabs[i]
            if (tab.view.isSelected || (tab.icon.isSelected && tab.title.isSelected)) {
                if (selected >= 0) return null
                selected = i
            }
        }
        return selected.takeIf { it >= 0 }
    }

    // Identity checks also catch in-place replacement with the same layout and IDs.
    fun valid(): Boolean {
        if (shell.id != shellId || shell.childCount != shellCount || !shell.isShown || !shell.ready() ||
            !navigator.ready() || navigator.childCount != count ||
            (navigator !== shell && navigator.parent !== shell) || pill.parent !== navigator ||
            pill.childCount != pillCount || !pill.ready() || row.parent !== pill ||
            row.childCount != tabs.size || row.visibility == View.GONE || row.width <= 0 || row.height <= 0 ||
            (action != null && (action.parent !== navigator || action.visibility == View.GONE ||
                !action.isClickable || action.drawable == null || action.width <= 0 || action.height <= 0))) return false
        for (i in tabs.indices) {
            val tab = tabs[i]
            if (row.getChildAt(i) !== tab.view || !tab.usable()) return false
        }
        return true
    }

    // A warm return can find the exact row and action hidden by our own host.
    // Re-prove uniqueness, including any sibling that became usable in place.
    fun reusable(adapter: MiNavigationAdapter): Boolean {
        if (!valid() || selected() == null || tabs.any { !it.sameChildren() }) return false
        if (!owned && (!row.ready() || action?.ready() == false)) return false
        if (!adapter.direct && shell.onlyChild<ViewGroup> { it.ready() } !== navigator) return false
        if (navigator.onlyChild<ViewGroup> { it.ready() && it.childCount in 1..6 } !== pill) return false
        if (pill.onlyChild<ViewGroup> { (it === row || it.ready()) && it.childCount == adapter.tabCount } !== row)
            return false
        if (action != null && navigator.onlyChild<ImageView> {
                (it === action || it.ready()) && it.isClickable && it.drawable != null
            } !== action) return false
        return true
    }

    companion object {
        // The calendar owns its navigator directly. Clock and Files wrap it once.
        fun read(shell: ViewGroup, adapter: MiNavigationAdapter,
                 previous: MiNavigationBinding? = null): MiNavigationBinding? {
            if (!shell.ready() || !shell.isShown || resourceEntryName(shell) != adapter.anchor) return null
            val owner = previous?.takeIf { it.owned && it.shell === shell }
            val nav = if (adapter.direct) shell else shell.onlyChild<ViewGroup> { it.ready() } ?: return null
            val pill = nav.onlyChild<ViewGroup> { it.ready() && it.childCount in 1..6 } ?: return null
            val row = pill.onlyChild<ViewGroup> {
                it.readyOrMasked(owner?.row) && it.childCount == adapter.tabCount
            } ?: return null
            val tabs = ArrayList<MiTab>(adapter.tabCount)
            for (i in 0 until row.childCount) {
                val cell = row.getChildAt(i) as? ViewGroup ?: return null
                val icon = cell.onlyChild<ImageView> { resourceEntryName(it) == "navigation_icon" } ?: return null
                val title = cell.onlyChild<TextView> { resourceEntryName(it) == "navigation_title" } ?: return null
                tabs += MiTab(cell, icon, title)
            }
            val action = if (adapter.detached) nav.onlyChild<ImageView> {
                it.readyOrMasked(owner?.action) && it.isClickable && it.drawable != null
            } ?: return null else null
            return MiNavigationBinding(shell, nav, pill, row, tabs, action)
                .takeIf { it.valid() && it.selected() != null }
        }

        fun discover(root: View, adapter: MiNavigationAdapter, cache: MiBindingCache? = null): MiNavigationBinding? {
            val id = root.resources.getIdentifier(adapter.anchor, "id", root.context.packageName)
            if (id == 0) return null
            var match: MiNavigationBinding? = null
            var budget = 1400
            fun visit(v: View, depth: Int): Boolean {
                if (--budget < 0) return false
                if (v !is ViewGroup || !v.ready() || v is AdapterOwnedOverlay) return true
                if (v.id == id) {
                    val next = cache?.retained(v) ?: read(v, adapter) ?: return true
                    if (match != null) return false
                    match = next
                } else if (depth < 13) {
                    for (i in 0 until v.childCount) if (!visit(v.getChildAt(i), depth + 1)) return false
                }
                return true
            }
            return if (visit(root, 0)) match?.also { cache?.remember(it) } else null
        }
    }
}

/** Share the proven row across discovery, installer acceptance and first pre-draw.
 * Only the host holds it strongly. Never skip the outer duplicate-shell check. */
internal class MiBindingCache(private val adapter: MiNavigationAdapter) {
    private val shells = WeakHashMap<ViewGroup, WeakReference<MiNavigationBinding>>()

    fun retained(shell: ViewGroup) = shells[shell]?.get()?.takeIf { it.shell === shell && it.reusable(adapter) }
    fun remember(binding: MiNavigationBinding) {
        if (shells[binding.shell]?.get() !== binding) shells[binding.shell] = WeakReference(binding)
    }
    fun read(shell: ViewGroup) = retained(shell)
        ?: MiNavigationBinding.read(shell, adapter, shells[shell]?.get())?.also(::remember)
    fun forget(binding: MiNavigationBinding) {
        if (shells[binding.shell]?.get() === binding) shells.remove(binding.shell)
    }
}

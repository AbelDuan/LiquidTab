package io.github.offlineglass.hook.adapters.mi_settings

import android.animation.ObjectAnimator
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RelativeLayout
import java.lang.reflect.Field
import kotlin.math.roundToInt

/** The result list and the action mode are siblings of the original header's
 * branch. Only inspect these bounded, direct children, never a window-wide ID. */
internal class SettingsSearchMode private constructor(
    val host: FrameLayout, private val overlay: ViewGroup, val results: ViewGroup,
    val history: ViewGroup, val items: ViewGroup, private val name: (View) -> String,
) {
    companion object {
        private fun ViewGroup.children() = if (childCount in 1..32)
            (0 until childCount).map(::getChildAt) else emptyList()

        fun find(header: ViewGroup, name: (View) -> String): SettingsSearchMode? {
            val host = header.parent?.parent as? FrameLayout ?: return null
            val content = host.parent as? FrameLayout ?: return null
            val overlay = content.parent as? ViewGroup ?: return null
            if (content.id != android.R.id.content || name(overlay) != "action_bar_overlay_layout") return null
            val results = host.children().singleOrNull { name(it) == "search_result_ll" } as? ViewGroup ?: return null
            val history = results.children().singleOrNull { name(it) == "search_history" } as? ViewGroup ?: return null
            val spring = results.children().singleOrNull { name(it) == "search_result_spring_back" } as? ViewGroup ?: return null
            val items = spring.children().singleOrNull { name(it) == "search_result" } as? ViewGroup ?: return null
            return SettingsSearchMode(host, overlay, results, history, items, name)
        }
    }

    private var current: Editor? = null
    private var attempted: View? = null
    private var ambiguous = false
    private var childCount = -1

    fun valid() = host.isAttachedToWindow && results.parent === host && history.parent === results &&
        items.parent?.parent === results && host.parent?.parent === overlay

    fun hasPanel(): Boolean {
        if (overlay.childCount !in 1..32) return false
        var found = false
        for (index in 0 until overlay.childCount) {
            val child = overlay.getChildAt(index)
            if (child.visibility != View.VISIBLE || name(child) != "search_panel") continue
            if (found || child !is FrameLayout) return false
            found = true
        }
        return found
    }

    fun update(home: Boolean, layout: Boolean): Editor? {
        val previous = current
        if (previous != null && previous.valid(overlay) && !layout && childCount == overlay.childCount)
            return previous
        if (previous == null && (home || (!layout && childCount == overlay.childCount))) return null
        childCount = overlay.childCount
        val candidates = overlay.children().filter { name(it) == "search_panel" && it.visibility == View.VISIBLE }
        val panel = candidates.singleOrNull() as? FrameLayout
        if (previous != null && previous.panel === panel && previous.valid(overlay)) return previous
        previous?.close()
        current = null
        if (panel == null) {
            if (candidates.size > 1 && !ambiguous) Log.w("LiquidTabSettings", "Ambiguous native search panels")
            ambiguous = candidates.size > 1
            attempted = null
            return null
        }
        if (attempted === panel && !layout) return null
        val report = attempted !== panel
        attempted = panel
        val editor = runCatching {
            val row = panel.children().single { it is RelativeLayout } as RelativeLayout
            val container = row.children().single { name(it) == "search_container" } as ViewGroup
            val cancel = row.children().filter { name(it) == "search_text_cancel" }
            val inputs = container.children().filter { it.id == android.R.id.input && it is EditText }
            require(SettingsCardLayout.searchPanel(candidates, inputs.size, cancel.size) === panel)
            val input = inputs.single() as EditText
            val icon = container.children().single { it is ImageView } as ImageView
            val button = cancel.single() as ImageView
            require(button.hasOnClickListeners() && panel.javaClass.getMethod("getSearchInput").invoke(panel) === input)
            val animation = panel.javaClass.getDeclaredField("mCurrentAnimation").apply {
                require(type == ObjectAnimator::class.java)
                isAccessible = true
            }
            Editor(panel, row, container, icon, input, button, animation, results, history, items)
        }.onFailure {
            if (report) Log.w("LiquidTabSettings", "Native search editor or cancel contract unavailable", it)
        }.getOrNull()
        current = editor
        return editor
    }

    fun close() {
        current?.close()
        current = null
        attempted = null
    }

    private class ScrollSpace(private val view: ViewGroup) {
        private val bottom = view.paddingBottom
        private val clips = view.clipToPadding
        private var applied = -1
        fun reserve(px: Int) {
            applied = maxOf(bottom, px)
            if (view.clipToPadding) view.clipToPadding = false
            if (view.paddingBottom != applied)
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, applied)
        }
        fun close() {
            if (view.paddingBottom == applied)
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)
            view.clipToPadding = clips
        }
    }

    class Editor(
        val panel: FrameLayout, private val row: RelativeLayout, private val field: ViewGroup,
        private val icon: ImageView, val input: EditText, private val cancel: ImageView,
        private val animation: Field, private val results: ViewGroup, history: ViewGroup, items: ViewGroup,
    ) {
        private val views = listOf(panel, row, field, input, cancel)
        private val backgrounds = views.map { it.background }
        private val spaces = listOf(ScrollSpace(history), ScrollSpace(items))
        private val oldClip = panel.clipToPadding
        private val originalTop = results.paddingTop
        private var appliedTop = -1
        private val location = IntArray(2)
        private val parentPosition = IntArray(2)
        private val floating = panel.javaClass.getMethod("setFloatingMode", Boolean::class.javaPrimitiveType)
        private val mask = panel.javaClass.getMethod("setOverlayMaskEnabled", Boolean::class.javaPrimitiveType)
        private var lastScrolled: Boolean? = null
        private val historyView = history
        private val resultView = items
        private var lastBounds = false
        private var lastTail = -1
        private var lastGap = -1
        private var lastClearance = -1

        fun valid(parent: ViewGroup) = panel.parent === parent && panel.visibility == View.VISIBLE &&
            row.parent === panel && field.parent === row && input.parent === field && icon.parent === field &&
            cancel.parent === row && cancel.hasOnClickListeners()

        // Never cancel the native ActionMode. Its end listeners own the IME, result
        // adapter and back dispatcher. Collapse just its positional animator.
        fun finishMotion() {
            val animator = animation.get(panel) as? ObjectAnimator ?: return
            if (animator.target === panel && animator.propertyName == "AnimationProgress" && animator.isStarted && animator.duration > 0L)
                animator.duration = 0L
        }

        private fun View.place(x: Int, y: Int, w: Int, h: Int) {
            if (measuredWidth != w || measuredHeight != h)
                measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            if (left != x || top != y || width != w || height != h || isLayoutRequested)
                layout(x, y, x + w, y + h)
        }

        fun position(left: Int, top: Int, width: Int, height: Int, progress: Float, clearance: Int, layout: Boolean) {
            val parent = panel.parent as? ViewGroup ?: return
            val density = panel.resources.displayMetrics.density
            val reveal = SettingsCardLayout.cancelReveal(progress)
            val gap = (8 * density * reveal).roundToInt()
            val tail = (height * reveal).roundToInt()
            val textWidth = SettingsCardLayout.fieldWidth(width, height, density, reveal)
            val inset = (46 * density).roundToInt()
            if (textWidth <= inset) return
            val scrolled = (if (historyView.isShown) historyView else resultView).canScrollVertically(-1)
            if (scrolled != lastScrolled || field.background != null || cancel.background != null) {
                floating.invoke(panel, false)
                mask.invoke(panel, false)
                lastScrolled = scrolled
            }
            views.forEach { if (it.background != null) it.background = null }
            if (panel.clipToPadding) panel.clipToPadding = false
            if (icon.alpha != 0f) icon.alpha = 0f
            if (cancel.alpha != 0f) cancel.alpha = 0f
            if (cancel.translationX != 0f) cancel.translationX = 0f
            cancel.scaleX = 1f
            cancel.scaleY = 1f
            val rtl = panel.layoutDirection == View.LAYOUT_DIRECTION_RTL
            parent.getLocationInWindow(parentPosition)
            val panelLeft = left - parentPosition[0]
            val resized = panel.left != panelLeft || panel.width != width || panel.height != height
            if (resized)
                panel.layout(panelLeft, 0, panelLeft + width, height)
            panel.translationY = (top - parentPosition[1] - panel.top).toFloat()
            if (layout || resized || !lastBounds || lastTail != tail || lastGap != gap) {
                row.place(0, 0, width, height)
                field.place(if (rtl) width - textWidth else 0, 0, textWidth, height)
                input.place(if (rtl) 0 else inset, 0, textWidth - inset, height)
                cancel.place(if (rtl) 0 else width - tail, 0, tail, height)
                lastBounds = true
                lastTail = tail
                lastGap = gap
            }
            input.alpha = ((progress - .1f) / .35f).coerceIn(0f, 1f)
            if (!layout && lastClearance == clearance && results.paddingTop == appliedTop) return
            lastClearance = clearance
            val status = panel.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
            results.getLocationInWindow(location)
            appliedTop = (status - location[1]).coerceAtLeast(0) + (12 * density).roundToInt()
            if (results.paddingTop != appliedTop)
                results.setPadding(results.paddingLeft, appliedTop, results.paddingRight, results.paddingBottom)
            spaces.forEach { it.reserve(clearance) }
        }

        fun close() {
            views.forEachIndexed { i, view -> if (view.background == null) view.background = backgrounds[i] }
            panel.clipToPadding = oldClip
            panel.translationY = 0f
            cancel.alpha = 1f
            input.alpha = 1f
            icon.alpha = 1f
            if (results.paddingTop == appliedTop)
                results.setPadding(results.paddingLeft, originalTop, results.paddingRight, results.paddingBottom)
            spaces.forEach { it.close() }
            panel.requestLayout()
        }
    }
}

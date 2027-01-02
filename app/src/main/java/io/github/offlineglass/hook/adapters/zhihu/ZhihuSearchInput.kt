package io.github.offlineglass.hook.adapters.zhihu

import android.view.View
import android.view.ViewGroup
import android.widget.*
import io.github.offlineglass.config.GlassConfig
import kotlin.math.min
import kotlin.math.roundToInt

/** The editor, voice/AI controls, IME, text watcher, close layer and submit
 * action remain in their original parents, including during a mode change. */
internal class SearchInput private constructor(
    private val ids: SearchIds,
    private val page: LinearLayout,
    header: FrameLayout,
    private val content: FrameLayout,
    private val card: ViewGroup,
    private val row: ViewGroup,
    private val back: ViewGroup,
    private val icon: ImageView,
    private val editor: EditText,
    private val clear: ImageView,
    private val action: TextView,
    private val controls: ViewGroup,
    config: GlassConfig,
) : SearchBinding(header, editor, config, false) {
    private val colors = action.textColors
    private val baseZ = header.translationZ
    private val outline = header.outlineProvider
    private val clip = page.clipChildren
    private val originalParams = LinearLayout.LayoutParams(content.layoutParams as LinearLayout.LayoutParams)
    private val originalBackX = back.translationX
    private val editorInset = editor.paddingLeft
    private val rowClip = row.clipChildren
    private var list: ViewGroup? = null
    private var top = 0
    private var clipped = true
    private var applied = 0
    private var lastOffset = 0
    private val compactBg = row.direct(ids.id("f11_compact_background"))

    override fun valid() = header.isAttachedToWindow && header.parent === page &&
        content.parent === page && editor.parent === row && back.parent === row &&
        row.parent === card && icon.parent === back && clear.parent === row &&
        (action.parent === row || action.parent === controls) && controls.parent === card

    override fun layout() {
        if (header.width <= 0 || row.height <= 0 || !header.isShown) return
        val compact = action.parent === row && !controls.isShown
        row.getLocationInWindow(pos)
        val rowX = pos[0]
        val rowY = pos[1]
        header.getLocationInWindow(pos)
        val offsetX = rowX - pos[0]
        val center = rowY - pos[1] + row.height / 2
        val radius = min(dp(22), min(center, header.height - center))
        if (radius <= 0 || header.width < 6 * radius) return
        val inset = dp(9)
        val left = inset + 2 * radius + dp(9)
        first.set(inset.toFloat(), (center - radius).toFloat(), (inset + 2 * radius).toFloat(), (center + radius).toFloat())
        second.set(left.toFloat(), first.top, (header.width - dp(13)).toFloat(), first.bottom)
        main.update(first, second)

        if (compact) {
            // The original compact backing is the single non-interactive plate
            // between the back action and the editor in this constraint row.
            compactBg?.let { transparent(it) }
            transparent(card)
            transparent(action)
            if (action.currentTextColor != BLUE) action.setTextColor(BLUE)
            row.clipChildren = false
            back.translationX = first.centerX() - offsetX - back.left - (icon.left + icon.right) * .5f
            val start = second.left + radius - offsetX - editor.left - editor.textSize * .5f
            setEditorInset(start.roundToInt().coerceAtLeast(0))
        } else {
            // Zhihu re-parents the submit action when the editor expands.
            // The second row keeps its AI toggle, voice action and native style.
            restoreBackgrounds()
            if (action.currentTextColor == BLUE) action.setTextColor(colors)
            back.translationX = originalBackX
            setEditorInset(editorInset)
            row.clipChildren = rowClip
        }
        updateList()
    }

    private fun setEditorInset(value: Int) {
        if (editor.paddingLeft != value) editor.setPadding(value, editor.paddingTop, editor.paddingRight, editor.paddingBottom)
    }

    private fun updateList() {
        val next = outerList()
        if (next !== list) {
            restoreList()
            list = next
            if (next != null) {
                top = next.paddingTop
                clipped = next.clipToPadding
            }
        }
        // Wait for a scrolling owner before releasing its reserved header.
        val params = content.layoutParams as LinearLayout.LayoutParams
        val extent = if (next != null) header.height + page.top.coerceAtLeast(0) else 0
        // A vertical LinearLayout clamps a negative contribution during its
        // weight pass. Leaving height=0/weight=1 would move the viewport up
        // without increasing its measured height, cutting off the bottom.
        val height = if (extent > 0) page.height + page.top.coerceAtLeast(0) -
            page.paddingBottom - originalParams.bottomMargin else originalParams.height
        val weight = if (extent > 0) 0f else originalParams.weight
        if (params.topMargin != originalParams.topMargin - extent || params.height != height || params.weight != weight) {
            params.topMargin = originalParams.topMargin - extent
            params.height = height
            params.weight = weight
            content.requestLayout()
        }
        lastOffset = extent
        page.clipChildren = if (extent > 0) false else clip
        val desiredOutline = if (extent > 0) null else outline
        if (header.outlineProvider !== desiredOutline) header.outlineProvider = desiredOutline
        header.translationZ = if (extent > 0) baseZ + dp(2) else baseZ
        if (next != null) {
            // A same-value RecyclerView write would schedule another global layout.
            if (next.clipToPadding) next.clipToPadding = false
            if (applied != extent || next.paddingTop != top + extent) {
                val initial = applied == 0 && next.childCount > 0 && !next.canScrollVertically(-1)
                next.setPadding(next.paddingLeft, top + extent, next.paddingRight, next.paddingBottom)
                applied = extent
                if (initial) next.scrollBy(0, -extent)
            }
        }
        source(if (next != null) content else null, next)
    }

    // Suggestion lists are constructed in SearchPagingLayout without an id.
    // Stop at the first list so that nested rails never receive this inset.
    private fun outerList(): ViewGroup? {
        var budget = 32
        var found: ViewGroup? = null
        var ambiguous = false
        fun walk(v: ViewGroup, depth: Int, paging: Boolean) {
            if (--budget < 0 || depth > 5 || !v.isShown || ambiguous) return
            if (v.javaClass.name == "com.zhihu.android.base.widget.ZHRecyclerView") {
                if (paging || (v.id != View.NO_ID && v.id == ids.id("recycle_view"))) {
                    if (found != null) ambiguous = true
                    found = v
                }
                return
            }
            if (v.childCount > 12) return
            val inPaging = paging || (v.id != View.NO_ID && v.id == ids.id("paging") && v is FrameLayout)
            for (i in 0 until v.childCount) walk(v.getChildAt(i) as? ViewGroup ?: continue, depth + 1, inPaging)
        }
        walk(content, 0, false)
        return found?.takeUnless { ambiguous || budget < 0 }
    }

    private fun restoreList() {
        list?.let {
            if (it.paddingTop == top + applied) it.setPadding(it.paddingLeft, top, it.paddingRight, it.paddingBottom)
            if (it.clipToPadding != clipped) it.clipToPadding = clipped
        }
        list = null
        applied = 0
    }

    override fun bandBottom(): Int {
        header.getLocationInWindow(pos)
        return pos[1] + header.height
    }

    override fun press(x: Float, y: Float) = main.takeIf {
        it.down(x, y) { index -> if (index == 0) listOf(icon) else listOf(editor, clear, action) }
    }

    override fun release() {
        super.release()
        restoreList()
        val params = content.layoutParams as? LinearLayout.LayoutParams
        if (params != null && params.topMargin == originalParams.topMargin - lastOffset) {
            params.topMargin = originalParams.topMargin
            params.height = originalParams.height
            params.weight = originalParams.weight
            content.requestLayout()
        }
        header.translationZ = baseZ
        header.outlineProvider = outline
        page.clipChildren = clip
        row.clipChildren = rowClip
        back.translationX = originalBackX
        setEditorInset(editorInset)
        if (action.currentTextColor == BLUE) action.setTextColor(colors)
    }

    companion object {
        private val BLUE = 0xff0084ff.toInt()
        fun bind(ids: SearchIds, root: ViewGroup, config: GlassConfig): SearchInput? {
            fun ViewGroup.child(name: String) = direct(ids.id(name))
            // The result's query opens a separate suggestion fragment. It
            // mounts the same editor above a full-height SearchPagingLayout.
            val index = root.findViewById<View>(ids.id("search_content_container")) as? LinearLayout
            val suggestion = (root.findViewById<View>(ids.id("header_container"))?.parent as? LinearLayout)
                ?.takeIf { it.child("paging")?.javaClass?.name == "com.zhihu.android.app.search.ui.widget.SearchPagingLayout" }
            val page = listOfNotNull(index, suggestion).filter { it.isShown }.singleOrNull() ?: return null
            if (page.orientation != LinearLayout.VERTICAL) return null
            val header = page.child(if (page === index) "search_header_container" else "header_container") as? FrameLayout ?: return null
            val content = page.child(if (page === index) "search_content" else "paging") as? FrameLayout ?: return null
            val params = content.layoutParams as? LinearLayout.LayoutParams ?: return null
            if (page.indexOfChild(content) != page.indexOfChild(header) + 1) return null
            if (page === index) {
                if (params.weight <= 0f || params.height != 0) return null
            } else if (params.weight != 0f || params.height != ViewGroup.LayoutParams.MATCH_PARENT) return null
            val wrapper = header.getChildAt(0) as? LinearLayout ?: return null
            if (header.childCount != 1) return null
            val shadow = wrapper.child("search_card_shadow") as? FrameLayout ?: return null
            // The card uses AppCompat's linear container. Only the weighted
            // page above it has Android LinearLayout.LayoutParams.
            val card = shadow.child("card_root") as? ViewGroup ?: return null
            val row = card.child("input_container") as? ViewGroup ?: return null
            val controls = card.child("control_container") as? ViewGroup ?: return null
            val back = row.child("back_layout") as? FrameLayout ?: return null
            val icon = back.child("back_button") as? ImageView ?: return null
            val editor = row.child("input_text") as? EditText ?: return null
            val clear = row.child("clear_button") as? ImageView ?: return null
            val action = listOfNotNull(row.child("search_button"), controls.child("search_button")).singleOrNull() as? TextView ?: return null
            if (!action.isClickable || !back.isClickable || !editor.isEnabled) return null
            return SearchInput(ids, page, header, content, card, row, back, icon, editor, clear, action, controls, config)
        }
    }
}

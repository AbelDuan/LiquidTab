package io.github.offlineglass.hook.adapters.douyin

import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.bottomBarMarginIncreasePx
import io.github.offlineglass.hook.glassHostBottomMarginPx
import io.github.offlineglass.hook.symmetricGlassSideMarginPx
import io.github.offlineglass.rendering.GlassButtonPressFeedback
import kotlin.math.roundToInt

/** Only draws material. Native Compose keeps ownership of all four actions and their state. */
internal class DouyinPhotoChrome(private val b: PhotoBinding, initial: GlassConfig) {
    private val d = b.page.resources.displayMetrics.density
    private fun dp(value: Int) = (value * d).roundToInt()
    private val upper = PhotoPlates(b.page.context)
    private val lower = PhotoPlates(b.page.context)
    private val edges = DouyinPhotoEdges(b)
    private val left = upper.panel(b, b.row, initial)
    private val right = upper.panel(b, b.row, initial)
    private val followPlate = upper.panel(b, b.author, initial).apply {
        visibility = View.INVISIBLE
        foreground = android.graphics.drawable.GradientDrawable().apply {
            setColor(0x33ff2442)
            cornerRadius = dp(24).toFloat()
        }
    }
    private val selector = PhotoSelector(b.page.context)
    private val input = lower.panel(b, b.footer, initial)
    private val actions = lower.panel(b, b.footer, initial)
    private val panels = arrayOf(left, right, followPlate, input, actions)
    private var active: GlassButtonPressFeedback? = null
    private var config = initial
    private val backgrounds = mutableMapOf<View, Drawable>()
    private val hidden = mutableMapOf<View, Int>()
    private val offsets = mutableMapOf<View, Float>()
    private val layers = listOf(b.column, b.header, b.row, b.author).associateWith { it.clipChildren to it.clipToPadding }
    private val original = listOf(b.column, b.header, b.body, b.footer).associateWith { it.layoutParams }
    private val headerY = b.header.translationY
    private val headerZ = b.header.translationZ
    private val footerY = b.footer.translationY
    private val nativePageTop = b.page.paddingTop
    private val nativePageBottom = b.page.paddingBottom
    private var clearedInsets = false
    private val editorBox = Rect()
    private val actionRow = generateSequence<View>(b.editor) { it.parent as? View }
        .take(9).firstOrNull { it.parent === b.footer && it is ViewGroup &&
            it.width == b.footer.width && it.scaleX == 1f && it.scaleY == 1f && !it.isPivotSet }
    private var reaction: PhotoReaction? = null
    private var footerChildren = -1
    private val foregroundOwner = actionRow ?: b.footer
    private var dark: Boolean? = null
    private var inline: FrameLayout? = null
    private var originalInline: FrameLayout.LayoutParams? = null
    private var appliedInline: FrameLayout.LayoutParams? = null
    private val line = b.row.photoChildren().singleOrNull { it.javaClass == View::class.java &&
        it.width == b.row.width && it.height in 1..dp(2) && !it.isClickable }
    private val lineAlpha = line?.alpha
    private var followControl: ViewGroup? = null
    private val nativeNameClip = b.name.clipBounds
    private val nameClip = Rect()
    private var state = false

    private fun shift(view: View, delta: Int) {
        val x = offsets.getOrPut(view) { view.translationX } + delta
        if (view.translationX != x) view.translationX = x
    }

    private fun clear(view: View) {
        val bg = view.background ?: return
        backgrounds[view] = bg
        val l = view.paddingLeft
        val r = view.paddingRight
        val t = view.paddingTop
        val bottom = view.paddingBottom
        view.background = null
        view.setPadding(l, t, r, bottom)
    }

    private fun mount() {
        for (parent in layers.keys) {
            parent.clipChildren = false
            parent.clipToPadding = false
        }
        upper.addView(selector, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.LEFT))
        b.header.addView(upper, 0, ViewGroup.LayoutParams(-1, -1))
        upper.translationZ = -1f
        b.page.addView(lower, b.page.indexOfChild(b.footer), FrameLayout.LayoutParams(-1, -1))
        b.header.translationZ = b.body.z + 1f
        state = true
    }

    fun update(settings: GlassConfig, layout: Boolean) {
        if (!state) mount()
        if (config !== settings) {
            config = settings
            for (panel in panels) panel.syncAdapterConfig(settings)
        }
        if (layout) {
            if (reaction == null) footerChildren = -1
            clear(b.column)
            clear(b.header)
            clear(b.row)
            b.refreshSwitch()
            b.switcher?.let { clear(it.group) }
            clear(b.author)
            followControl = b.author.photoChildren().filterIsInstance<ViewGroup>().singleOrNull {
                it.isClickable && it.photoChildren().any { child -> child is android.widget.TextView }
            }
            followControl?.let { button ->
                clear(button)
                button.photoChildren().filterIsInstance<android.widget.TextView>().forEach(::clear)
            }
            clear(b.footer)
            line?.alpha = 0f
            for (stub in b.repeatedInputs()) {
                hidden.putIfAbsent(stub, stub.visibility)
                stub.visibility = View.GONE
            }
            hidden.entries.removeAll { (view, visibility) ->
                if (view.isAttachedToWindow) false else {
                    if (view.visibility == View.GONE) view.visibility = visibility
                    true
                }
            }
            expand()
            extendInlineComments()
        }
        val insets = b.page.rootWindowInsets
        val bars = insets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val top = bars?.top ?: maxOf(nativePageTop, (original[b.column] as? FrameLayout.LayoutParams)?.topMargin ?: 0)
        val diameter = minOf(b.header.height, dp(42))
        val plateY = (b.header.height - diameter) / 2
        // Both header states share the same safe gap. The article and the
        // status-bar blur still use the original edge of the window.
        val targetY = (top + dp(6) - plateY - b.column.top - b.header.top).toFloat()
        if (b.header.translationY != targetY) b.header.translationY = targetY
        val safe = maxOf(bars?.left ?: 0, bars?.right ?: 0)
        val ime = insets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        edges.sync(config, top, ime > 0)
        top(safe, diameter, plateY)
        bottom(ime, safe)
    }

    private fun expand() {
        // The detail frame, not just the article column, may consume the window insets.
        // Only the controls should clear system bars. Keep horizontal cutout protection.
        val page = b.page
        if (page.paddingTop != 0 || page.paddingBottom != 0) {
            page.setPadding(page.paddingLeft, 0, page.paddingRight, 0)
            clearedInsets = true
        }
        val column = b.column.layoutParams as FrameLayout.LayoutParams
        if (column.topMargin != 0 || column.height != -1 || column.bottomMargin != 0) {
            b.column.layoutParams = FrameLayout.LayoutParams(column).apply {
                topMargin = 0
                bottomMargin = 0
                height = -1
            }
        }
        // Keep the real header in the hierarchy but remove its space from the feed measurement.
        val viewport = b.body.layoutParams as LinearLayout.LayoutParams
        val margin = -b.header.height - b.header.top - (b.header.layoutParams as LinearLayout.LayoutParams).bottomMargin
        if (viewport.topMargin != margin || viewport.height != b.page.height || viewport.weight != 0f) {
            b.body.layoutParams = LinearLayout.LayoutParams(viewport).apply {
                height = b.page.height
                topMargin = margin
                weight = 0f
            }
        }
    }

    private fun restoreInline() {
        inline?.let { if (it.layoutParams === appliedInline) it.layoutParams = originalInline }
        inline = null
        appliedInline = null
        originalInline = null
    }

    private fun extendInlineComments() {
        val list = b.inlineComments()
        if (list !== inline) restoreInline()
        if (list == null) return
        val parent = list.parent as? FrameLayout ?: return
        val p = list.layoutParams as? FrameLayout.LayoutParams ?: return
        if (p === appliedInline || kotlin.math.abs(parent.height - list.bottom - b.footer.height) > dp(1)) return
        inline = list
        originalInline = p
        appliedInline = FrameLayout.LayoutParams(p).apply {
            height = ViewGroup.LayoutParams.MATCH_PARENT
            bottomMargin = 0
        }
        list.layoutParams = appliedInline
    }

    private fun top(safe: Int, diameter: Int, y: Int) = with(b) {
        val pair = switcher
        val switch = pair != null && pair.group.visibility == View.VISIBLE &&
            (author.visibility != View.VISIBLE || pair.group.alpha > author.alpha)
        val inset = maxOf(dp(11), safe + dp(3))
        val end = row.width - inset
        val start = inset + diameter / 2
        val last = end - diameter / 2
        shift(back, start - back.left - back.width / 2)
        shift(search, last - search.left - search.width / 2)
        val follow = followControl
        val hasFollow = !switch && author.visibility == View.VISIBLE && follow != null &&
            follow.parent === author && follow.visibility == View.VISIBLE && follow.width > 0
        val followWidth = if (hasFollow) maxOf(dp(56), follow.width) else 0
        val searchStart = end - diameter
        val actionStart = if (hasFollow) searchStart - dp(8) - followWidth else searchStart
        followPlate.visibility = if (hasFollow) View.VISIBLE else View.INVISIBLE
        if (hasFollow) {
            shift(follow, actionStart + (followWidth - follow.width) / 2 - author.left - follow.left)
            followPlate.placePhotoPlate(actionStart, y, followWidth, diameter)
            followPlate.alpha = author.alpha * follow.alpha
        }
        val textStart = author.left + name.left
        val available = (actionStart - dp(14) - textStart).coerceAtLeast(0)
        val textWidth = minOf(available, name.width,
            (name.layout?.takeIf { it.lineCount > 0 }?.getLineWidth(0)?.roundToInt() ?: name.width) + dp(4))
        val titleEnd = minOf(actionStart - dp(6), textStart + textWidth + dp(8))
        if (name.width > available) {
            if (nameClip.right != available || nameClip.bottom != name.height) {
                nameClip.set(0, 0, available, name.height)
                name.clipBounds = nameClip
            }
        } else if (!nameClip.isEmpty) {
            nameClip.setEmpty()
            name.clipBounds = nativeNameClip
        }
        left.placePhotoPlate(inset, y, if (switch) diameter else maxOf(diameter, titleEnd - inset), diameter)
        right.placePhotoPlate(searchStart, y, diameter, diameter)
        if (pair == null) {
            selector.sync(false, b.dark(), 0)
            return@with
        }
        val tabs = pair.group
        val first = pair.first
        val second = pair.second
        val marker = pair.marker
        marker?.alpha = 0f
        if (switch) {
            val x = tabs.left + first.left
            selector.placePhotoPlate(x, y, second.right - first.left, diameter)
        }
        val index = when {
            second.isSelected != first.isSelected -> if (second.isSelected) 1 else 0
            marker != null -> if (marker.x + marker.width / 2f > (first.right + second.left) / 2f) 1 else 0
            else -> if (second.paint.isFakeBoldText) 1 else 0
        }
        selector.sync(switch, b.dark(), index)
    }

    private fun bottom(ime: Int, safe: Int): Unit = with(b) {
        val side = maxOf(symmetricGlassSideMarginPx(page, d), safe)
        val p = footer.layoutParams as FrameLayout.LayoutParams
        val width = page.width - side * 2
        if (width <= 0) return@with
        if (p.width != width || p.leftMargin != side || p.rightMargin != side) {
            footer.layoutParams = FrameLayout.LayoutParams(p).apply {
                this.width = width
                leftMargin = side
                rightMargin = side
                gravity = Gravity.BOTTOM or Gravity.LEFT
            }
        }
        val gap = glassHostBottomMarginPx(page, config) + bottomBarMarginIncreasePx(page, config)
        val available = minOf(page.height, page.rootView.height - ime)
        // The animation can extend above the Compose controls. Anchor both
        // plates to the actual control row even during the first relayout.
        val row = actionRow?.takeIf { it.parent === footer && it.height > 0 }
        val rowHeight = row?.height ?: footer.height
        val rowY = row?.y ?: 0f
        val y = available - (if (ime > 0) dp(4) else gap) - rowHeight
        val shift = y - footer.top - rowY
        if (footer.translationY != shift) footer.translationY = shift
        lower.visibility = if (footer.visibility == View.VISIBLE) View.VISIBLE else View.INVISIBLE
        lower.alpha = footer.alpha
        if (dark != b.dark()) {
            val effect = foreground(b.dark())
            foregroundOwner.setRenderEffect(effect)
            dark = b.dark()
        }
        editorBox.set(0, 0, editor.width, editor.height)
        footer.offsetDescendantRectToMyCoords(editor, editorBox)
        val gapX = dp(8)
        if (footerChildren != footer.childCount || reaction?.attached(footer) == false) {
            reaction?.reset()
            reaction = row?.let { PhotoReaction.find(footer, it) }
            footerChildren = footer.childCount
        }
        val native = reaction
        val slot = native?.slot ?: 0
        val actionWidth = 3 * slot + rowHeight
        val split = if (row != null && native != null && row.width == footer.width &&
            row.scaleX == 1f && row.scaleY == 1f && footer.width - actionWidth - gapX >= dp(48) &&
            kotlin.math.abs(row.width - 4 * slot - editorBox.right) <= dp(12)) {
            // The native row is end-aligned, with four equal slots. Place the last
            // slot at the cap centre. The other cap is exactly three pitches away.
            native.align()
            footer.width - actionWidth - gapX
        } else {
            native?.reset()
            (editorBox.right + dp(3)).coerceIn(width / 4, width / 2)
        }
        // Native editor and plates are siblings with different origins. Convert the
        // actual bounds during the inset transition as well as after the next layout.
        val localX = (footer.x - lower.x).roundToInt()
        val localY = (footer.y + rowY - lower.y).roundToInt()
        input.placePhotoPlate(localX, localY, split, rowHeight)
        actions.placePhotoPlate(localX + split + gapX, localY, footer.width - split - gapX, rowHeight)
    }

    // Compose draws both neutral fills and the foreground in a single display list.
    // Key only low-contrast neutrals. Preserve colored reaction states and glyph coverage.
    private fun foreground(night: Boolean): RenderEffect {
        val shader = RuntimeShader("""
            uniform shader content;
            uniform float night;
            half4 main(float2 p) {
                half4 c = content.eval(p);
                float3 rgb = float3(c.rgb) / max(float(c.a), 0.001);
                float3 ink = mix(1.0 - rgb, rgb, night);
                float contrast = max(ink.r, max(ink.g, ink.b));
                float keep = smoothstep(0.085 + 0.10 * night, 0.24 + 0.13 * night, contrast);
                return c * half(keep);
            }
        """.trimIndent())
        shader.setFloatUniform("night", if (night) 1f else 0f)
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    fun bounds() = "page=${b.page.width}x${b.page.height} body=${b.column.y + b.body.y}..${b.column.y + b.body.y + b.body.height} " +
        "edge=${b.column.y + b.header.y + left.top} blur=${config.topGradientBlurEnabled}/${config.bottomGradientBlurEnabled} " +
        "footer=${b.footer.y} plate=${lower.y + input.y} pitch=${reaction?.slot} " +
        "top=${left.width},${right.width} lower=${input.width},${actions.width} switch=${b.switcher != null}"

    fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> active = upper.down(event.rawX, event.rawY) ?: lower.down(event.rawX, event.rawY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active?.release(event.actionMasked == MotionEvent.ACTION_UP)
                active = null
            }
        }
    }

    fun close() {
        edges.close()
        reaction?.reset()
        upper.close()
        lower.close()
        if (dark != null) foregroundOwner.setRenderEffect(null)
        for ((view, bg) in backgrounds) if (view.background == null) view.background = bg
        for ((view, value) in hidden) if (view.visibility == View.GONE) view.visibility = value
        for ((view, offset) in offsets) view.translationX = offset
        for ((view, params) in original) if (view.layoutParams !== params) view.layoutParams = params
        for ((group, clips) in layers) {
            group.clipChildren = clips.first
            group.clipToPadding = clips.second
        }
        b.header.translationY = headerY
        b.header.translationZ = headerZ
        b.footer.translationY = footerY
        if (clearedInsets && b.page.paddingTop == 0 && b.page.paddingBottom == 0) {
            b.page.setPadding(b.page.paddingLeft, nativePageTop, b.page.paddingRight, nativePageBottom)
        }
        b.name.clipBounds = nativeNameClip
        b.switcher?.restore()
        restoreInline()
        if (lineAlpha != null) line?.alpha = lineAlpha
    }
}

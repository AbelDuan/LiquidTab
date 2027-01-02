package io.github.offlineglass.hook.adapters.mi_navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.*
import io.github.offlineglass.hook.adapters.mi_file_manager.FileActions
import io.github.offlineglass.targets.TargetSpec
import kotlin.math.roundToInt

internal class MiNavigationAdapter private constructor(
    override val key: String, val direct: Boolean = false, val detached: Boolean = false,
) : TargetAdapter {
    companion object {
        val calendar = MiNavigationAdapter("mi_calendar", direct = true)
        val clock = MiNavigationAdapter("mi_clock")
        val files = MiNavigationAdapter("mi_file_manager", detached = true)
    }
    val anchor = if (direct) "bottom_navigator" else "bottom_navigation_container"
    val tabCount = if (detached) 2 else 4
    val bindings = MiBindingCache(this)
    private val slots = if (detached) 3 else 4
    override val ownsNavigationFinding = true
    override val ownsNavigationDrawing = true
    override val ownsNavigationTap = true
    override val nativeSelectionReliable = true
    override val skipNavigationSnapshot = true
    override val managesNavigationSourceAppearance = true
    override val managesNativeTabVisibility = true
    override val recheckNavigationBindingOnLayout = true
    override val hasPerFrameScene = true
    override val updatesSceneDuringTapTransition = true
    override val suppressPlatformElevation = true
    override val allowsSystemBackgroundBlur = false
    override val usesNavigationOpticalMix = true
    override val drawsNavigationInOptics = true
    override val foregroundNavigationOverSelection = true
    override val actionOnlyIndices = if (detached) setOf(2) else emptySet()
    override val defersColdTapUntilMotionSettles = false
    override fun normalizeConfig(config: GlassConfig) = config.copy(hiddenMask = 0, detachedPublish = detached)
    private var lastGeometry: AdapterBarLayout? = null
    override fun barLayout(config: GlassConfig, width: Int, height: Int, density: Float, slots: Int): AdapterBarLayout? {
        if (!detached || height <= 0 || width <= height + 12f * density) return null
        val main = width - height - 12f * density
        val left = (width - height).toFloat()
        lastGeometry?.let {
            if (it.mainWidth == main && it.actionLeft == left && it.actionSize == height.toFloat()) return it
        }
        return AdapterBarLayout(main, left, height.toFloat(),
            2, listOf(0, 1), localMainOptics = true, localActionOptics = true, indicatorPressSlots = 5).also { lastGeometry = it }
    }
    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? =
        MiNavigationBinding.discover(root, this, bindings)?.let { NavigationCandidate(it.shell, slots, 1000) }
    override fun acceptsNavigationSource(navigation: ViewGroup) = bindings.read(navigation) != null
    override fun createNavigationState(context: Context): AppNavigationState = MiState(this)
}

private class MiState(private val adapter: MiNavigationAdapter) : AppNavigationState {
    private var binding: MiNavigationBinding? = null
    private val handoff = MiTabHandoff()
    private var alpha = 1f
    private var retry = 0L
    private var retrySource: java.lang.ref.WeakReference<ViewGroup>? = null
    private var reported = false
    private var captions: List<String>? = null
    private val glyphs = Array(4) { Glyph() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val menu = if (adapter.detached) FileActions() else null
    private val searchInk = if (adapter.detached) Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    } else null
    override val glasmioTabLabels get() = captions
    override fun suppressRedrawnSource() = false
    override fun setNativeBarTouchable(view: View?, touchable: Boolean) = true
    override fun pageAllowsNavigation(root: View?) = binding != null
    override fun retainNavigationWithoutNativeSource(selectedIndex: Int) = handoff.holding
    override fun allowsHostTouch() = !handoff.holding && binding?.valid() == true
    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int) =
        binding?.takeIf { it.shell === source && it.valid() }?.selected()

    override fun onHostPreDraw(host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
                               density: Float, barHeightPx: Int, surfaceColor: () -> Int) {
        // Action mode collapses the navigation shell to zero height. The window's
        // title, selection actions and mask have their own independent lifetime.
        if (host is GlassHostLayout && enabled) menu?.update(host) else menu?.release()
        syncTabs(host, source, enabled)
    }

    override fun onHostPreDrawDuringTapTransition(host: View) {
        // The shared host skips ordinary pre-draw while the indicator moves.
        // Keep the tab source live without rescanning the Files toolbar.
        if (host is GlassHostLayout) syncTabs(host, host.navigationSource, host.config.enabled)
    }

    private fun syncTabs(host: View, source: ViewGroup?, enabled: Boolean) {
        val bound = binding
        if (bound != null) {
            if (!enabled || bound.shell !== source) {
                releaseTabs()
            } else if (!bound.valid()) {
                // MIUIX can replace cells or insert a gradient sibling on first
                // visit. Validate the new structure before unmasking anything.
                val next = MiNavigationBinding.read(bound.shell, adapter, bound)
                if (next != null) {
                    unmask(bound, next)
                    next.owned = true
                    binding = next
                    adapter.bindings.remember(next)
                    host.invalidate()
                } else if (handoff.hold(SystemClock.uptimeMillis(), host)) {
                    if (bound.shell.alpha != 0f) bound.shell.alpha = 0f
                    return
                } else {
                    releaseTabs()
                }
            }
            handoff.ready()
        }
        if (!enabled || source == null || (binding == null && (!source.ready() || !source.isShown))) {
            retrySource = null
            return
        }
        if (binding == null) {
            if (retrySource?.get() === source && SystemClock.uptimeMillis() < retry) return
            val next = adapter.bindings.read(source)
            if (next == null) {
                retrySource = java.lang.ref.WeakReference(source)
                retry = SystemClock.uptimeMillis() + 180
                if (!reported) android.util.Log.w("LiquidTabMiTabs", "${adapter.key}: missing unique row, icon, title or selection")
                reported = true
                return
            }
            reported = false
            retrySource = null
            binding = next
            next.owned = true
            alpha = source.alpha
        }
        val b = binding ?: return
        // Invisible descendants cannot catch taps through the gaps in the new panel.
        // The source itself remains laid out and still signals page transitions.
        if (source.alpha != 0f) source.alpha = 0f
        if (b.row.visibility == View.VISIBLE) b.row.visibility = View.INVISIBLE
        b.action?.let { if (it.visibility == View.VISIBLE) it.visibility = View.INVISIBLE }
        if (captions == null || b.tabs.indices.any { !TextUtils.equals(captions?.getOrNull(it), b.tabs[it].title.text) }) {
            captions = b.tabs.map { it.title.text.toString() }
            host.invalidate()
        }
    }

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        val b = binding?.takeIf { !handoff.holding && it.shell === source && it.valid() } ?: return false
        val target = if (index == b.tabs.size) b.action else b.tabs.getOrNull(index)?.view
        if (target == null || !target.isEnabled || !target.isClickable) return false
        val pageChange = index in b.tabs.indices && index != b.selected()
        val clicked = target.performClick()
        handoff.routed(SystemClock.uptimeMillis(), clicked && pageChange)
        return clicked
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        val b = binding ?: return
        val normal = if (frame.darkGlass) Color.WHITE else 0xff202124.toInt()
        paint.textSize = minOf(frame.textSize * frame.scaledDensity, frame.height * .23f)
        val caption = if (frame.iconOnly) 0f else paint.descent() - paint.ascent() + frame.density
        val size = minOf(if (frame.glasmio) frame.glasmioIconPx else 28f * frame.density * frame.iconScale,
            frame.slotWidth * .74f, frame.height - caption - 4f * frame.density).coerceAtLeast(1f)
        val top = (frame.height - size - caption) / 2f
        frame.enabledIndices.forEachIndexed { slot, index ->
            val tab = b.tabs.getOrNull(index) ?: return@forEachIndexed
            val active = frame.hideSelectedForOptics || (!frame.glasmio &&
                frame.navigationOpticalMix <= .001f && index == frame.selectedIndex)
            paint.color = if (active) frame.accentColor else normal
            val cx = frame.channelCenter(slot)
            glyphs[index].draw(canvas, tab.icon, cx, top, size, active, paint.color)
            if (!frame.iconOnly) canvas.drawText(frame.localizeNavigationLabel(captions?.getOrNull(index)
                ?: tab.title.text.toString()), cx,
                top + size + frame.density - paint.ascent(), paint)
        }
        if (b.action == null) return
        val bar = frame.barLayout ?: return
        val ink = searchInk ?: return
        if (!frame.hideSelectedForOptics && bar.actionSize > 0f) {
            // The original search_fab includes the FAB's full 56-unit viewport.
            // Size the actual mark to the same optical cell as the other tabs.
            val unit = minOf(bar.actionSize * .50f, if (frame.glasmio) frame.glasmioIconPx
                else 28f * frame.density * frame.iconScale) / 28f
            val cx = bar.actionLeft + bar.actionSize / 2f
            val cy = bar.actionCenterY(frame.height.toFloat())
            ink.color = normal
            ink.strokeWidth = 2.35f * unit
            canvas.drawCircle(cx - 1.8f * unit, cy - 1.8f * unit, 8.45f * unit, ink)
            canvas.drawLine(cx + 4.25f * unit, cy + 4.25f * unit, cx + 10.25f * unit, cy + 10.25f * unit, ink)
        }
    }

    private fun unmask(old: MiNavigationBinding, replacement: MiNavigationBinding? = null) {
        old.owned = false
        adapter.bindings.forget(old)
        if (replacement == null && old.shell.alpha == 0f) old.shell.alpha = alpha
        if (old.row !== replacement?.row && old.row.visibility == View.INVISIBLE) old.row.visibility = View.VISIBLE
        old.action?.let { v ->
            if (v !== replacement?.action && v.visibility == View.INVISIBLE) v.visibility = View.VISIBLE
        }
    }
    private fun releaseTabs() {
        handoff.routed(0L, false)
        binding?.let { unmask(it) }
        binding = null
        captions = null
        retry = 0
        retrySource = null
        glyphs.forEach { it.clear() }
    }
    override fun onHostDetached() { menu?.release(); releaseTabs() }
    override fun dispose() = onHostDetached()
}

/** Keep native state lists and animation callbacks owned by Xiaomi. */
private class Glyph {
    private var source: Drawable? = null
    private var copy: Drawable? = null
    private var tint: Int? = null
    private val normal = intArrayOf(android.R.attr.state_enabled)
    private val active = normal + android.R.attr.state_selected
    fun clear() { source = null; copy = null; tint = null }
    fun draw(canvas: Canvas, view: ImageView, cx: Float, top: Float, size: Float, selected: Boolean, color: Int) {
        val native = view.drawable ?: source ?: return
        if (native !== source) {
            source = native
            copy = native.constantState?.newDrawable(view.resources)?.mutate()
            tint = null
        }
        val icon = copy
        if (icon == null) {
            val bounds = native.bounds
            if (bounds.isEmpty) return
            val saved = canvas.save()
            canvas.translate(cx - size / 2, top)
            canvas.scale(size / bounds.width(), size / bounds.height())
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            try { native.draw(canvas) } finally { canvas.restoreToCount(saved) }
            return
        }
        val state = if (selected) active else normal
        if (icon.state !== state) {
            icon.state = state
            icon.jumpToCurrentState()
        }
        if (tint != color) { icon.setTint(color); tint = color }
        icon.setBounds((cx - size/2).roundToInt(), top.roundToInt(), (cx + size/2).roundToInt(), (top + size).roundToInt())
        icon.draw(canvas)
    }
}

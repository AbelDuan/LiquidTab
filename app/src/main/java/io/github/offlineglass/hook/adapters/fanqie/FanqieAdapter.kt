package io.github.offlineglass.hook.adapters.fanqie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.adapters.NavigationLabelLocalization
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import io.github.offlineglass.hook.navigation.TextNavigationStyle
import io.github.offlineglass.targets.TargetSpec

internal object FanqieAdapter : TargetAdapter {
    override val key = targetSpec.key
    override val ownsNavigationFinding = true
    override val ownsNavigationDrawing = true
    override val managesNativeTabVisibility = true
    override val ownsNavigationTap = true
    override val usesNavigationOpticalMix = true
    override val nativeSelectionReliable = true
    override val skipNavigationSnapshot = true
    override val managesNavigationSourceAppearance = true
    override val preserveNativeSourceMetrics = true
    override val recheckNavigationBindingOnLayout = true
    override val hasPerFrameScene = true
    override val defersColdTapUntilMotionSettles = false

    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? {
        val home = FanqieBinding.discover(root) ?: return null
        return NavigationCandidate(home.frame, home.tabs.size, 1000)
    }
    override fun acceptsNavigationSource(navigation: ViewGroup) = FanqieBinding.bind(navigation)?.active() == true
    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec) = FanqieBinding.bind(group)?.tabs?.size ?: 0
    override fun createNavigationState(context: Context): AppNavigationState = FanqieState()
}

private class FanqieState : AppNavigationState {
    private val labels = io.github.offlineglass.hook.adapters.ReaderTabLabels()
    private var home: FanqieBinding? = null
    private val viewport = FanqieViewport()
    private val paint = TextNavigationStyle.labelPaint()
    private var originalAlpha = 1f
    private var nextProbe = 0L
    private var probeSource: ViewGroup? = null
    private var pending: FanqieBinding? = null
    private var artwork = 0
    private var tabTitles = emptyList<String>()
    private var panel: GlassHostLayout? = null
    private var inkKey: Any? = null
    private var inkLanguage = NavigationLabelLocalization.language
    private var english = false
    private var scaledDensity = 0f

    override fun glasmioArtworkKey(): Any? {
        val host = panel ?: return null
        val tabs = home?.tabs ?: return null
        if (tabs.size != tabTitles.size) return null
        // Native badges can animate independently. Cache only the static text passes.
        for (i in tabs.indices) {
            val tab = tabs[i]
            if (tab.dot?.visibility == View.VISIBLE || tab.badge?.visibility == View.VISIBLE ||
                !tabTitles[i].contentEquals(tab.title.text)) return null
        }
        val currentDensity = host.resources.displayMetrics.scaledDensity
        val currentEnglish = host.config.localizeNavigationLabels
        if (inkKey == null || currentDensity != scaledDensity || currentEnglish != english ||
            inkLanguage != NavigationLabelLocalization.language) {
            inkLanguage = NavigationLabelLocalization.language
            scaledDensity = currentDensity
            english = currentEnglish
            inkKey = Any()
        }
        return inkKey
    }

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int, surfaceColor: () -> Int,
    ) {
        val previous = probeSource
        if (previous != null && (!enabled || previous !== source || !previous.isAttachedToWindow ||
                home?.valid() == false)) release()
        if (!enabled || source == null || !source.isAttachedToWindow || source.width <= 0 || source.height <= 0) return
        if (home == null) {
            probeSource = source
            val now = SystemClock.uptimeMillis()
            if (now < nextProbe) return
            val bound = pending?.takeIf { it.valid() } ?: FanqieBinding.bind(source)
            pending = bound
            if (bound == null) {
                nextProbe = now + 400
                Log.w("LiquidTabFanqie", "Missing unique active home row or clickable titles")
                return
            }
            // A bound row can publish selection after layout without replacing
            // the tab cells. It does not need another structural lookup.
            if (!bound.visible() || bound.selected() == null || bound.inner.visibility != View.VISIBLE) return
            pending = null
            panel = host as? GlassHostLayout
            home = bound
            originalAlpha = source.alpha
            Log.i("LiquidTabFanqie", "Bound ${bound.tabs.size} native home tabs")
        }
        val current = home ?: return
        if (!current.visible()) {
            viewport.video.restore()
            return
        }
        if (source.alpha != 0f) source.alpha = 0f
        if (current.inner.visibility == View.VISIBLE) current.inner.visibility = View.INVISIBLE
        val gap = (host.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val activeTab = current.selected()
        viewport.update(current, barHeightPx + gap, activeTab)
        viewport.video.update(current.pages, host, activeTab, density)
        var signature = 1
        var titlesChanged = tabTitles.size != current.tabs.size
        for (i in current.tabs.indices) {
            val tab = current.tabs[i]
            if (!titlesChanged && !tabTitles[i].contentEquals(tab.title.text)) titlesChanged = true
            signature = signature * 31 + tab.title.currentTextColor
            signature = signature * 31 + (tab.dot?.visibility ?: 0)
            signature = signature * 31 + (tab.badge?.visibility ?: 0)
            signature = signature * 31 + tab.badge?.text.hashCode()
        }
        if (titlesChanged) {
            inkKey = null
            tabTitles = current.tabs.map { it.title.text.toString() }
            labels.update(source.context, tabTitles.map { it.trim() })
        }
        if (titlesChanged || signature != artwork) {
            artwork = signature
            host.invalidate()
        }
    }

    override fun suppressRedrawnSource() = false
    override fun setNativeBarTouchable(view: View?, touchable: Boolean) = true
    override fun pageAllowsNavigation(root: View?) = home?.active() == true
    override fun allowsHostTouch() = pageAllowsNavigation(null)
    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int) =
        home?.takeIf { it.frame === source && it.valid() }?.selected()
    // The native artwork is already a text label. Publishing a caption duplicates it in Glasmio.
    override fun resolveAutoDarkMode(host: View): Boolean? {
        val color = (home?.frame?.background as? ColorDrawable)?.color ?: return null
        return if (Color.alpha(color) == 255) Color.luminance(color) < .4f else null
    }
    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        val current = home?.takeIf { it.frame === source && it.active() } ?: return false
        val cell = current.tabs.getOrNull(index)?.cell ?: return false
        return cell.isEnabled && cell.performClick()
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame): Unit = with(frame) {
        val current = home ?: return
        paint.textSize = TextNavigationStyle.expandedTextSize(scaledDensity)
        val cy = height / 2f
        val baseline = cy - (paint.ascent() + paint.descent()) / 2
        val normal = if (darkGlass) Color.rgb(232, 230, 235) else Color.rgb(40, 40, 40)
        for ((slot, index) in enabledIndices.withIndex()) {
            val tab = current.tabs.getOrNull(index) ?: continue
            val label = localizeNavigationLabel(tab.title.text.toString())
            val cx = channelCenter(slot)
            val width = paint.measureText(label).coerceAtLeast(1f)
            val scale = minOf(TextNavigationStyle.labelScale(extraScale, 0f), slotWidth * .88f / width)
            val save = canvas.save()
            canvas.scale(scale, scale, cx, cy)
            paint.color = if (if (glasmio) hideSelectedForOptics else usesSelectedArtwork(index)) accentColor else normal
            canvas.drawText(label, cx, baseline, paint)
            canvas.restoreToCount(save)
            val badge = tab.badge?.takeIf { it.visibility == View.VISIBLE }
                ?: tab.dot?.takeIf { it.visibility == View.VISIBLE } ?: continue
            val mark = canvas.save()
            canvas.translate(minOf(cx + width * scale / 2, cx + slotWidth / 2 - badge.width),
                maxOf(badgeTopLimit, cy + paint.ascent() * scale - badge.height * .25f))
            try { badge.draw(canvas) } finally { canvas.restoreToCount(mark) }
        }
    }

    private fun release() {
        viewport.restore()
        home?.let {
            if (it.frame.alpha == 0f) it.frame.alpha = originalAlpha
            if (it.inner.visibility == View.INVISIBLE) it.inner.visibility = View.VISIBLE
        }
        panel = null
        inkKey = null
        tabTitles = emptyList()
        home = null
        pending = null
        probeSource = null
        artwork = 0
        nextProbe = 0
    }
    override fun onHostDetached() = release()
    override fun dispose() = release()
}

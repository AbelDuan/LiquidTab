package io.github.offlineglass.hook.adapters.weread

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.VectorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.adapters.NavigationLabelLocalization
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import io.github.offlineglass.targets.TargetSpec
import kotlin.math.roundToInt

internal object WeReadAdapter : TargetAdapter {
    override val key = targetSpec.key
    override val ownsNavigationFinding = true
    override val ownsNavigationDrawing = true
    override val managesNativeTabVisibility = true
    override val usesNavigationOpticalMix = true
    override val ownsNavigationTap = true
    override val nativeSelectionReliable = true
    override val skipNavigationSnapshot = true
    override val managesNavigationSourceAppearance = true
    override val recheckNavigationBindingOnLayout = true
    override val hasPerFrameScene = true
    override val defersColdTapUntilMotionSettles = false

    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? {
        val binding = WeReadBinding.discover(root) ?: return null
        return NavigationCandidate(binding.bar, binding.tabs.size, 1000)
    }

    override fun acceptsNavigationSource(navigation: ViewGroup) = WeReadBinding.bind(navigation)?.active() == true
    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec) = WeReadBinding.bind(group)?.tabs?.size ?: 0
    override fun createNavigationState(context: Context): AppNavigationState = WeReadState()
}

private class WeReadState : AppNavigationState {
    private val labels = io.github.offlineglass.hook.adapters.ReaderTabLabels()
    private var binding: WeReadBinding? = null
    private var originalAlpha = 1f
    private var masked = false
    private var nextProbe = 0L
    private var missedSource = java.lang.ref.WeakReference<ViewGroup>(null)
    private var missedRow = java.lang.ref.WeakReference<View>(null)
    private var missedCount = 0
    private val viewport = HomeViewport()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val icons = Array(4) { TabIcon() }
    private var artwork = 0
    private var captions: List<String>? = null
    private var panel: GlassHostLayout? = null
    private var inkKey: Any? = null
    private var inkDensity = 0f
    private var inkScale = 0f
    private var inkEnglish = false
    private var inkLanguage = NavigationLabelLocalization.language

    override fun glasmioArtworkKey(): Any? {
        val host = panel ?: return null
        val current = binding ?: return null
        val titles = captions ?: return null
        if (current.tabs.size != titles.size || current.tabs.size > icons.size) return null
        for (i in current.tabs.indices) {
            val tab = current.tabs[i]
            if (!icons[i].stableCopy(tab) || tab.dot?.visibility == View.VISIBLE ||
                tab.count?.visibility == View.VISIBLE || !titles[i].contentEquals(tab.title.text)) {
                inkKey = null
                return null
            }
        }
        val metrics = host.resources.displayMetrics
        val english = host.config.localizeNavigationLabels
        if (inkKey == null || inkDensity != metrics.density || inkScale != metrics.scaledDensity ||
            inkEnglish != english || inkLanguage != NavigationLabelLocalization.language) {
            inkDensity = metrics.density
            inkScale = metrics.scaledDensity
            inkEnglish = english
            inkLanguage = NavigationLabelLocalization.language
            inkKey = Any()
        }
        return inkKey
    }

    override val allowsSoftwareBackdropCapture = false
    override fun resolveBackdropScene(host: View): View? =
        binding?.pager?.takeIf { masked && it.isShown && it.rootView === host.rootView }


    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int, surfaceColor: () -> Int,
    ) {
        if (binding != null && (binding?.bar !== source || binding?.valid() == false || !enabled)) release()
        if (!enabled || source == null || !source.isAttachedToWindow) {
            nextProbe = 0L
            return
        }
        if (binding == null) {
            val row = source.getChildAt(0) as? ViewGroup
            if (source.width <= 0 || source.height <= 0 || row == null || row.childCount < 2) {
                nextProbe = 0L
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now < nextProbe && missedSource.get() === source && missedRow.get() === row &&
                missedCount == row.childCount) return
            val found = WeReadBinding.bind(source)
            if (found == null) {
                if (missedSource.get() !== source) missedSource = java.lang.ref.WeakReference(source)
                if (missedRow.get() !== row) missedRow = java.lang.ref.WeakReference(row)
                missedCount = row.childCount
                nextProbe = now + 300L
                android.util.Log.w("LiquidTabWeRead", "Home row no longer has unique tab, icon and action roles")
                return
            }
            panel = host as? GlassHostLayout
            binding = found
            originalAlpha = source.alpha
            android.util.Log.i("LiquidTabWeRead", "Bound home: ${found.tabs.map { it.role }}")
        }
        val current = binding ?: return
        if (!current.visiblePage()) return
        if (!masked) {
            if (current.selected() == null || current.row.visibility != View.VISIBLE) return
            masked = true
        }
        // The shell stays attached for page visibility. Its invisible inner row cannot
        // intercept touches in the transparent gap outside the floating panel.
        if (source.alpha != 0f) source.alpha = 0f
        if (current.row.visibility == View.VISIBLE) current.row.visibility = View.INVISIBLE
        val gap = (host.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        viewport.update(current, barHeightPx + gap)
        val previousTitles = captions
        var titlesChanged = previousTitles?.size != current.tabs.size
        var signature = 1
        for (index in current.tabs.indices) {
            val tab = current.tabs[index]
            signature = signature * 31 + System.identityHashCode(tab.icon.drawable)
            if (!titlesChanged && !previousTitles!![index].contentEquals(tab.title.text)) titlesChanged = true
            signature = signature * 31 + tab.title.currentTextColor
            signature = signature * 31 + tab.view.visibility
            signature = signature * 31 + (tab.dot?.visibility ?: 0)
            signature = signature * 31 + (tab.count?.visibility ?: 0)
            signature = signature * 31 + tab.count?.text.hashCode()
        }
        if (titlesChanged) {
            inkKey = null
            val names = current.tabs.map { it.title.text.toString() }
            captions = names
            labels.update(source.context, names.map { it.trim() })
        }
        if (titlesChanged || signature != artwork) {
            artwork = signature
            host.invalidate()
        }
    }

    override fun suppressRedrawnSource() = false
    override fun setNativeBarTouchable(view: View?, touchable: Boolean) = true
    override fun pageAllowsNavigation(root: View?) = masked && binding?.active() == true
    override fun allowsHostTouch() = pageAllowsNavigation(null)
    override fun isNavigationEntryAvailable(index: Int) =
        binding?.tabs?.getOrNull(index)?.view?.visibility?.let { it == View.VISIBLE }
    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int) =
        binding?.takeIf { it.bar === source && it.valid() }?.selected()
    override val glasmioTabLabels get() = captions
    override fun resolveAutoDarkMode(host: View): Boolean? {
        val color = (binding?.bar?.background as? ColorDrawable)?.color ?: return null
        return if (Color.alpha(color) == 255) Color.luminance(color) < 0.4f else null
    }

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        val current = binding?.takeIf { masked && it.bar === source && it.active() } ?: return false
        val tab = current.tabs.getOrNull(index) ?: return false
        val view = tab.view
        if (!view.isEnabled || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        if (view.hasOnClickListeners()) return view.performClick()
        // Shelf uses GestureDetector (singleTapUp/doubleTap), not an OnClickListener.
        if (tab.role != "shelf") return false
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int): Boolean {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, view.width / 2f, view.height / 2f, 0)
            return try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        return dispatch(MotionEvent.ACTION_DOWN) && dispatch(MotionEvent.ACTION_UP)
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        val current = binding ?: return
        paint.textSize = 10f * frame.scaledDensity * frame.height / (58f * frame.density)
        val labelHeight = if (frame.iconOnly) 0f else paint.descent() - paint.ascent() + frame.density
        // The shared 28/58 cell includes the side bearings of the reference symbols.
        // Native WeRead vectors extend to the edge; keep the same cell and baseline.
        val cell = minOf(frame.glasmioIconPx,
            frame.slotWidth * .72f, frame.height - labelHeight - 4 * frame.density).coerceAtLeast(1f)
        val size = cell * (22f / 28f)
        val top = (frame.height - labelHeight - size) / 2f
        frame.enabledIndices.forEachIndexed { slot, index ->
            val tab = current.tabs.getOrNull(index) ?: return@forEachIndexed
            val center = frame.channelCenter(slot)
            val selected = if (frame.glasmio) frame.hideSelectedForOptics else frame.usesSelectedArtwork(index)
            paint.color = if (selected) frame.accentColor else if (frame.darkGlass) Color.WHITE else Color.BLACK
            icons[index].draw(canvas, tab, center, top, size, selected, paint.color)
            if (!frame.iconOnly) {
                val label = frame.localizeNavigationLabel(tab.title.text.toString())
                canvas.drawText(label, center, (frame.height - labelHeight + cell) / 2f + frame.density - paint.ascent(), paint)
            }
            val badge = tab.count?.takeIf { it.visibility == View.VISIBLE }
                ?: tab.dot?.takeIf { it.visibility == View.VISIBLE } ?: return@forEachIndexed
            val save = canvas.save()
            canvas.translate(center + size * .35f - badge.width * .25f,
                maxOf(frame.badgeTopLimit, top - badge.height * .2f))
            try { badge.draw(canvas) } finally { canvas.restoreToCount(save) }
        }
    }

    private fun release() {
        if (masked) binding?.let {
            if (it.bar.alpha == 0f) it.bar.alpha = originalAlpha
            if (it.row.visibility == View.INVISIBLE) it.row.visibility = View.VISIBLE
        }
        viewport.restore()
        panel = null
        inkKey = null
        captions = null
        binding = null
        masked = false
        icons.forEach { it.clear() }
        nextProbe = 0L
    }
    override fun onHostDetached() = release()
    override fun dispose() = release()
}

private class TabIcon {
    private val normalState = intArrayOf(android.R.attr.state_enabled)
    private val selectedState = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_selected)
    private var source: Drawable? = null
    private var copy: Drawable? = null
    private var tint: Int? = null
    private var generation = 0
    fun clear() { source = null; copy = null; tint = null; generation = 0 }

    // Only reuse our own static copies. A native view, an animated/state list
    // drawable, a replacement source or updated bitmap must be drawn again.
    fun stableCopy(tab: WeReadTab): Boolean {
        if (source !== tab.icon.drawable) return false
        val drawable = copy ?: return false
        if (drawable.javaClass == VectorDrawable::class.java) return true
        if (drawable !is BitmapDrawable || drawable.javaClass != BitmapDrawable::class.java) return false
        val bitmap = drawable.bitmap ?: return false
        return !bitmap.isRecycled && bitmap.generationId == generation
    }

    fun draw(canvas: Canvas, tab: WeReadTab, center: Float, top: Float, size: Float, selected: Boolean, color: Int) {
        val native = tab.icon.drawable ?: return
        if (source !== native) {
            source = native
            copy = native.constantState?.newDrawable(tab.icon.resources)?.mutate()
            tint = null
        }
        val drawable = copy
        if (drawable == null) {
            if (tab.icon.width <= 0 || tab.icon.height <= 0) return
            val save = canvas.save()
            canvas.translate(center - size / 2, top)
            canvas.scale(size / tab.icon.width, size / tab.icon.height)
            try { tab.icon.draw(canvas) } finally { canvas.restoreToCount(save) }
            return
        }
        drawable.state = if (selected) selectedState else normalState
        if (tint != color) { drawable.setTint(color); tint = color }
        drawable.setBounds((center - size / 2).roundToInt(), top.roundToInt(),
            (center + size / 2).roundToInt(), (top + size).roundToInt())
        drawable.draw(canvas)
        generation = (drawable as? BitmapDrawable)?.bitmap?.generationId ?: 0
    }
}


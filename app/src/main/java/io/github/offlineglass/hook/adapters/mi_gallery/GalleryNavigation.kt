package io.github.offlineglass.hook.adapters.mi_gallery

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterBarLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import kotlin.math.min

/** The action is outside the tab row, including when the search route is temporarily absent. */
internal class GalleryNavigation(private val action: (Int) -> Unit) : TargetAdapter {
    companion object {
        // Flutter can keep reporting the outgoing tab for about 3 s after a
        // successful action. Retain the gesture until the owner catches up.
        const val CONFIRM_MS = 4200L
    }
    override val key = "mi_gallery"
    override val ownsHostLayout = true
    override val ownsNavigationDrawing = true
    override val ownsNavigationTap = true
    override val suppressPlatformElevation = true
    override val releaseOutlineClipping = true
    override val allowsSystemBackgroundBlur = false
    override val foregroundNavigationOverSelection = true
    override val drawsNavigationInOptics = true
    override val usesNavigationOpticalMix = true
    override val persistentNavigationOpticalMix = false
    override val foregroundMaskInsetDp = 0f
    override val foregroundUsesRenderedSelectionOutline = true
    override val actionOnlyIndices = setOf(2)
    override val glasmioTabLabels get() = targetSpec.entryLabels
    override val skipNavigationSnapshot = true
    override fun normalizeConfig(config: GlassConfig) = config.copy(
        hiddenMask = 0, detachedPublish = true, backdropCapture = false,
    )
    // Local to one attached host. The distance to Search is never a tab
    // slot, slider travel or a reason to stretch the main glass surface.
    var anchoredMainWidth: Int? = null
    private var lastGeometry: AdapterBarLayout? = null
    override fun barLayout(config: GlassConfig, width: Int, height: Int, density: Float, slots: Int): AdapterBarLayout? {
        val main = anchoredMainWidth?.toFloat() ?: (width - height - 12f * density)
        if (height <= 0 || main <= 0) return null
        val diameter = if (anchoredMainWidth == width) 0 else height
        val left = (width - diameter).toFloat()
        lastGeometry?.let {
            if (it.mainWidth == main && it.actionLeft == left && it.actionSize == diameter.toFloat()) return it
        }
        return AdapterBarLayout(main, left, diameter.toFloat(), 2, listOf(0,1),
            localMainOptics = true, localActionOptics = true, indicatorPressSlots = 5).also { lastGeometry = it }
    }

    var selected = 0
    var dark = false
    private var requested = -1
    private var requestExpiry = 0L
    fun resetRequest(index: Int = -1) {
        if (index >= 0 && requested != index) return
        requested = -1
        requestExpiry = 0L
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val detail = Path()
    private var searchScale = 0f
    private var searchDown = false
    private var animation: ValueAnimator? = null

    override fun createNavigationState(context: Context) = object : AppNavigationState {
        override val usesArtworkOnlyIndicatorLens = true
        override fun requiresSampledBackdrop() = false
        // Impeller already draws the live, refracted scene below this window.
        // The shared panel must not fill the absent Android view tree with
        // the opaque window theme color. Keep its optics, slider and artwork.
        override fun emptyGlasmioSceneColor(dark: Boolean) = Color.TRANSPARENT
        override fun forceDarkMode(selectedIndex: Int) = dark
        private var dragging = false
        override fun onBarGesture(phase: Int, host: View) {
            dragging = phase != 2
            if (!dragging) host.postInvalidateOnAnimation()
        }
        override fun acceptNativeNavigationSelection(index: Int, now: Long): Boolean? =
            if (dragging && requested < 0) false else null
        override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int {
            // The pre-click observation may equal a new reversal. Only
            // the owning dispatch can acknowledge it, never a draw pass.
            if (SystemClock.uptimeMillis() >= requestExpiry) requested = -1
            return if (requested < 0) selected else requested
        }
        override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
            if (index !in 0..2) return false
            if (index != 2) {
                requested = index
                // Only bridge dispatch to the next host update. The worker
                // alone owns the longer Flutter acknowledgement interval.
                requestExpiry = SystemClock.uptimeMillis() + 600L
                host.invalidate()
                host.postDelayed({ if (requested == index) host.invalidate() }, 620L)
            }
            action(index)
            return true
        }
        override fun actionButtonPressProgress() = searchScale
        override fun interceptNavigationTouch(host: View, event: MotionEvent): Boolean? {
            val layout = (host as? GlassHostLayout)?.animatedNavigationLayout()
            val down = (event.actionMasked == MotionEvent.ACTION_DOWN ||
                event.actionMasked == MotionEvent.ACTION_MOVE && searchDown) &&
                layout?.containsAction(host.height.toFloat(), event.x, event.y) == true
            if (down != searchDown) {
                searchDown = down
                animation?.cancel()
                animation = ValueAnimator.ofFloat(searchScale, if (down) 1f else 0f).apply {
                    duration = if (down) 90 else 150
                    addUpdateListener { searchScale = it.animatedValue as Float; host.invalidate() }
                    start()
                }
            }
            return null
        }
        override fun dispose() { animation?.cancel() }
        override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
            val bar = frame.barLayout ?: return
            val d = frame.density
            val base = if (frame.darkGlass) Color.WHITE else Color.rgb(31,31,33)
            val centerY = frame.height * .5f
            val showText = !frame.iconOnly && !frame.glasmio
            label.textSize = min(frame.textSize * frame.scaledDensity, frame.height * .24f)
            val caption = if (showText) label.descent() - label.ascent() else 0f
            val glyph = min(24*d*frame.iconScale, frame.height - caption - 9*d)
            val y = centerY - if (showText) (caption+2*d)*.5f else 0f
            for (i in 0..1) {
                val active = frame.hideSelectedForOptics || (frame.navigationOpticalMix <= .001f && frame.selectedIndex == i)
                val color = if (active) frame.accentColor else base
                val cx = frame.channelCenter(i)
                drawGlyph(canvas, i, cx, y, glyph, color, active)
                if (showText) {
                    label.color = color
                    val title = if (frame.managerEnglishLabels) (if (i==0) "Photos" else "Albums")
                        else targetSpec.entryLabels[i]
                    canvas.drawText(title, cx, y + glyph/2 + 2*d - label.ascent(), label)
                }
            }
            if (!frame.hideSelectedForOptics && bar.actionSize>0f) drawGlyph(canvas,2,bar.actionLeft + bar.actionSize*.5f,
                centerY, min(24*d*frame.iconScale,frame.height*.54f)*(1+.08f*searchScale),base,false)
        }
    }

    private fun drawGlyph(canvas: Canvas, index: Int, x: Float, y: Float, size: Float, color: Int, active: Boolean) {
        val save = canvas.save()
        canvas.translate(x,y)
        canvas.scale(size/24f,size/24f)
        icon.color = color
        icon.style = Paint.Style.STROKE
        icon.strokeWidth = if (active) 2.5f else 2f
        if (index==2) {
            icon.strokeWidth = 2.5f
            canvas.drawCircle(-2f,-2f,7.8f,icon)
            canvas.drawLine(3.6f,3.6f,10f,10f,icon)
        } else {
            canvas.drawRoundRect(-10f,-10f,10f,10f,3.5f,3.5f,icon)
            detail.reset()
            if (index==0) {
                icon.style = Paint.Style.FILL
                canvas.drawCircle(-4.6f,-4.8f,1.8f,icon)
                detail.moveTo(-9.6f,5f); detail.lineTo(-3f,-1f); detail.lineTo(1f,3f)
                detail.lineTo(5f,-1f); detail.lineTo(9.6f,4f)
                if (active) { detail.lineTo(9f,9f); detail.lineTo(-9f,9f); detail.close() }
                else icon.style = Paint.Style.STROKE
            } else {
                icon.style = Paint.Style.FILL
                detail.moveTo(0f,-7.5f); detail.quadTo(1f,-1f,7.5f,0f)
                detail.quadTo(1f,1f,0f,7.5f); detail.quadTo(-1f,1f,-7.5f,0f)
                detail.quadTo(-1f,-1f,0f,-7.5f)
                canvas.drawCircle(5.4f,-5.4f,1.5f,icon)
            }
            canvas.drawPath(detail,icon)
        }
        canvas.restoreToCount(save)
    }
}

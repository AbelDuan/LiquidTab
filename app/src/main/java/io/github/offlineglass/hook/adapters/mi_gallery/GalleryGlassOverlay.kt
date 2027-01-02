package io.github.offlineglass.hook.adapters.mi_gallery

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.SpringFloat
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.BottomBarIndicatorStyle
import io.github.offlineglass.rendering.PostureGlass
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Control
import kotlin.math.abs

/** Module-owned render/touch surface for Rust Gallery. It is deliberately NOT installed by
 * the legacy Java View adapter. A verified native bridge must first supply clean pixels,
 * original artwork, painted geometry and a window input region.
 */
internal class GalleryGlassOverlay(context: Context, private val bridge: GalleryNativeBridge) : View(context) {
    private val gesture = GalleryGestureModel()
    private val panel = GalleryGlassMaterial(this, "panel")
    private val indicator = GalleryGlassMaterial(this, "indicator", selectionLens = true)
    private val buttons = listOf(Control.SEARCH, Control.FILTER, Control.MORE)
        .associateWith { GalleryGlassMaterial(this, it.name) }
    private val cardMaterials = mutableMapOf<Long, GalleryGlassMaterial>()
    private val artworkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val interactionLight = io.github.offlineglass.rendering.IndicatorInteractionLight()
    private var config = GlassConfig()
    private var frame: GalleryNativeFrame? = null
    private var lastSession = -1L
    private var lastSequence = -1L
    private var position = 0f
    private var press = 0f
    private var scaleXValue = 1f
    private var scaleYValue = 1f
    private var activeVisual: Control? = null
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var generation = 0L
    private data class Request(val generation: Long, val session: Long, val revision: Long,
        val control: Control, var dispatchedAt: Long = 0L)
    private var pending: Request? = null
    private var commitQueued = false
    private var gestureLastDraw = 0L
    private var gestureDraws = 0
    private var gestureLongFrames = 0
    private var gestureMaxGap = 0L
    private var cardProgress = 1f
    private val cardSpring = SpringFloat(1f, 700f, .9f, .001f) { value, _ ->
        cardProgress = value.coerceIn(0f, 1f); invalidate()
    }
    private val positionSpring = SpringFloat(0f, 1_000f, 1f, .001f) { value, _ ->
        position = value; animationUpdated()
    }
    private val pressSpring = SpringFloat(0f, 1_000f, 1f, .001f) { value, _ ->
        press = value.coerceIn(0f, 1f); animationUpdated()
    }
    private val scaleXSpring = SpringFloat(1f, 250f, .6f, .001f) { value, _ ->
        scaleXValue = value; animationUpdated()
    }
    private val scaleYSpring = SpringFloat(1f, 250f, .7f, .001f) { value, _ ->
        scaleYValue = value; animationUpdated()
    }

    init { setWillNotDraw(false); isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun configure(value: GlassConfig) {
        checkMainThread()
        config = value.normalized()
        if (!config.enabled) clear()
        else invalidate()
    }

    /** UI thread only. Old sessions/sequences must never resurrect stale native controls. */
    fun submit(value: GalleryNativeFrame) {
        checkMainThread()
        val previous = frame
        if (value.session < lastSession || value.session == lastSession && value.sequence <= lastSequence) return
        lastSession = value.session; lastSequence = value.sequence
        val valid = value.valid(requireScene = !config.solidBarEnabled)
        if (!config.enabled || !bridge.connected || !bridge.targetForeground || !valid) {
            android.util.Log.w("GalleryRedraw", "reject enabled=${config.enabled} connected=${bridge.connected} foreground=${bridge.targetForeground} valid=$valid")
            clear()
            // The first rejected frame may already have hidden its native chrome.
            if (previous?.session != value.session) {
                runCatching { bridge.setTouchableRegion(value.session, Region()) }
                runCatching { bridge.restoreNativeChrome(value.session) }
            }
            return
        }
        val changed = previous == null || previous.session != value.session ||
            previous.layout.revision() != value.layout.revision() || previous.layout.panel() != value.layout.panel() ||
            previous.layout.controls() != value.layout.controls() || previous.modalActive != value.modalActive ||
            previous.cards.map { it.id } != value.cards.map { it.id }
        if (changed) {
            cancelInteraction()
            if (previous != null && previous.session != value.session) {
                runCatching { bridge.restoreNativeChrome(previous.session) }
            }
            clearMaterials()
        }
        frame = value
        if (value.cards.isNotEmpty() && previous?.cards?.map { it.id } != value.cards.map { it.id }) {
            cardSpring.snapTo(0f); cardSpring.animateTo(1f)
        }
        gesture.bind(value.layout)
        if (!gesture.active() && pending == null) positionSpring.snapTo(value.layout.nativeSelected().toFloat())
        val request = pending
        if (request?.dispatchedAt != null && request.dispatchedAt > 0L &&
            GalleryGestureModel.isTab(request.control) &&
            value.layout.nativeSelected() == if (request.control == Control.PHOTOS) 0 else 1) {
            pending = null
        }
        // Input geometry changes on navigation/modal transitions, not on every
        // camera frame. Repeated requestLayout forces expensive WMS relayouts
        // and can stall the same UI thread that drives the gesture springs.
        if (changed) updateTouchableRegion(value)
        invalidate()
    }

    private fun updateTouchableRegion(value: GalleryNativeFrame) {
        val total = Region()
        if (value.modalActive) {
            // The native popup owns menu hits, outside-dismiss and modal navigation blocking.
            // A non-touchable material overlay cannot accidentally select/reorder/delete photos.
            if (runCatching { bridge.setTouchableRegion(value.session, total) }.isFailure) clear()
            return
        }
        val clip = Region(0, 0, width.coerceAtLeast(value.viewport.right().toInt()),
            height.coerceAtLeast(value.viewport.bottom().toInt()))
        for ((control, bounds) in value.layout.controls()) {
            val part = Path()
            if (GalleryGestureModel.isTab(control)) part.addRect(bounds.rect(), Path.Direction.CW)
            else part.addOval(bounds.rect(), Path.Direction.CW)
            total.op(Region().apply { setPath(part, clip) }, Region.Op.UNION)
        }
        if (runCatching { bridge.setTouchableRegion(value.session, total) }.isFailure) clear()
    }

    override fun onDraw(canvas: Canvas) {
        val current = frame ?: return
        if (gesture.active()) {
            val now = SystemClock.elapsedRealtimeNanos()
            if (gestureLastDraw != 0L) {
                val gap = (now - gestureLastDraw) / 1_000_000
                if (gap > 25) ++gestureLongFrames
                gestureMaxGap = maxOf(gestureMaxGap, gap)
            }
            gestureLastDraw = now; ++gestureDraws
        }
        if (!bridge.connected || !bridge.targetForeground || !canvas.isHardwareAccelerated || !config.enabled) {
            android.util.Log.w("GalleryRedraw", "draw rejected connected=${bridge.connected} foreground=${bridge.targetForeground} hardware=${canvas.isHardwareAccelerated} enabled=${config.enabled}")
            clear(); return
        }
        val panelBounds = current.layout.panel().rect()
        panel.draw(canvas, current, panelBounds, config, circular = false)
        val selectedBounds = indicatorBounds(current)
        val opticalPress = if (config.liquidGlassEnabled && !config.solidBarEnabled) press else 0f
        val selectedPath = Path().apply {
            setBottomBarSquircle(selectedBounds, selectedBounds.height() / 2f,
                BottomBarIndicatorStyle.indicatorCurve(2, opticalPress))
        }
        interactionLight.outer(canvas, selectedBounds, selectedBounds.height()/2,
            current.density, current.dark, opticalPress)
        // Refract the clean photo scene. Including tab artwork here duplicates
        // and blurs it beneath the sharp foreground, even at rest.
        indicator.draw(canvas, current, selectedBounds, config, circular = false,
            indicator = true, press = opticalPress, sourceRevision = current.sequence) { hiddenGlass ->
            current.scene.firstOrNull { it.bounds.rect().contains(selectedBounds) }?.let {
                hiddenGlass.drawBitmap(it.pixels, null, it.bounds.rect(), artworkPaint)
            }
            // Match the shared composed-panel indicator input: sample the
            // hidden liquid material, its tint and optical highlight. Foreground
            // glyphs are deliberately drawn once, after this lens.
            panel.draw(hiddenGlass, current, panelBounds, config, circular = false)
        }
        var save = canvas.save()
        if (current.dark) {
            canvas.clipPath(selectedPath)
            interactionLight.inner(canvas, selectedBounds, opticalPress)
            canvas.restoreToCount(save)
            save = canvas.save()
        }
        canvas.clipOutPath(selectedPath)
        drawTabs(canvas, current, selected = false)
        canvas.restoreToCount(save)
        save = canvas.save()
        canvas.clipPath(selectedPath)
        drawTabs(canvas, current, selected = true)
        canvas.restoreToCount(save)
        for ((control, material) in buttons) {
            if (current.cards.any { it.anchor == control }) continue
            val bounds = current.layout.controls()[control]?.rect() ?: continue
            // Native circle size and position remain exact at rest. Only press feedback grows it.
            if (activeVisual == control) {
                val scale = 1f + .08f * press
                bounds.inset(-bounds.width() * (scale - 1f) / 2f, -bounds.height() * (scale - 1f) / 2f)
            }
            material.draw(canvas, current, bounds, config, circular = true, press = press)
            drawArtwork(canvas, current, control, selected = false)
        }
        for (card in current.cards) {
            val material = cardMaterials.getOrPut(card.id) { GalleryGlassMaterial(this, "popup-${card.anchor}") }
            val anchor = current.layout.controls()[card.anchor]?.rect() ?: card.bounds.rect()
            fun blend(a: Float, b: Float) = a + (b-a)*cardProgress
            val animated = RectF(blend(anchor.left, card.bounds.left()), blend(anchor.top, card.bounds.top()),
                blend(anchor.right, card.bounds.right()), blend(anchor.bottom, card.bounds.bottom()))
            material.nativeOutline = Path().apply { addRoundRect(animated,
                minOf(24*current.density, animated.height()/2), minOf(24*current.density, animated.height()/2), Path.Direction.CW) }
            material.nativeOutlineRevision = card.geometryRevision
            val saveCard = canvas.saveLayerAlpha(card.bounds.rect(), (card.alpha * 255).toInt())
            material.draw(canvas, current, animated, config, circular = false)
            artworkPaint.alpha = (255*cardProgress).toInt()
            canvas.drawBitmap(card.foreground, null, animated, artworkPaint)
            artworkPaint.alpha = 255
            canvas.restoreToCount(saveCard)
        }
    }

    private fun indicatorBounds(current: GalleryNativeFrame): RectF {
        val a = current.layout.tab(0).rect(); val b = current.layout.tab(1).rect()
        fun lerp(x: Float, y: Float) = x + (y - x) * position.coerceIn(0f, 1f)
        val rect = RectF(lerp(a.left, b.left), lerp(a.top, b.top), lerp(a.right, b.right), lerp(a.bottom, b.bottom))
        if (config.liquidGlassEnabled && !config.solidBarEnabled)
            rect.inset(-rect.width() * (scaleXValue - 1f) / 2f, -rect.height() * (scaleYValue - 1f) / 2f)
        return rect
    }

    private fun drawTabs(canvas: Canvas, current: GalleryNativeFrame, selected: Boolean) {
        drawArtwork(canvas, current, Control.PHOTOS, selected)
        drawArtwork(canvas, current, Control.ALBUMS, selected)
    }
    private fun drawArtwork(canvas: Canvas, current: GalleryNativeFrame, control: Control, selected: Boolean) {
        val image = current.artwork[control] ?: return
        canvas.drawBitmap(if (selected) image.selected else image.normal,
            null, image.bounds.rect(), artworkPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_MOVE) println("gallery-root-host touch action=${event.actionMasked} x=${event.x} y=${event.y} frame=${frame != null}")
        val current = frame ?: return false
        if (!config.enabled || !bridge.connected || !bridge.targetForeground || current.modalActive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureLastDraw = 0L; gestureDraws = 0; gestureLongFrames = 0; gestureMaxGap = 0L
                if (!gesture.down(event.getPointerId(0), event.x, event.y)) return false
                pending = null; commitQueued = false; generation++
                downX = event.x; downY = event.y; moved = false
                activeVisual = gesture.pressed()
                positionSpring.animateTo(gesture.preview())
                pressSpring.animateTo(1f)
                if (GalleryGestureModel.isTab(activeVisual)) {
                    scaleXSpring.animateTo(BottomBarIndicatorStyle.pressedScaleX(2))
                    scaleYSpring.animateTo(BottomBarIndicatorStyle.PRESS_SCALE)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> { cancelInteraction(); return true }
            MotionEvent.ACTION_MOVE -> {
                if (!gesture.active()) return true
                if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) moved = true
                if (moved) gesture.move(event.getPointerId(0), event.x, event.y)
                if (!gesture.active()) releasePress()
                else positionSpring.animateTo(gesture.preview())
                return true
            }
            MotionEvent.ACTION_UP -> {
                println("gallery-root-host gesture draws=$gestureDraws longFrames=$gestureLongFrames maxGap=${gestureMaxGap}ms")
                val action = gesture.up(event.getPointerId(0), event.x, event.y)
                if (action != null) {
                    if (!GalleryGestureModel.isTab(action)) {
                        // Menus/search should open on release, not after every
                        // unrelated spring has spent hundreds of ms settling.
                        bridge.dispatch(action, current.session, current.layout.revision())
                        pending = null
                        releasePress()
                        return true
                    }
                    pending = Request(++generation, current.session, current.layout.revision(), action)
                    if (GalleryGestureModel.isTab(action)) positionSpring.animateTo(if (action == Control.PHOTOS) 0f else 1f)
                } else positionSpring.animateTo(current.layout.nativeSelected().toFloat())
                releasePress()
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> { cancelInteraction(); return true }
        }
        return gesture.active()
    }

    private fun releasePress() {
        pressSpring.animateTo(0f); scaleXSpring.animateTo(1f); scaleYSpring.animateTo(1f)
    }
    private fun animationUpdated() {
        invalidate()
        val request = pending ?: return
        if (request.dispatchedAt != 0L || commitQueued || gesture.active() ||
            listOf(positionSpring, pressSpring, scaleXSpring, scaleYSpring).any { it.isRunning }) return
        if (!isAttachedToWindow || !isHardwareAccelerated || !bridge.targetForeground) { cancelInteraction(); return }
        commitQueued = true
        // Native routing waits for the full spring return AND the final optical frame submission.
        viewTreeObserver.registerFrameCommitCallback {
            if (pending !== request || request.generation != generation) return@registerFrameCommitCallback
            commitQueued = false
            val value = frame
            if (value == null || value.session != request.session || value.layout.revision() != request.revision ||
                !bridge.connected || !bridge.targetForeground || !isAttachedToWindow) { cancelInteraction(); return@registerFrameCommitCallback }
            request.dispatchedAt = SystemClock.uptimeMillis()
            if (!runCatching { bridge.dispatch(request.control, request.session, request.revision) }.getOrDefault(false)) {
                clear()
            } else {
                postDelayed({
                    if (pending === request) {
                        pending = null
                        frame?.let { positionSpring.animateTo(it.layout.nativeSelected().toFloat()) }
                    }
                }, 800L)
            }
        }
        postInvalidateOnAnimation()
    }

    private fun cancelInteraction() {
        pending = null; commitQueued = false; generation++; gesture.cancel(); activeVisual = null
        listOf(positionSpring, pressSpring, scaleXSpring, scaleYSpring).forEach { it.cancel() }
        position = frame?.layout?.nativeSelected()?.toFloat() ?: 0f
        press = 0f; scaleXValue = 1f; scaleYValue = 1f
        positionSpring.snapTo(position); pressSpring.snapTo(0f)
        scaleXSpring.snapTo(1f); scaleYSpring.snapTo(1f)
        invalidate()
    }
    private fun clearMaterials() {
        panel.clear(); indicator.clear(); buttons.values.forEach { it.clear() }
        cardMaterials.values.forEach { it.clear() }; cardMaterials.clear()
    }
    fun clear() {
        checkMainThread()
        val previous = frame
        frame = null
        cancelInteraction(); gesture.clear(); clearMaterials()
        PostureGlass.track(this, false)
        if (previous != null) {
            runCatching { bridge.setTouchableRegion(previous.session, Region()) }
            runCatching { bridge.restoreNativeChrome(previous.session) }
        }
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus && !bridge.targetForeground) clear()
    }
    override fun onDetachedFromWindow() { clear(); super.onDetachedFromWindow() }
    private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper()) { "Gallery renderer is UI-thread owned" }
}

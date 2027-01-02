package io.github.offlineglass.hook.adapters.mi_gallery

import io.github.offlineglass.rendering.setFloatUniformExact

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.view.Surface
import android.view.View
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.BloomTiltTracker
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.BottomBarIndicatorStyle
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.rendering.PostureGlass
import io.github.offlineglass.rendering.indicatorHighlightAlpha
import io.github.offlineglass.rendering.indicatorChromaticAberration
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/** Uses the accepted shared AGSL, including flowing optics and safe zero-blur sampling.
 * No native Xiaomi glass filter, new optical formula or per-app sensor listener.
 */
internal class GalleryGlassMaterial(private val owner: View, name: String, private val selectionLens: Boolean = false) {
    /** Native popup path, already transformed to the current screen-space animation frame. */
    var nativeOutline: Path? = null
    var nativeOutlineRevision: Long = 0L
    private val lens by lazy(LazyThreadSafetyMode.NONE) { PostureGlass.shader(if (selectionLens) GlassHostLayout.ROUNDED_RECT_DISPERSION_SHADER
        else GlassHostLayout.ROUNDED_RECT_REFRACTION_SHADER, flowing = !selectionLens) }
    private val node = RenderNode("Gallery-$name")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bloom by lazy(LazyThreadSafetyMode.NONE) { io.github.offlineglass.rendering.GlassEdgeHighlight.shader() }
    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val localPath = Path()
    private val path = Path()
    private var recordingKey: List<Any>? = null
    private var effectKey: List<Any>? = null
    private val indicatorFinish = if (selectionLens) GalleryIndicatorFinish() else null

    fun draw(canvas: Canvas, frame: GalleryNativeFrame, rect: RectF, config: GlassConfig,
        circular: Boolean, indicator: Boolean = false, press: Float = 0f,
        sourceRevision: Long = frame.sequence,
        source: ((Canvas) -> Unit)? = null) {
        if (rect.isEmpty || !canvas.isHardwareAccelerated) return
        val density = frame.density
        val blur = config.blurRadius * density
        val padding = ceil(NativeBackdropBlur.padding(blur, 24f * density))
        val w = ceil(rect.width() + padding * 2).toInt()
        val h = ceil(rect.height() + padding * 2).toInt()
        val radius = if (nativeOutline != null) min(24f * density, min(rect.width(), rect.height()) / 2f)
            else min(rect.width(), rect.height()) / 2f
        val curve = if (indicator) BottomBarIndicatorStyle.indicatorCurve(2,
            if (config.liquidGlassEnabled && !config.solidBarEnabled) press else 0f) else -1f
        path.reset()
        if (nativeOutline != null) path.set(nativeOutline!!)
        else if (circular) path.addOval(rect, Path.Direction.CW)
        else path.setBottomBarSquircle(rect, radius, curve)
        if (config.solidBarEnabled || (indicator && !config.liquidGlassEnabled)) {
            if (node.hasDisplayList()) node.discardDisplayList()
            PostureGlass.track(owner, false)
            val fill = if (indicator) BottomBarIndicatorStyle.restingFill(frame.dark, config.selectedAccent,
                if (config.customAccentEnabled) config.customAccentColor else Color.WHITE, .10f)
                else if (frame.dark) Color.rgb(32, 32, 32) else Color.WHITE
            if (indicator) {
                paint.color = fill
                canvas.drawPath(path, paint)
            } else io.github.offlineglass.rendering.FlatGlassSurface.draw(canvas, path, paint, fill,
                frame.dark, density, false)
            if (!indicator && config.outlineEnabled) drawBloom(canvas, rect, frame, config, false, 0f)
            return
        }
        val tile = frame.scene.firstOrNull { it.bounds.rect().contains(rect) } ?: return
        val key = listOf(frame.session, sourceRevision, tile.pixels, RectF(rect), padding, w, h)
        if (recordingKey != key || !node.hasDisplayList()) {
            node.setPosition(0, 0, w, h)
            val recording = node.beginRecording(w, h)
            try {
                recording.translate(padding - rect.left, padding - rect.top)
                if (source != null) source(recording)
                else recording.drawBitmap(tile.pixels, null, tile.bounds.rect(), bitmapPaint)
            } finally { node.endRecording() }
            recordingKey = key
        }
        val flowing = config.postureEffectsEnabled && config.liquidGlassEnabled && !config.solidBarEnabled
        val opticsKey = listOf(RectF(rect), tile.bounds, padding, config, circular, curve,
            nativeOutlineRevision, nativeOutline != null, if (selectionLens) press else 0f)
        val opticsChanged = effectKey != opticsKey
        if (opticsChanged) {
            lens.setFloatUniform("size", rect.width(), rect.height())
            lens.setFloatUniform("offset", -padding, -padding)
            lens.setFloatUniform("cornerRadii", radius, radius, radius, radius)
            // Only sample real captured pixels, including at the display edge and zero blur.
            if (!selectionLens) lens.setFloatUniform("safeSampleBounds",
                maxOf(.5f, padding + tile.bounds.left() - rect.left + .5f),
                maxOf(.5f, padding + tile.bounds.top() - rect.top + .5f),
                minOf(w - .5f, padding + tile.bounds.right() - rect.left - .5f),
                minOf(h - .5f, padding + tile.bounds.bottom() - rect.top - .5f))
            val lensProgress = press.coerceAtLeast(.72f)
            lens.setFloatUniform("refractionHeight", if (selectionLens) (5.5f + 2.5f * press) * density else 24f * density)
            lens.setFloatUniform("refractionAmount", (if (selectionLens) -(14f + 5f * press) * density * lensProgress
                else -24f * density * PostureGlass.REFRACTION_SCALE) * config.refractionScale)
            lens.setFloatUniform("depthEffect", if (selectionLens) 1f else 0f)
            if (selectionLens) {
                lens.setFloatUniform("chromaticAberration", indicatorChromaticAberration(press, .42f))
                lens.setFloatUniform("postureTilt", 0f, 0f)
            } else {
                lens.setFloatUniform("detachedGeometry", 0f, 0f, 0f)
                lens.setFloatUniformExact("flowingLiquidEnabled", 1f)
                lens.setFloatUniformExact("unifiedDropletPilot", 0f)
                lens.setFloatUniformExact("directionalRimPilot", 0f)
                lens.setFloatUniformExact("monotoneFlowPilot", 0f)
                lens.setFloatUniformExact("flowMotionEnabled", 1f)
            }
            // Match the shared renderer: normal capsules use its analytic
            // rounded-rectangle normal. Polygon normals on a wide pill create
            // visible radial steps around the ends.
            val contourShape = !circular && selectionLens
            lens.setFloatUniform("continuousShape", if (contourShape) 1f else 0f)
            if (contourShape) {
                val points = if (nativeOutline == null) {
                    BottomBarIndicatorStyle.contour(rect.width(), rect.height(), radius, curve)
                } else {
                    path.offset(-rect.left, -rect.top, localPath)
                    val measure = PathMeasure(localPath, true)
                    val point = FloatArray(2)
                    FloatArray(128).also { values ->
                        for (i in 0 until 64) {
                            measure.getPosTan(measure.length * i / 64f, point, null)
                            values[i * 2] = point[0]; values[i * 2 + 1] = point[1]
                        }
                    }
                }
                var area = 0f
                for (i in 0 until 64) {
                    val j = (i + 1) % 64
                    area += points[i * 2] * points[j * 2 + 1] - points[j * 2] * points[i * 2 + 1]
                }
                lens.setFloatUniform("shapeOrientation", if (area >= 0f) 1f else -1f)
                lens.setFloatUniform("shapePoints", points)
            }
        }
        if (!selectionLens) PostureGlass.sync(lens, owner, flowing, config.liquidViscosity,
            config.flowHorizontalStrength, config.flowVerticalStrength)
        val motionChanged = PostureGlass.effectChanged(lens)
        if (opticsChanged || motionChanged) {
            val background = NativeBackdropBlur.effect(blur)
            node.setRenderEffect(if (config.liquidGlassEnabled && !config.solidBarEnabled)
                RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"), background)
                else background)
            effectKey = opticsKey
        }
        val saved = canvas.save()
        canvas.clipPath(path)
        canvas.translate(rect.left - padding, rect.top - padding)
        canvas.drawRenderNode(node)
        canvas.restoreToCount(saved)
        paint.color = if (config.solidBarEnabled) {
            if (frame.dark) Color.rgb(32, 32, 32) else Color.WHITE
        } else if (indicator) BottomBarIndicatorStyle.restingFill(frame.dark, config.selectedAccent,
            if (config.customAccentEnabled) config.customAccentColor else Color.WHITE,
            if (press <= .001f) .10f else 0f)
        else Color.argb(((if (frame.dark) config.darkAlpha else config.lightAlpha) * 255).toInt(),
            if (frame.dark) 33 else 255, if (frame.dark) 31 else 255, if (frame.dark) 38 else 255)
        canvas.drawPath(path, paint)
        if (indicator && press <= .001f && config.liquidGlassEnabled && !config.solidBarEnabled)
            indicatorFinish?.draw(canvas, rect, density, frame.dark, curve)
        if (config.outlineEnabled) drawBloom(canvas, rect, frame, config, indicator, press)
    }

    private fun drawBloom(canvas: Canvas, rect: RectF, frame: GalleryNativeFrame,
        config: GlassConfig, indicator: Boolean, press: Float) {
        var gx = if (config.postureEffectsEnabled) BloomTiltTracker.gravityX else 0f
        var gy = if (config.postureEffectsEnabled) BloomTiltTracker.gravityY else 0f
        when (owner.display?.rotation ?: Surface.ROTATION_0) {
            Surface.ROTATION_90 -> { val x = gx; gx = -gy; gy = x }
            Surface.ROTATION_180 -> { gx = -gx; gy = -gy }
            Surface.ROTATION_270 -> { val x = gx; gx = gy; gy = -x }
        }
        val magnitude = gx * gx + gy * gy
        if (magnitude > BloomTiltTracker.GRAVITY_DIR_THRESHOLD_SQ) {
            val inverse = 1f / sqrt(magnitude); gx *= inverse; gy *= inverse
        } else { gx = 0f; gy = -1f }

        val dx = gx; val dy = gy
        val length = sqrt(dx * dx + dy * dy + .0025f)
        bloom.setFloatUniform("halfView", rect.width() / 2f, rect.height() / 2f)
        bloom.setFloatUniform("highlightAlpha", if (indicator) indicatorHighlightAlpha(press, frame.dark) * 2f * config.darkBarHighlightStrength
            else ((if (frame.dark) .58f else .75f) * config.darkBarHighlightStrength).coerceIn(0f, 1f))
        bloom.setColorUniform("strokeColor", Color.WHITE)
        bloom.setFloatUniform("strokeAlphaMul", .12f)
        bloom.setFloatUniform("lightDir1", dx / length, dy / length, -.05f / length)
        bloom.setColorUniform("lightColor1", Color.WHITE)
        bloom.setFloatUniform("lightIntensity1", 1f)
        val secondaryLength = sqrt(.26f)
        bloom.setFloatUniform("lightDir2", 0f, .1f / secondaryLength, -.5f / secondaryLength)
        bloom.setColorUniform("lightColor2", Color.WHITE)
        bloom.setFloatUniform("lightIntensity2", .4f)
        bloomPaint.shader = bloom; bloomPaint.strokeWidth = frame.density
        path.offset(-rect.left, -rect.top, localPath)
        val save = canvas.save()
        canvas.translate(rect.left, rect.top)
        io.github.offlineglass.rendering.GlassEdgeHighlight.draw(
            canvas, localPath, bloomPaint, bloom, frame.density, frame.dark, config.darkBarHighlightStrength > 0f)
        canvas.restoreToCount(save)
    }

    fun clear() {
        node.discardDisplayList()
        node.setRenderEffect(null)
        recordingKey = null; effectKey = null
    }
}

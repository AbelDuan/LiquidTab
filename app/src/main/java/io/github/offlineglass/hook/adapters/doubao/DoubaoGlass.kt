package io.github.offlineglass.hook.adapters.doubao

import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.setGlasmioContour
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import io.github.offlineglass.hook.glasmio.GlasmioControls
import io.github.offlineglass.hook.glasmio.GlasmioLiveSource
import io.github.offlineglass.rendering.*
import kotlin.math.roundToInt

/** Draw inside the native row, below all native controls. Only the message
 * RecyclerView supplies pixels, so neither row can capture itself. */
internal class DoubaoGlass(
    private val owner: ViewGroup, private val list: ViewGroup,
    private val source: GlasmioLiveSource, private val optics: DoubaoOptics, count: Int,
    composer: Boolean = false,
    private val commands: Boolean = false,
) : Drawable() {
    private companion object {
        val field = runCatching {
            View::class.java.getDeclaredField("mRenderNode").apply { isAccessible = true }
        }.getOrNull()
    }

    private val controls = GlasmioControls()
    private var plates = arrayOfNulls<DoubaoOptics.Plate>(count)
    private var ready = false
    private var preview: io.github.offlineglass.config.GlasmioFace? = null
    private val scene = runCatching { field?.get(list) as? RenderNode }.getOrNull()
    private val contour = if (composer) ContinuousRoundedRectangle(28.dp) else null
    private var opticalBounds: RectF? = null
    private var boxes = Array(count) { RectF() }
    private val here = IntArray(2)
    private val d = owner.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rim = if (composer || commands) Rim(d, composer) else null
    private val commandInset = if (commands) maxOf(1f, kotlin.math.ceil(.3f * d)) else 0f
    private val adjusted = RectF()
    private var samples = arrayOfNulls<RenderNode>(count)
    // One mutable program per plate. Each draw still captures the current
    // scene, updates pose/geometry and creates a fresh effect snapshot.
    private var lenses = arrayOfNulls<RuntimeShader>(count)
    private var saved: Drawable? = null
    private var config: GlassConfig? = null
    private var dark = false
    private var revision = 0L
    private var dx = 0f
    private var dy = 0f

    fun resize(count: Int) {
        if (count == boxes.size) return
        for (i in count until samples.size) samples[i]?.discardDisplayList()
        for (i in count until plates.size) plates[i]?.release()
        plates = plates.copyOf(count)
        samples = samples.copyOf(count)
        lenses = lenses.copyOf(count)
        boxes = Array(count) { boxes.getOrNull(it) ?: RectF() }
        revision++
        owner.invalidate()
    }

    fun box(index: Int, rect: RectF) {
        adjusted.set(rect)
        // The native rail is exactly as tall as each item. Leave an exterior
        // pixel for both horizontal tangents instead of clipping the stroke.
        if (commands && !rect.isEmpty) adjusted.inset(0f, commandInset)
        if (boxes[index] == adjusted) return
        boxes[index].set(adjusted)
        if (contour != null) opticalBounds = RectF(rect)
        revision++
        owner.invalidate()
    }

    fun bind(next: GlassConfig, night: Boolean, listOrigin: IntArray) {
        if (owner.background !== this) {
            saved = owner.background
            owner.background = this
        }
        owner.getLocationInWindow(here)
        // drawRenderNode applies the producer's local placement itself.
        val x = (listOrigin[0] - here[0]) - list.x
        val y = (listOrigin[1] - here[1]) - list.y
        val live = scene?.hasDisplayList() == true
        val face = if (next.glassmioEnabled) XhsGlassFace.face else null
        if (x == dx && y == dy && config == next && dark == night && ready == live && preview == face) return
        if (config?.glassmioEnabled == true && !next.glassmioEnabled) releasePlates()
        if (config != next && (next.glassmioEnabled || next.solidBarEnabled || !next.liquidGlassEnabled))
            lenses.fill(null)
        ready = live
        preview = face
        dx = x
        dy = y
        dark = night
        config = next
        revision++
        owner.invalidate()
    }

    override fun draw(canvas: Canvas) {
        val cfg = config ?: return
        val w = owner.width
        val h = owner.height
        if (w < 1 || h < 1 || boxes.isEmpty() || boxes.all { it.isEmpty }) return
        val base = if (dark) 0xff17171a.toInt() else Color.WHITE
        if (canvas.isHardwareAccelerated) {
            val edge = rim?.takeIf { cfg.glassmioEnabled && cfg.outlineEnabled }
            val save = canvas.save()
            val rendered = try {
                edge?.exclude(canvas, boxes, revision)
                val direct = cfg.glassmioEnabled && cfg.liquidGlassEnabled && !cfg.solidBarEnabled &&
                    scene != null && optics.draw(canvas, plates, boxes, contour, scene, dx, dy, dark)
                direct || controls.draw(owner, canvas, cfg, dark, scene, dx, dy, w, h,
                    boxes = if (contour == null) boxes else null, contour = contour,
                    opticalBounds = opticalBounds, signature = revision, liveSource = source)
            } finally {
                canvas.restoreToCount(save)
            }
            if (rendered) {
                edge?.draw(canvas, dark)
                return
            }
        }

        for ((i, rect) in boxes.withIndex()) {
            if (rect.isEmpty) continue
            val radius = minOf(rect.height() * .5f, 28f*d)
            path.rewind()
            if (contour != null) path.setGlasmioContour(rect, radius)
            else path.addRoundRect(rect, radius, radius, Path.Direction.CW)
            if (cfg.solidBarEnabled || !canvas.isHardwareAccelerated || scene == null || !scene.hasDisplayList()) {
                FlatGlassSurface.draw(canvas, path, paint, base, dark, d, cfg.outlineEnabled)
                continue
            }
            val node = samples[i] ?: RenderNode("DoubaoControl").also { samples[i] = it }
            val pad = (24f*d).roundToInt()
            val width = rect.width().roundToInt() + 2*pad
            val height = rect.height().roundToInt() + 2*pad
            node.setPosition(0, 0, width, height)
            val c = node.beginRecording(width, height)
            try {
                c.drawColor(base)
                c.translate(dx-rect.left+pad, dy-rect.top+pad)
                c.drawRenderNode(scene)
            } finally { node.endRecording() }
            val blur = NativeBackdropBlur.effect(cfg.blurRadius*d)
            val effect = if (cfg.liquidGlassEnabled && !cfg.glassmioEnabled) {
                val shader = lenses[i] ?: PostureGlass.shader(KYANT_LENS_SHADER, flowing = false)
                    .also { lenses[i] = it }
                shader.setFloatUniform("size", rect.width(), rect.height())
                shader.setFloatUniform("offset", -pad.toFloat(), -pad.toFloat())
                shader.setFloatUniform("cornerRadii", radius, radius, radius, radius)
                shader.setFloatUniform("refractionHeight", minOf(radius, 12f*d))
                shader.setFloatUniform("refractionAmount", -24f*d*cfg.refractionScale)
                shader.setFloatUniform("depthEffect", 0f)
                PostureGlass.sync(shader, owner, cfg.postureEffectsEnabled, cfg.liquidViscosity,
                    cfg.flowHorizontalStrength, cfg.flowVerticalStrength)
                RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"), blur)
            } else blur
            node.setRenderEffect(effect)
            val checkpoint = canvas.save()
            canvas.clipPath(path)
            canvas.translate(rect.left-pad, rect.top-pad)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(checkpoint)
            paint.color = if (dark) 0x55202022 else 0x66ffffff
            canvas.drawPath(path, paint)
            if (cfg.outlineEnabled) FlatGlassSurface.outline(canvas, path, paint, dark, d)
        }
    }

    /** Replace the sampled outside hairline only. Keep the lens, highlight and
     * shadow on their original sides of the face. Geometry is local to the row. */
    private class Rim(private val density: Float, private val composer: Boolean) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = GlassEdgeHighlight.BLACK_HAIRLINE_STROKE_DP * .5f * density
            color = Color.BLACK
        }
        private val band = Path()
        private val line = Path()
        private val shape = Path()
        private val bounds = RectF()
        private var last = -1L

        private fun add(path: Path, rect: RectF, outset: Float) {
            bounds.set(rect)
            bounds.inset(-outset, -outset)
            val r = minOf(rect.width(), rect.height()) * .5f
            if (composer) {
                shape.setGlasmioContour(bounds, minOf(28f * density, r) + outset)
                path.addPath(shape)
            } else path.addRoundRect(bounds, r + outset, r + outset, Path.Direction.CW)
        }

        fun exclude(canvas: Canvas, boxes: Array<RectF>, revision: Long) {
            if (revision != last) {
                last = revision
                band.rewind()
                band.fillType = Path.FillType.EVEN_ODD
                line.rewind()
                for (rect in boxes) {
                    if (rect.isEmpty) continue
                    add(band, rect, stroke.strokeWidth + .5f)
                    add(band, rect, 0f)
                    add(line, rect, stroke.strokeWidth * .5f)
                }
            }
            canvas.clipOutPath(band)
        }

        fun draw(canvas: Canvas, dark: Boolean) {
            stroke.alpha = if (dark) 78 else GlassEdgeHighlight.LIGHT_BLACK_HAIRLINE_ALPHA
            canvas.drawPath(line, stroke)
        }
    }

    private fun releasePlates() {
        for (plate in plates) plate?.release()
        plates.fill(null)
    }

    fun release() {
        releasePlates()
        controls.release()
        PostureGlass.track(owner, false)
        for (node in samples) node?.discardDisplayList()
        lenses.fill(null)
        if (owner.background === this) owner.background = saved
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

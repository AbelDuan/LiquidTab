package io.github.offlineglass.hook.adapters.amap

/* Archived: AMap only customizes the bottom navigation. See WORKSPACE.md.

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.unit.Density
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.setGlasmioContour
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import io.github.offlineglass.hook.glasmio.GlasmioPanel
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.BottomBarRefraction
import io.github.offlineglass.rendering.GlassEdgeHighlight
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.rendering.NativeGlassEdge
import io.github.offlineglass.rendering.PostureGlass

/** Draw inside the padded container, behind all native search content. */
internal class AmapHomeMaterial(private val owner: ViewGroup) : Drawable() {
    private val container = owner.parent as ViewGroup
    private val shape = Path()
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ambient = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.TRANSPARENT }
    private val edge = NativeGlassEdge()
    private val node = RenderNode("LiquidTab-Amap-HomeSearch")
    private val lens by lazy { PostureGlass.shader(GlassHostLayout.ROUNDED_RECT_REFRACTION_SHADER) }
    private var host: GlassHostLayout? = null
    private var settings: GlassConfig? = null
    private var dark = false
    private var density = 0f
    private var tint = 0
    private var x = 0f
    private var y = 0f
    private var effectDirty = true
    private val input = AmapSearchInput(container)
    private var panel: GlasmioPanel? = null
    private var face: GlasmioFace? = null
    private var inputDirty = true
    private var revision = 0L
    private var failed = false
    var radius = 0f
        private set
    var blurPx = 0f
        private set

    fun bindSources(header: ViewGroup, widgets: View?) {
        if (input.sync(header, widgets)) inputDirty = true
    }

    fun configure(config: GlassConfig, bar: GlassHostLayout?, resume: Boolean) {
        val resources = owner.resources
        val night = bar?.isDarkGlass() ?: when (config.themeMode) {
            GlassConfig.THEME_DARK -> true
            GlassConfig.THEME_LIGHT -> false
            else -> config.systemDark ||
                resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        val base = bar?.surfaceContainerColor(night) ?: config.surfaceTintColor(night)
        val active = config.activeGlasmioFace
        if (active != null && settings?.activeGlasmioFace != active) XhsGlassFace.commit(active)
        val next = if (active != null) XhsGlassFace.face ?: active else null
        val color = when {
            config.solidBarEnabled -> if (night) Color.rgb(32, 32, 32) else Color.WHITE
            next != null -> (base and 0xffffff) or
                (((100f - next.transparency) * 2.55f).toInt().coerceIn(0, 255) shl 24)
            else -> base
        }
        val scale = resources.displayMetrics.density
        val w = owner.width.toFloat()
        val h = owner.height.toFloat()
        val r = minOf(w, h) * config.cornerRadiusPercent.coerceIn(0f, 50f) / 100f
        val geometry = rect.width() != w || rect.height() != h || r != radius || density != scale ||
            settings?.glassmioEnabled != config.glassmioEnabled || settings?.cornerSmoothing != config.cornerSmoothing
        val same = !resume && !geometry && settings === config && host === bar && night == dark &&
            x == owner.x && y == owner.y && tint == color && face == next
        if (same && !inputDirty) return
        val moved = geometry || x != owner.x || y != owner.y
        if (geometry) {
            rect.set(0f, 0f, w, h)
            radius = r
            if (config.glassmioEnabled) shape.setGlasmioContour(rect, r)
            else shape.setBottomBarSquircle(rect, r, config.cornerSmoothing)
        }
        x = owner.x
        y = owner.y
        host = bar
        dark = night
        density = scale
        tint = color
        settings = config
        face = next
        blurPx = if (config.solidBarEnabled) 0f else scale * (next?.blurRadius ?: config.blurRadius)
        if (!same) {
            effectDirty = true
            ambient.setShadowLayer(scale * 6f, 0f, 0f, if (night) 0x32ffffff else 0x38000000)
        }
        if (next != null && container.isHardwareAccelerated && !failed) {
            PostureGlass.track(container, false)
            runCatching {
                val first = panel == null
                val glass = panel ?: GlasmioPanel(container, dark, drawScene = { c ->
                    // The uncovered part of this texture must remain translucent.
                    // Glasmio's ordinary opaque page background would hide the map.
                    c.drawColor(tint)
                    input.draw(c)
                }).also { panel = it }
                glass.setTheme(dark)
                if (first || moved) glass.button(RectF(x, y, x + w, y + h),
                    contour = ContinuousRoundedRectangle(with(Density(scale)) { r.toDp() }))
                glass.sceneReady(true, ++revision, true)
            }.onFailure { failPanel(it) }
        } else if (panel != null) {
            panel?.dispose()
            panel = null
        }
        inputDirty = false
        invalidateSelf()
    }

    private fun failPanel(error: Throwable) {
        Log.w(AmapHomeSearch.TAG, "Glasmio search material unavailable", error)
        failed = true
        panel?.dispose()
        panel = null
    }

    override fun draw(canvas: Canvas) {
        val config = settings ?: return
        if (rect.isEmpty) return
        val glass = panel
        if (canvas.isHardwareAccelerated && glass != null) {
            val checkpoint = canvas.save()
            try {
                glass.drawMaterial(canvas)
                return
            } catch (error: Throwable) {
                failPanel(error)
            } finally {
                canvas.restoreToCount(checkpoint)
            }
        }
        val save = canvas.save()
        try {
            canvas.translate(x, y)
            val liquid = face == null && config.liquidGlassEnabled && !config.solidBarEnabled
            val motion = liquid && config.postureEffectsEnabled && container.hasWindowFocus()
            PostureGlass.track(container, motion)
            if (canvas.isHardwareAccelerated) {
                val shadow = canvas.save()
                canvas.clipOutPath(shape)
                PostureGlass.shadow(canvas, container, rect, 10f * density) {
                    canvas.drawPath(shape, ambient)
                }
                canvas.restoreToCount(shadow)
            }
            canvas.clipPath(shape)
            if (canvas.isHardwareAccelerated && face == null && (liquid || blurPx > 0f)) {
                drawBackdrop(canvas, config, liquid, motion)
            }
            paint.color = tint
            canvas.drawRect(rect, paint)
            if (config.outlineEnabled) {
                val bar = host
                if (bar != null && !config.glassmioEnabled && liquid) {
                    bar.drawAccessoryPanelHighlight(canvas, rect, radius, shape)
                } else {
                    edge.draw(canvas, shape, density, dark,
                        GlassEdgeHighlight.panelLightAlpha(dark, if (dark) config.darkBarHighlightStrength else 1f),
                        parentClips = true)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    // Classic material also filters an explicit local input. A window backdrop
    // filter cannot be replayed safely inside a moving, partially invalidated lens.
    private fun drawBackdrop(canvas: Canvas, config: GlassConfig, liquid: Boolean, motion: Boolean) {
        val w = rect.width()
        val h = rect.height()
        if (effectDirty || !node.hasDisplayList()) {
            node.setPosition(0, 0, w.toInt(), h.toInt())
            if (liquid) {
                lens.setFloatUniform("size", w, h)
                lens.setFloatUniform("safeSampleBounds", .5f, .5f, w - .5f, h - .5f)
                lens.setFloatUniform("cornerRadii", radius, radius, radius, radius)
                lens.setFloatUniform("refractionHeight", BottomBarRefraction.depthPx(24f * density, h, density))
                lens.setFloatUniform("refractionAmount", -24f * density * PostureGlass.REFRACTION_SCALE * config.refractionScale)
                lens.setFloatUniform("refractionReduction", 1f - config.refractionScale)
            }
        }
        if (liquid) PostureGlass.sync(lens, container, motion, config.liquidViscosity,
            config.flowHorizontalStrength, config.flowVerticalStrength)
        val changed = liquid && PostureGlass.effectChanged(lens)
        if (effectDirty || changed) {
            val blur = NativeBackdropBlur.effect(blurPx)
            val effect = if (liquid) RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(lens, "content"), blur) else blur
            node.setRenderEffect(effect)
            effectDirty = false
        }
        val recording = node.beginRecording()
        try {
            recording.translate(-x, -y)
            input.draw(recording)
        } finally { node.endRecording() }
        canvas.drawRenderNode(node)
    }

    fun pause() = PostureGlass.track(container, false)
    fun release() {
        settings = null
        host = null
        panel?.dispose()
        panel = null
        face = null
        input.clear()
        inputDirty = true
        node.discardDisplayList()
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT

}

*/

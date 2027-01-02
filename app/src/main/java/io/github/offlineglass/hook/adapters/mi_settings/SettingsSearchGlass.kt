@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.mi_settings

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.NativeGlassCompletion
import io.github.neoruaa.glasmio.glass.NavigationMaterialRecipe
import io.github.neoruaa.glasmio.glass.nativeNavigationGlassFilter
import io.github.neoruaa.glasmio.glass.navigationGlassGeometryProfile
import io.github.neoruaa.glasmio.glass.navigationNativeShadowProfile
import io.github.neoruaa.glasmio.glass.render.BackdropEffectScopeImpl
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * MIUIX already owns the editor, keyboard, text and accessibility. Submit the
 * same Glasmio navigation recipe to HWUI for both states of the toolbar. No
 * second TextField, Compose window, or switch of materials when the IME opens.
 */
internal class SettingsSearchGlass(private val density: Float) {
    private val scope: BackdropEffectScopeImpl = object : BackdropEffectScopeImpl() {
        override val shape get() = CircleShape
        override val supportsNativeGlassHardwareLinearSampling get() = true
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val field = Plate()
    private var cancel: Plate? = null
    private var night: Boolean? = null
    private var searchColor = 0
    private var cancelColor = 0

    private inline fun RenderNode.record(draw: (Canvas) -> Unit) {
        val canvas = beginRecording()
        try { draw(canvas) } finally { endRecording() }
    }

    private inner class Plate {
        val input = RenderNode("Settings search source")
        val output = RenderNode("Settings search material")
        val levels = ArrayList<RenderNode>()
        var originX = 0f
        var originY = 0f
        var scale = 1f
        var padding = 0f
        var width = 0
        var height = 0
        var dark = false
        var face: GlasmioFace? = null
        var source: RenderNode? = null
        var lastX = Float.NaN
        var lastY = Float.NaN

        // The spring changes width every frame. Retain the same nodes and
        // runtime programs. A texture barrier is required between adjacent mips.
        private fun pass(index: Int, previous: RenderNode, support: IntSize, effect: RenderEffect): RenderNode {
            val tile = levels.getOrNull(index) ?: RenderNode("Settings search mip").also { levels.add(it) }
            tile.setPosition(0, 0, support.width, support.height)
            tile.setUseCompositingLayer(true, null)
            tile.setRenderEffect(effect)
            tile.record { it.drawRenderNode(previous) }
            return tile
        }

        private fun configure(w: Int, h: Int, night: Boolean) {
            val extent = h / density
            val geometry = navigationGlassGeometryProfile(extent)
            scale = geometry.captureScale
            val finish = NativeGlassCompletion(NavigationMaterialRecipe.resolve(night, null), night, 0f,
                shadow = navigationNativeShadowProfile(extent, null), outputSize = Size(w.toFloat(), h.toFloat()),
                outputDensity = density, textureScale = scale, highlightAlpha = 1f)
            scope.density = density * scale
            scope.size = Size(w * scale, h * scale)
            scope.nativeGlassHardwareRendering = true
            scope.apply(effects = {
                nativeNavigationGlassFilter(geometry, night, geometry.blurRadius * scope.density,
                    refractionEnabled = true, clear = false, useAtlas = true, completion = finish)
            })
            check(scope.nativeMaterialCompleted && scope.materializedOpticalStage == null)
            val texture = checkNotNull(scope.effectTextureSize)
            val result = checkNotNull(scope.materialOutputSize)
            originX = scope.materialOutputOrigin.x
            originY = scope.materialOutputOrigin.y
            padding = scope.padding
            val atlas = scope.materializedMipAtlas
            val base = atlas?.baseSize ?: IntSize(ceil(w * scale + 2 * padding).toInt(),
                ceil(h * scale + 2 * padding).toInt())
            input.setPosition(0, 0, base.width, base.height)
            input.setUseCompositingLayer(true, null)
            input.setRenderEffect(atlas?.textureSource)
            var previous = input
            var count = 0
            if (atlas != null) {
                check(atlas.rects.size == atlas.textureStages.size + 1)
                // HWUI clips shader inputs to the recording's extent. Match
                // Glasmio recordPyramid: each pass reads the entire previous
                // level. Crop to rects[i + 1] only when packing the output.
                for (i in atlas.textureStages.indices)
                    previous = pass(count++, previous, atlas.rects[i].size, atlas.textureStages[i])
            } else {
                for (effect in scope.materializedInputEffects)
                    previous = pass(count++, previous, texture, effect.asAndroidRenderEffect())
            }
            while (levels.size > count) levels.removeAt(levels.lastIndex).discardDisplayList()
            output.setPosition(0, 0, maxOf(result.width, texture.width), maxOf(result.height, texture.height))
            output.setRenderEffect(checkNotNull(scope.renderEffect).asAndroidRenderEffect())
            output.record { c ->
                if (atlas == null) c.drawRenderNode(previous) else {
                    c.drawRenderNode(input)
                    for (i in levels.indices) {
                        val rect = atlas.rects[i + 1]
                        val save = c.save()
                        c.translate(rect.left.toFloat(), rect.top.toFloat())
                        c.clipRect(0, 0, rect.width, rect.height)
                        c.drawRenderNode(levels[i])
                        c.restoreToCount(save)
                    }
                }
            }
            width = w
            height = h
            dark = night
            face = XhsGlassFace.face
            source = null
        }

        fun bind(w: Int, h: Int, night: Boolean, scene: RenderNode, x: Float, y: Float) {
            if (width != w || height != h || dark != night || face != XhsGlassFace.face ||
                !output.hasDisplayList()) configure(w, h, night)
            if (source === scene && lastX == x && lastY == y && input.hasDisplayList()) return
            input.record { c ->
                c.drawColor(if (night) 0xff17171a.toInt() else Color.WHITE)
                c.translate(padding, padding)
                c.scale(scale, scale)
                c.translate(x, y)
                c.drawRenderNode(scene)
            }
            source = scene
            lastX = x
            lastY = y
        }

        fun draw(canvas: Canvas, left: Float, top: Float, alpha: Float) {
            val save = canvas.save()
            canvas.translate(left - originX, top - originY)
            output.alpha = alpha
            canvas.drawRenderNode(output)
            canvas.restoreToCount(save)
        }

        fun release() {
            output.discardDisplayList()
            for (level in levels) level.discardDisplayList()
            input.discardDisplayList()
            source = null
        }
    }

    fun draw(canvas: Canvas, box: RectF, scene: RenderNode, dx: Float, dy: Float,
             dark: Boolean, progress: Float, rtl: Boolean) {
        if (night != dark) {
            val colors = defaultGlassColors(dark)
            searchColor = colors.secondaryContent.toArgb()
            cancelColor = colors.content.toArgb()
            night = dark
        }
        val h = box.height().roundToInt()
        val reveal = SettingsCardLayout.cancelReveal(progress)
        val tail = (h * reveal).roundToInt()
        val w = SettingsCardLayout.fieldWidth(box.width().roundToInt(), h, density, reveal)
        val x = if (rtl) box.right - w else box.left
        val cx = if (rtl) box.left + tail / 2f else box.right - tail / 2f
        val cy = box.centerY()
        val left = cx - h / 2f
        field.bind(w, h, dark, scene, dx - x, dy - box.top)
        val button = if (tail > 0) cancel ?: Plate().also { cancel = it } else null
        button?.bind(h, h, dark, scene, dx - left, dy - box.top)
        field.draw(canvas, x, box.top, 1f)
        val icon = if (rtl) x + w - 20f * density else x + 20f * density
        ink.color = searchColor
        ink.strokeWidth = 1.65f * density
        canvas.drawCircle(icon - 1.5f * density, cy - 1.5f * density, 5f * density, ink)
        canvas.drawLine(icon + 2.1f * density, cy + 2.1f * density, icon + 6.4f * density, cy + 6.4f * density, ink)
        if (button != null) {
            val mark = canvas.save()
            val factor = .85f + .15f * reveal
            canvas.scale(factor, factor, cx, cy)
            button.draw(canvas, left, box.top, reveal)
            ink.color = cancelColor
            ink.alpha = (ink.alpha * reveal).roundToInt()
            ink.strokeWidth = 2f * density
            val r = 6.4f * density
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, ink)
            canvas.drawLine(cx + r, cy - r, cx - r, cy + r, ink)
            canvas.restoreToCount(mark)
        }
    }

    fun close() { field.release(); cancel?.release() }
}

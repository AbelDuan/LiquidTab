@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.doubao

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.IntSize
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

/** Native chat owns layout, clicks and text. Reuse Glasmio's actual navigation
 * filter and completion without booting a Compose window for each control row.
 * The scope caches shader programs, not pixels. All mutation is on the UI thread. */
internal class DoubaoOptics(private val density: Float) {
    private class Scope : BackdropEffectScopeImpl() {
        override var shape: Shape = CircleShape
        override val supportsNativeGlassHardwareLinearSampling get() = true
    }
    private val scope by lazy(LazyThreadSafetyMode.NONE) { Scope() }
    private var unavailable = false
    private var reported = false

    internal class Plate {
        var width = 0
        var height = 0
        var dark = false
        var face: GlasmioFace? = null
        var dx = Float.NaN
        var dy = Float.NaN
        var scale = 1f
        var pad = 0f
        var originX = 0f
        var originY = 0f
        var sourceReady = false
        val input = RenderNode("Doubao source")
        val output = RenderNode("Doubao glass")
        val levels = ArrayList<RenderNode>()

        fun release() {
            output.discardDisplayList()
            for (level in levels) level.discardDisplayList()
            levels.clear()
            input.discardDisplayList()
            width = 0
            dx = Float.NaN
        }
    }

    private inline fun record(node: RenderNode, block: (Canvas) -> Unit) {
        val canvas = node.beginRecording()
        try { block(canvas) } finally { node.endRecording() }
    }

    private fun Plate.pass(previous: RenderNode, size: IntSize, effect: RenderEffect): RenderNode {
        val node = RenderNode("Doubao mip")
        levels.add(node)
        node.setPosition(0, 0, size.width, size.height)
        node.setRenderEffect(effect)
        record(node) { it.drawRenderNode(previous) }
        return node
    }

    private fun Plate.configure(w: Int, h: Int, night: Boolean, contour: Shape?) {
        release()
        val extent = minOf(w, h) / density
        val geometry = navigationGlassGeometryProfile(extent)
        val recipe = NavigationMaterialRecipe.resolve(night, null)
        scale = geometry.captureScale
        val pixels = Size(w.toFloat(), h.toFloat())
        val completion = NativeGlassCompletion(recipe, night, 0f,
            shadow = navigationNativeShadowProfile(extent, null), outputSize = pixels,
            outputDensity = density, textureScale = scale, highlightAlpha = 1f)
        scope.shape = contour ?: CircleShape
        val s: BackdropEffectScopeImpl = scope
        s.density = density * scale
        s.size = Size(w * scale, h * scale)
        s.nativeGlassHardwareRendering = true
        s.apply(effects = {
            nativeNavigationGlassFilter(geometry, night, geometry.blurRadius * s.density,
                refractionEnabled = true, clear = false, useAtlas = true, completion = completion)
        })
        check(s.nativeMaterialCompleted && s.materializedOpticalStage == null)
        val effect = checkNotNull(s.renderEffect).asAndroidRenderEffect()
        val texture = checkNotNull(s.effectTextureSize)
        val result = checkNotNull(s.materialOutputSize)
        originX = s.materialOutputOrigin.x
        originY = s.materialOutputOrigin.y
        pad = s.padding
        val atlas = s.materializedMipAtlas
        val base = atlas?.baseSize ?: IntSize(ceil(w * scale + 2 * pad).toInt(), ceil(h * scale + 2 * pad).toInt())
        input.setPosition(0, 0, base.width, base.height)
        input.setRenderEffect(atlas?.textureSource)
        input.setUseCompositingLayer(true, null)

        // Keep a real texture barrier per native mip. Tile i samples the entire
        // preceding mip, but only its own output rectangle goes into the atlas.
        var previous = input
        if (atlas != null) {
            check(atlas.rects.size == atlas.textureStages.size + 1)
            atlas.textureStages.forEachIndexed { index, filter ->
                previous = pass(previous, atlas.rects[index].size, filter)
            }
        } else {
            for (filter in s.materializedInputEffects)
                previous = pass(previous, texture, filter.asAndroidRenderEffect())
        }
        output.setPosition(0, 0, maxOf(result.width, texture.width), maxOf(result.height, texture.height))
        output.setRenderEffect(effect)
        record(output) { canvas ->
            if (atlas == null) canvas.drawRenderNode(previous)
            else {
                canvas.drawRenderNode(input)
                levels.forEachIndexed { index, tile ->
                    val rect = atlas.rects[index + 1]
                    val mark = canvas.save()
                    canvas.translate(rect.left.toFloat(), rect.top.toFloat())
                    canvas.clipRect(0, 0, rect.width, rect.height)
                    canvas.drawRenderNode(tile)
                    canvas.restoreToCount(mark)
                }
            }
        }
        width = w
        height = h
        dark = night
        face = XhsGlassFace.face
    }

    fun draw(canvas: Canvas, plates: Array<Plate?>, boxes: Array<RectF>, contour: Shape?,
             scene: RenderNode, x: Float, y: Float, dark: Boolean): Boolean {
        if (unavailable) return false
        val start = if (!reported) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        try {
            val ready = scene.hasDisplayList()
            for (i in boxes.indices) {
                val rect = boxes[i]
                if (rect.isEmpty) continue
                val plate = plates[i] ?: Plate().also { plates[i] = it }
                val w = rect.width().roundToInt().coerceAtLeast(1)
                val h = rect.height().roundToInt().coerceAtLeast(1)
                if (plate.width != w || plate.height != h || plate.dark != dark ||
                    plate.face != XhsGlassFace.face || !plate.output.hasDisplayList())
                    plate.configure(w, h, dark, contour)
                val dx = x - rect.left
                val dy = y - rect.top
                if (plate.dx != dx || plate.dy != dy || plate.sourceReady != ready || !plate.input.hasDisplayList()) {
                    record(plate.input) { c ->
                        c.drawColor(if (dark) 0xff17171a.toInt() else Color.WHITE)
                        if (ready) {
                            c.translate(plate.pad, plate.pad)
                            c.scale(plate.scale, plate.scale)
                            c.translate(dx, dy)
                            c.drawRenderNode(scene)
                        }
                    }
                    plate.dx = dx
                    plate.dy = dy
                    plate.sourceReady = ready
                }
            }
        } catch (e: Exception) {
            unavailable = true
            android.util.Log.w("LiquidTabDoubao", "Native filter unavailable, using Glasmio host", e)
            return false
        }
        if (!reported) {
            reported = true
            android.util.Log.i("LiquidTabDoubao", "First native glass setup us=" +
                (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1000)
        }
        for (i in boxes.indices) {
            val rect = boxes[i]
            if (rect.isEmpty) continue
            val plate = plates[i] ?: continue
            val mark = canvas.save()
            canvas.translate(rect.left - plate.originX, rect.top - plate.originY)
            canvas.drawRenderNode(plate.output)
            canvas.restoreToCount(mark)
        }
        return true
    }
}

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.systemui

import android.graphics.*
import android.widget.ImageView
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Size
import io.github.neoruaa.glasmio.glass.render.BackdropEffectScopeImpl
import io.github.neoruaa.glasmio.glass.render.effects.lens
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.LockScreenMaterial
import io.github.offlineglass.config.LockShortcut
import io.github.offlineglass.rendering.KYANT_LENS_SHADER
import io.github.offlineglass.rendering.PostureGlass
import kotlin.math.roundToInt

/** Keep the icon buttons on the small circular GlassSurface recipe. */
private class LockScreenLens {
    private val scope: BackdropEffectScopeImpl = object : BackdropEffectScopeImpl() {
        override val shape get() = CircleShape
    }

    fun effect(width: Int, height: Int, scale: Float, inset: Int, strength: Float): RenderEffect = with(scope) {
        size = Size(width.toFloat(), height.toFloat())
        density = scale
        padding = inset.toFloat()
        renderEffect = null
        lens(minOf(7f * scale, size.minDimension * .5f), 9f * scale * strength,
            depthEffect = true, chromaticAberration = true)
        // The common frame owns blur, and the circular pass owns the rim.
        checkNotNull(renderEffect).asAndroidRenderEffect()
    }
}

/** Both optical materials reuse the same keyguard frame and circular clip.
 * No Compose window, replacement drawable, or second touch target in SystemUI. */
internal class LockShortcutGlass {
    private val node = RenderNode("LiquidTab-LockShortcut")
    private val location = IntArray(2)
    private val clip = Path()
    private val light = SystemUiGlasmioLight()
    // Archived legacy shortcut rim:
    // private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var legacyTint: Paint? = null
    private var legacyLens: RuntimeShader? = null
    private var diameter = 0
    private var density = 0f
    private var refractionPercent = -1
    private var x = Int.MIN_VALUE
    private var y = Int.MIN_VALUE
    private var version = -1L
    private var input: RenderNode? = null

    private fun prepare(px: Int, scale: Float, legacy: Boolean, percent: Int) {
        val strength = LockShortcut.refractionScale(percent)
        val inset = when {
            strength == 0f -> 0
            legacy -> (14f * scale * maxOf(1f, strength)).roundToInt()
            else -> kotlin.math.ceil(.5333333333333333f * scale + 1f).toInt()
        }
        val radius = px * .5f
        if (strength == 0f) {
            // Keep the shared blurred frame, tint and rim, without running either lens.
            legacyLens = null
            node.setRenderEffect(null)
        } else if (legacy) {
            legacyLens = (legacyLens ?: PostureGlass.shader(KYANT_LENS_SHADER)).apply {
                setFloatUniform("size", px.toFloat(), px.toFloat())
                setFloatUniform("offset", -inset.toFloat(), -inset.toFloat())
                setFloatUniform("cornerRadii", radius, radius, radius, radius)
                setFloatUniform("refractionHeight", 9f * scale)
                setFloatUniform("refractionAmount", -14f * scale * strength)
                setFloatUniform("depthEffect", 0f)
            }
        } else {
            legacyLens = null
            legacyTint = null
            val lens = LockScreenLens()
            node.setRenderEffect(lens.effect(px, px, scale, inset, strength))
        }
        node.setPosition(-inset, -inset, px + inset, px + inset)
        clip.rewind()
        clip.addCircle(radius, radius, radius, Path.Direction.CW)
        /* Archived legacy shortcut gradient.
        rim.strokeWidth = maxOf(1f, scale * .55f)
        rim.shader = LinearGradient(0f, 0f, radius, px.toFloat(),
            intArrayOf(0xafffffff.toInt(), 0x22ffffff, 0x15000000, 0x70ffffff),
            null, Shader.TileMode.CLAMP)
        */
        diameter = px
        density = scale
        refractionPercent = percent
        input = null
    }

    fun draw(view: ImageView, canvas: Canvas, frame: SystemUiScene.Frame, config: GlassConfig) {
        val settings = config.lockShortcut
        if (!config.usesLockShortcutGlass) return
        val legacy = config.lockMaterial == LockScreenMaterial.LEGACY
        val scale = view.resources.displayMetrics.density
        val px = minOf((settings.diameterDp * scale).roundToInt(), view.width, view.height)
        if (px < 2) return
        val tint = view.imageTintList
        val night = tint == null || Color.luminance(tint.getColorForState(view.drawableState, tint.defaultColor)) > .5f
        // MIUI updates the icon tint during the wake animation. Lighting and
        // tint follow that change, but the lens geometry is identical.
        val useLegacyLens = legacy && settings.refractionPercent > 0
        val changed = diameter != px || density != scale || refractionPercent != settings.refractionPercent ||
            useLegacyLens != (legacyLens != null)
        if (changed) {
            if (!useLegacyLens && legacyLens != null) PostureGlass.track(view, false)
            prepare(px, scale, legacy, settings.refractionPercent)
        }
        legacyLens?.let { shader ->
            PostureGlass.sync(shader, view, SystemUiWake.ready && config.postureEffectsEnabled,
                config.liquidViscosity, config.flowHorizontalStrength, config.flowVerticalStrength)
            if (PostureGlass.effectChanged(shader) || changed) {
                node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
            }
        }
        val dx = (view.width - px) * .5f
        val dy = (view.height - px) * .5f
        view.getLocationOnScreen(location)
        frame.ensureRecorded()
        if (input !== frame.node || version != frame.version || x != location[0] || y != location[1] || !node.hasDisplayList()) {
            val recording = node.beginRecording()
            try {
                recording.translate(-location[0] - dx - node.left, -location[1] - dy - node.top)
                recording.scale(1f / frame.scale, 1f / frame.scale)
                recording.drawRenderNode(frame.node)
            } finally { node.endRecording() }
            input = frame.node
            version = frame.version
            x = location[0]
            y = location[1]
        }
        val save = canvas.save()
        try {
            canvas.translate(dx, dy)
            canvas.clipPath(clip)
            canvas.drawRenderNode(node)
            val r = px * .5f
            if (legacy) {
                val fill = legacyTint ?: Paint(Paint.ANTI_ALIAS_FLAG).also { legacyTint = it }
                fill.color = if (night) 0x40000000 else 0x66ffffff
                canvas.drawCircle(r, r, r, fill)
                // canvas.drawCircle(r, r, r - rim.strokeWidth * .5f, rim)
            }
            if (!legacy || config.outlineEnabled)
                light.draw(canvas, clip, px, px, r, r, 0f, true, scale, night, config.systemUiLightGain(), hairline = 1f)
        } finally { canvas.restoreToCount(save) }
    }

    fun pause(view: ImageView) {
        if (legacyLens != null) PostureGlass.track(view, false)
    }

    fun release(view: ImageView) {
        pause(view)
        node.setRenderEffect(null)
        node.discardDisplayList()
        diameter = 0
        legacyLens = null
        legacyTint = null
        input = null
    }
}

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.wechat

import android.graphics.*
import android.util.Log
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import io.github.offlineglass.hook.adapters.setGlasmioContour
import io.github.neoruaa.glasmio.glass.render.highlight.NativeCasdfHighlightMaskFunctions
import io.github.neoruaa.glasmio.glass.render.highlight.NativeGlassEdgeFunctions
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.NavigationMaterialRecipe
import io.github.neoruaa.glasmio.glass.NavigationMaterialShaderFunctions
import io.github.neoruaa.glasmio.glass.navigationGlassGeometryProfile
import io.github.neoruaa.glasmio.glass.regularGlassDiffusionFillWeights
import io.github.neoruaa.glasmio.glass.render.optics.NativeGlassRefractionFunctions
import io.github.neoruaa.glasmio.glass.render.optics.NativeGlassSdfFunctions
import io.github.offlineglass.rendering.FlowingLiquid
import io.github.offlineglass.rendering.LiquidMotion
import io.github.offlineglass.rendering.GlassButtonPressFeedback
import io.github.offlineglass.rendering.PostureGlass

/** The controls draw highlights and tint only. No retained copy of the feed. */
internal class WeChatTimelineLens(context: Context) : View(context), AdapterOwnedOverlay {
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val edge by lazy {
        runCatching { RuntimeShader(GLASMIO_EDGE) }.onFailure {
            Log.w("LiquidTabWeChat", "Subscription highlight unavailable", it)
        }.getOrNull()
    }
    private val feedback = GlassButtonPressFeedback(this)
    private val bounds = RectF()
    private val shape = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var localFillBottom = 0f
    var night = false
        private set

    fun setOpticalFace(active: Boolean, gapBottom: Int) {
        val bottom = if (active && config?.liquidGlassEnabled == true)
            (bounds.centerY() + (gapBottom - top - bounds.centerY()) / scaleY).coerceIn(bounds.top, bounds.bottom)
        else bounds.bottom
        if (localFillBottom == bottom) return
        localFillBottom = bottom
        invalidate()
    }
    private var config: GlassConfig? = null
    private val density get() = resources.displayMetrics.density

    fun update(settings: GlassConfig, box: Rect, night: Boolean) {
        this.night = night
        val pad = halo(density)
        layoutParams = FrameLayout.LayoutParams(box.width() + 2 * pad, box.height() + 2 * pad).apply {
            leftMargin = box.left - pad
            topMargin = box.top - pad
            gravity = android.view.Gravity.LEFT or android.view.Gravity.TOP
        }
        bounds.set(box)
        bounds.offsetTo(pad.toFloat(), pad.toFloat())
        localFillBottom = bounds.bottom
        shape.setGlasmioContour(bounds, bounds.height() / 2f)
        applyMaterial(settings)
    }

    fun applyMaterial(settings: GlassConfig) {
        config = settings
        val gain = 2f * settings.darkBarHighlightStrength * (1f - settings.highlightTransparency)
        light.shader = if (settings.outlineEnabled && gain > 0f) edge?.apply {
            setFloatUniform("center", bounds.centerX(), bounds.centerY())
            setFloatUniform("extent", bounds.width() / 2f, bounds.height() / 2f)
            setFloatUniform("light", density, if (night) 1f else 0f, gain)
        } else null
        light.strokeWidth = 2f * (8f * density + 1f)
        val base = settings.surfaceTintColor(night)
        val alpha = when {
            settings.solidBarEnabled -> 255
            settings.liquidGlassEnabled -> ((100f - settings.glasmioTransparency) * 2.55f).toInt()
            else -> Color.alpha(base)
        }
        paint.color = (base and 0xffffff) or (alpha.coerceIn(0,255) shl 24)
        shadow.setShadowLayer(6f * density, 0f, 0f, if (night) 0x32ffffff else 0x38000000)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val settings = config ?: return
        if (bounds.isEmpty) return
        val liquid = settings.liquidGlassEnabled && !settings.solidBarEnabled
        val motion = liquid && settings.postureEffectsEnabled
        PostureGlass.track(this, motion)
        val outside = canvas.save()
        canvas.clipOutPath(shape)
        PostureGlass.shadow(canvas, this, bounds, bounds.left) { canvas.drawPath(shape, shadow) }
        canvas.restoreToCount(outside)
        val inside = canvas.save()
        canvas.clipPath(shape)
        // The live Glasmio face already includes its own fill.
        if (localFillBottom > bounds.top)
            canvas.drawRect(bounds.left, bounds.top, bounds.right, localFillBottom, paint)
        if (light.shader != null) canvas.drawPath(shape, light)
        feedback.drawLight(canvas, shape)
        canvas.restoreToCount(inside)
    }

    fun press(x: Float, y: Float) = feedback.press(
        (x - left - bounds.left) / bounds.width(), (y - top - bounds.top) / bounds.height())
    fun releasePress(completeTap: Boolean) = feedback.release(completeTap)

    override fun onDetachedFromWindow() {
        PostureGlass.track(this, false)
        feedback.reset()
        super.onDetachedFromWindow()
    }

    companion object {
        // Android's 6 dp shadow kernel plus its antialiased outer samples.
        fun halo(density: Float) = kotlin.math.ceil(16f * density).toInt()

        // The face is already composited. Apply only Glasmio's key/fill and
        // inset stroke as premultiplied light, once, before the press sheen.
        private const val GLASMIO_EDGE = NativeGlassSdfFunctions + NativeGlassEdgeFunctions + NativeCasdfHighlightMaskFunctions + """
            uniform float2 center;
            uniform float2 extent;
            uniform float3 light;
            half4 main(float2 xy) {
                float3 field = nativeGlassRoundedField(xy - center, extent, float2(extent.y), 0.0);
                float d = field.x;
                if (d <= -8.0 * light.x || d >= 0.71) return half4(0.0);
                float2 n = field.yz;
                float key = min(1.0, nativeCasdfHighlightCoverage(d, n, light.x, 0.0, 0.75) * 0.25 * light.z);
                float3 insetField = float3(d + 0.5333333333 * light.x, n);
                float threshold = mix(-0.27563736, 0.25881905, light.y);
                float side = min(1.0, nativeGlassStrokeKeyFill(insetField, light.x, 1.0, threshold) * 0.3 * light.z);
                return half4(half3(key), key + (1.0 - key) * side);
            }
        """
    }
}

/** One live input for both controls. Frame composition, not the UI thread,
 * supplies the article buffer. The two foregrounds never enter this filter. */
internal class WeChatTimelineOptics(private val scene: View, private val owner: View) {
    private val shader by lazy { PostureGlass.shader(PROGRAM) }
    private var installed = false
    private var failed = false
    private var lastConfig: GlassConfig? = null
    private var lastFace: GlasmioFace? = null
    private var lastNight = false
    private var lastOffset = Float.NaN
    private var lastLeft = 0f
    private var lastRight = 0f
    private var lastWidth = 0
    private var lastHeight = 0

    fun reset() {
        if (installed) scene.setRenderEffect(null)
        installed = false
        failed = false
        lastConfig = null
        lastFace = null
        PostureGlass.track(owner, false)
    }

    fun sync(settings: GlassConfig, left: Rect, right: Rect, offset: Float, crop: Int,
             leftScale: Float, rightScale: Float, night: Boolean): Boolean {
        if (failed || !settings.backdropCapture || settings.solidBarEnabled ||
            !scene.isHardwareAccelerated || scene.width <= 0 || scene.height <= crop) return false
        val liquid = settings.liquidGlassEnabled
        if (liquid && lastConfig?.glasmioFace != settings.glasmioFace) {
            XhsGlassFace.commit(settings.glasmioFace)
        }
        val face = if (liquid) XhsGlassFace.face ?: settings.glasmioFace else null
        val blur = face?.blurRadius ?: settings.blurRadius
        if (!liquid && blur <= 0f) return false
        val motion = liquid && settings.postureEffectsEnabled
        val restyle = !installed || lastConfig !== settings || lastFace != face || lastNight != night
        val moved = !installed || lastOffset != offset || lastLeft != leftScale || lastRight != rightScale ||
            lastWidth != scene.width || lastHeight != scene.height
        if (!restyle && !moved && !motion) return true
        try {
            if (restyle) {
                val d = owner.resources.displayMetrics.density
                val material = NavigationGlassMaterial.RegularSmall
                val profile = navigationGlassGeometryProfile(left.height() / d, material)
                val amount = if (liquid) d * settings.refractionScale else 0f
                shader.setFloatUniform("rays", 1f / (profile.innerHeight * d), -profile.innerAmount * amount,
                    1f / (profile.outerHeight * d), profile.outerAmount * amount)
                shader.setFloatUniform("density", d)
                shader.setFloatUniform("lensBlur", d * blur.coerceAtLeast(0f))
                // GlasmioFaceFactory already scales the recipe, roll-off and
                // diffusion weights. Do not apply the percentages a second time.
                val recipe = NavigationMaterialRecipe.resolve(night, material)
                val fill = recipe.faceFill
                val weights = regularGlassDiffusionFillWeights(recipe.darkFraction, 1f, recipe.glassDiffusion)
                val spread = if (liquid) XhsGlassFace.fillRadius(blur * d * 1.6f, d, false) else 0f
                shader.setFloatUniform("diffusion", weights.darken, weights.lighten, weights.normal, spread)
                shader.setFloatUniform("materialOpacity", if (liquid) 1f else 0f)
                shader.setFloatUniform("face", recipe.saturation, recipe.black, recipe.white, 1f)
                shader.setFloatUniform("faceFill", fill.red, fill.green, fill.blue, fill.alpha)
                shader.setFloatUniform("luminanceRollOff", recipe.luminanceRollOff)
                lastConfig = settings
                lastFace = face
                lastNight = night
            }
            if (moved) {
                fun box(name: String, b: Rect, scale: Float) = shader.setFloatUniform(name,
                    b.exactCenterX(), offset + b.exactCenterY(), b.width() * .5f * scale, b.height() * .5f * scale)
                box("leftLens", left, leftScale)
                box("rightLens", right, rightScale)
                shader.setFloatUniform("safeSampleBounds", .5f, crop + .5f, scene.width - .5f, scene.height - .5f)
                lastOffset = offset
                lastLeft = leftScale
                lastRight = rightScale
                lastWidth = scene.width
                lastHeight = scene.height
            }
            PostureGlass.sync(shader, owner, motion, settings.liquidViscosity,
                settings.flowHorizontalStrength, settings.flowVerticalStrength)
            val changed = PostureGlass.effectChanged(shader)
            if (restyle || moved || changed) {
                scene.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
                installed = true
            }
            return true
        } catch (e: Exception) {
            reset()
            failed = true
            Log.w("LiquidTabWeChat", "Subscription optics unavailable, retaining local material", e)
            return false
        }
    }

    private companion object {
        const val PROGRAM = NativeGlassSdfFunctions + NativeGlassRefractionFunctions +
            NavigationMaterialShaderFunctions + FlowingLiquid.FIELD + LiquidMotion.RIPPLE_FIELD + """
            uniform shader content;
            uniform float4 leftLens, rightLens;
            uniform float4 safeSampleBounds;
            uniform float4 rays;
            uniform float density;
            uniform float lensBlur;
            uniform float4 diffusion;
            uniform float2 tiltBias;

            half4 sampleScene(float2 p) {
                return content.eval(clamp(p, safeSampleBounds.xy, safeSampleBounds.zw));
            }

            half4 frost(float2 p, float radius) {
                half4 center = sampleScene(p);
                if (radius <= 0.0) return center;
                half4 total = center * 4.0;
                for (int i = 0; i < 12; ++i) {
                    float a = float(i) * 2.399963;
                    total += sampleScene(p + float2(cos(a), sin(a)) * radius * sqrt((float(i) + 0.5) / 6.0));
                }
                return total * 0.0625;
            }

            half4 main(float2 coord) {
                float4 box = coord.x < leftLens.x + leftLens.z ? leftLens : rightLens;
                float2 q = coord - box.xy;
                if (abs(q.y) >= box.w || abs(q.x) >= box.z) return content.eval(coord);
                float3 field = nativeGlassRoundedField(q, box.zw, float2(box.w), 0.0);
                float sd = field.x;
                if (sd >= 0.0) return content.eval(coord);
                float2 p = q / box.zw;
                float gain = flowingRippleGain(flowingRimGain(p, tiltBias, box.zw), p);
                float2 shift = flowingLiquidOffset(p, tiltBias, box.zw) + flowingReboundOffset(p, box.zw);
                float inner = nativeGlassDisplacement(sd, rays.x, rays.y * gain);
                half4 result = frost(coord + shift + field.yz * inner, lensBlur);
                // Glasmio regular glass blends the undistorted diffuse sample
                // with the inner ray before the outer rim and material face.
                if (diffusion.w > 0.0 && diffusion.x + diffusion.y + diffusion.z > 0.0) {
                    half4 haze = frost(coord, diffusion.w);
                    float3 fill = float3(haze.rgb) / max(float(haze.a), .00001);
                    float3 color = float3(result.rgb) / max(float(result.a), .00001);
                    color = diffusion.x * min(color, fill) + diffusion.y * max(color, fill)
                        + (1.0 - diffusion.x - diffusion.y) * color;
                    result.rgb = half3(mix(color, fill, diffusion.z) * float(result.a));
                }
                if (sd > -density && rays.w > 0.0) {
                    float outer = nativeGlassDisplacement(sd, rays.z, rays.w);
                    float weight = nativeGlassRefractionWeight(sd, -density, 0.0, 0.6);
                    result = mix(result, sampleScene(coord + shift + field.yz * outer), half(weight));
                }
                half4 glass = navigationNativeToWorking(endpoint_navigationMaterialFace(navigationWorkingToNative(result)));
                return mix(content.eval(coord), glass, half(clamp(-sd, 0.0, 1.0)));
            }
        """
    }
}

package io.github.offlineglass.hook.adapters.personalassistant

import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.util.Log
import android.view.View
import io.github.offlineglass.config.DESKTOP_GLASMIO_CURVE_PERCENT
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.mi_home.DESKTOP_GLASMIO_OPTICS
import io.github.offlineglass.hook.adapters.systemui.SYSTEM_UI_GLASMIO_LIGHT
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.rendering.PostureGlass
import io.github.offlineglass.rendering.setFloatUniformExact
import kotlin.math.floor

/** LiquidButton on the pinned header's live HWUI backdrop. Each button owns its shader uniforms. */
internal class AssistantHeaderOptics {
    val path = Path()
    private val rect = RectF()
    private val crop = Rect()
    private val windowBounds = Rect()
    private val buttonToWindow = Matrix()
    private val matrixValues = FloatArray(9)
    private val corners = AssistantDesktopWidgetCurve()
    private val lens by lazy(LazyThreadSafetyMode.NONE) {
        try {
            PostureGlass.shader(SOURCE)
        } catch (e: IllegalArgumentException) {
            Log.w("LiquidTabAssistant", "Header lens unavailable", e)
            null
        }
    }
    private var blur: RenderEffect? = null
    private var effect: RenderEffect? = null
    private var settings: GlassConfig? = null
    private var density = 0f
    private var dark = false

    fun prepare(view: View, config: GlassConfig, width: Int, height: Int): RenderEffect? {
        if (width <= 0 || height <= 0 || !view.isHardwareAccelerated) return null
        val shader = lens ?: return null
        val old = settings
        val scale = view.resources.displayMetrics.density
        val sizeChanged = rect.width() != width.toFloat() || rect.height() != height.toFloat()
        val scaleChanged = density != scale
        if (sizeChanged) {
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = minOf(width, height) * .5f
            corners.setPath(path, rect, r, CURVE)
            shader.setFloatUniform("size", rect.width(), rect.height())
            // A size change can precede attach or happen while the button is wholly offscreen.
            updateCrop(0, 0, width, height)
        }
        val bounds = windowBoundsInButton(view)
        val cropChanged = bounds != null && updateCrop(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val lensChanged = old?.refractionScale != config.refractionScale || scaleChanged
        if (lensChanged || sizeChanged) {
            // Glasmio's regular lens amplitude in pixels, also used by PostureGlass for motion.
            val depth = minOf(minOf(width, height) * .5f, 60f * scale)
            shader.setFloatUniform("depthPx", depth)
            shader.setFloatUniform("refractionAmount", -depth * config.refractionScale)
        }
        val blurChanged = scaleChanged || old?.blurRadius != config.blurRadius
        if (blurChanged) blur = NativeBackdropBlur.effect(config.blurRadius * scale)
        val postureChanged = old?.postureEffectsEnabled != config.postureEffectsEnabled
        if (postureChanged) shader.setFloatUniformExact("flowMotionEnabled",
            if (config.postureEffectsEnabled) 1f else 0f)

        val night = AssistantLiveGlass.isDark(view)
        val finishChanged = scaleChanged || night != dark || old?.outlineEnabled != config.outlineEnabled ||
            old?.assistantWidgetTintPercent != config.assistantWidgetTintPercent
        if (finishChanged) {
            val base = AssistantLiveGlass.widgetTint(night, config.assistantWidgetTintPercent)
            shader.setFloatUniform("finish", scale, if (night) 1f else 0f, Color.alpha(base) / 255f,
                if (config.outlineEnabled) 1f else 0f)
        }
        settings = config
        density = scale
        dark = night
        val poseChanged = updatePose(view, config)
        if (sizeChanged || cropChanged || lensChanged || blurChanged || finishChanged ||
            postureChanged || poseChanged || effect == null)
            effect = snapshot()
        return effect
    }

    fun syncVisibleCrop(view: View): RenderEffect? {
        if (settings == null) return null
        val bounds = windowBoundsInButton(view) ?: return null
        return applyCropGeometry(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    /** Coordinates in the original button, right and bottom exclusive. */
    fun applyCropGeometry(left: Int, top: Int, right: Int, bottom: Int): RenderEffect? {
        if (settings == null || !updateCrop(left, top, right, bottom)) return null
        return snapshot().also { effect = it }
    }

    private fun windowBoundsInButton(view: View): Rect? {
        if (!view.isAttachedToWindow) return null
        val window = view.rootView
        buttonToWindow.reset()
        view.transformMatrixToGlobal(buttonToWindow)
        window.transformMatrixToLocal(buttonToWindow)
        buttonToWindow.postConcat(window.matrix)
        buttonToWindow.getValues(matrixValues)
        if (!buttonToWindow.isAffine || matrixValues[Matrix.MSCALE_X] != 1f ||
            matrixValues[Matrix.MSCALE_Y] != 1f || matrixValues[Matrix.MSKEW_X] != 0f ||
            matrixValues[Matrix.MSKEW_Y] != 0f) {
            windowBounds.set(0, 0, view.width, view.height)
            return windowBounds
        }
        // Compare HWUI's integer texture origins. For example, a button at -0.375 starts
        // at texel -1 before clipping and texel 0 after clipping. Rounding its View location
        // to the nearest pixel loses that first texel and shifts the far end of the lens.
        val texelX = floor(matrixValues[Matrix.MTRANS_X]).toInt()
        val texelY = floor(matrixValues[Matrix.MTRANS_Y]).toInt()
        windowBounds.set(-texelX, -texelY, window.width - texelX, window.height - texelY)
        return windowBounds
    }

    private fun updateCrop(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        val width = rect.width().toInt()
        val height = rect.height().toInt()
        if (width <= 0 || height <= 0) return false
        // A reversal can expose the same RenderNode before another traversal. Do not
        // leave its lens clamped to the last sliver after the button has left the window.
        val visible = right > 0 && bottom > 0 && left < width && top < height && right > left && bottom > top
        val l = if (visible) maxOf(0, left) else 0
        val t = if (visible) maxOf(0, top) else 0
        val r = if (visible) minOf(width, right) else width
        val b = if (visible) minOf(height, bottom) else height
        if (crop.left == l && crop.top == t && crop.right == r && crop.bottom == b) return false
        val shader = lens ?: return false
        // HWUI rebases a partially off-window backdrop image to its first visible texel.
        // The lens contour stays button-local; the input sampler stays image-local.
        shader.setFloatUniform("offset", l.toFloat(), t.toFloat())
        shader.setFloatUniform("safeSampleBounds", .5f, .5f,
            maxOf(.501f, r - l - .5f), maxOf(.501f, b - t - .5f))
        crop.set(l, t, r, b)
        return true
    }

    /** The shared posture tracker invalidates visible controls when their optical inputs change. */
    fun syncPose(view: View): RenderEffect? {
        val config = settings ?: return null
        if (!config.postureEffectsEnabled || !PostureGlass.isTracking(view)) return null
        if (!updatePose(view, config)) return null
        return snapshot().also { effect = it }
    }

    private fun updatePose(view: View, config: GlassConfig): Boolean {
        val shader = lens ?: return false
        PostureGlass.sync(shader, view, config.postureEffectsEnabled, config.liquidViscosity,
            config.flowHorizontalStrength, config.flowVerticalStrength)
        return PostureGlass.effectChanged(shader)
    }

    private fun snapshot(): RenderEffect {
        val refraction = RenderEffect.createRuntimeShaderEffect(checkNotNull(lens), "content")
        return RenderEffect.createChainEffect(refraction, checkNotNull(blur))
    }

    fun visibilityChanged(view: View) = PostureGlass.visibilityChanged(view)

    fun release(view: View) {
        PostureGlass.track(view, false)
        settings = null
        blur = null
        effect = null
    }

    private companion object {
        const val CURVE = DESKTOP_GLASMIO_CURVE_PERCENT / 100f

        // One G2 field for both refraction and Glasmio's CASDF rim. HWUI clips the
        // completed face to the matching outline. Only the sample is crop-local.
        const val SOURCE = DESKTOP_GLASMIO_OPTICS + SYSTEM_UI_GLASMIO_LIGHT + """
            uniform shader content;
            uniform float4 safeSampleBounds;
            uniform float2 size;
            uniform float2 offset;
            uniform float depthPx;
            uniform float refractionAmount;
            uniform float4 finish; // density, night, tint opacity, outline

            half4 main(float2 coord) {
                float2 extent = size * 0.5;
                float radius = min(extent.x, extent.y);
                float3 field = desktopG2(coord + offset - extent, extent, float2(radius), $CURVE).zxy;
                float dp = finish.x;
                float ray = glasmioDisplacement(field.x / dp, 2.0 * radius / dp, false);
                float2 shift = field.yz * (ray * dp * refractionAmount / -depthPx);
                float4 scene = sampleFilteredScene(coord + postureOffset(coord) + shift);
                float4 tint = float4(float3(1.0 - finish.y), 1.0);
                float4 face = mix(scene, tint, finish.z);
                if (finish.w > 0.5) {
                    float4 rim = systemUiGlassRim(field, dp, finish.y, 1.0, 1.0);
                    face = rim + face * (1.0 - rim.a);
                }
                return half4(face);
            }
        """
    }
}

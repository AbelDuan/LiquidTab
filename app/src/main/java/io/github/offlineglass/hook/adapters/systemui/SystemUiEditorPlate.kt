package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import io.github.offlineglass.config.GlassConfig
import kotlin.math.roundToInt

/** Provided only by the plugin's editor. The manager keeps its own layer backdrop. */
internal val LocalSystemUiEditorConfig = compositionLocalOf<GlassConfig?> { null }

private class EditorPopup(host: View) {
    val material = SystemUiMaterial(host)
    var failed = false
}

/** The editor board is transparent and may be many screens tall. Read the
 * compositor directly behind this popup instead of recording the entire board
 * into a Compose layer. Text, gestures and transitions stay in Compose. */
@Composable
internal fun systemUiEditorSurface(shape: CornerBasedShape, config: GlassConfig, tint: Color,
    button: Boolean = false): Modifier {
    val fallback = tint.copy(alpha = maxOf(.9f, tint.alpha))
    if (!config.rendersShadeGlass || !SystemUiMaterial.livePopup)
        return Modifier.background(fallback, shape).clip(shape)

    val host = LocalView.current
    val popup = remember(host) { EditorPopup(host) }
    DisposableEffect(popup) { onDispose { popup.material.release() } }
    return Modifier.drawWithCache {
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        val radius = shape.topStart.toPx(size, this)
        // The popup has its own diffusion even with tile blur set to zero.
        val blur = systemUiButtonBlurPx(if (button) 2f else 12f, density)
        val fill = tint.toArgb()
        val solid = fallback.toArgb()
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            val glass = canvas.isHardwareAccelerated && !popup.failed
            val save = canvas.save()
            try {
                popup.material.drawEditorPlate(canvas, config, radius, false, glass, w, h,
                    if (glass) fill else solid, blur)
            } catch (error: Throwable) {
                popup.failed = true
                popup.material.release()
                popup.material.drawEditorPlate(canvas, config, radius, false, false, w, h, solid)
                SystemUiGlass.renderFailed(host, error)
            } finally {
                canvas.restoreToCount(save)
            }
        }
    }.clip(shape)
}

/** A local HWUI surface gives each lens its real size and window transform.
 * Compose retains all labels, state, accessibility actions and pointer input. */
@Composable
internal fun SystemUiEditorPlate(modifier: Modifier, config: GlassConfig, radius: Float, circle: Boolean,
    palette: SystemUiPanelPalette.Colors, active: Boolean = false) {
    AndroidView(factory = ::EditorPlateView, modifier = modifier,
        update = { it.bind(config, radius, circle, if (active) null else palette) })
}

private class EditorPlateView(context: Context) : View(context) {
    private val material = SystemUiMaterial(this)
    private var settings: GlassConfig? = null
    private var radius = 0f
    private var circle = false
    private var palette: SystemUiPanelPalette.Colors? = null
    private var failed = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(config: GlassConfig, radius: Float, circle: Boolean, palette: SystemUiPanelPalette.Colors?) {
        if (settings === config && this.radius == radius && this.circle == circle && this.palette === palette) return
        if (settings?.rendersShadeGlass != config.rendersShadeGlass) {
            if (!config.rendersShadeGlass) material.release()
            failed = false
        }
        settings = config
        this.radius = radius
        this.circle = circle
        this.palette = palette
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val config = settings ?: return
        // The live control uses the selected SRC_OVER token on active tiles.
        // All neutral faces use the panel palette, including media and stacks.
        val tint = if (palette == null) SystemUiButtonColors.selectedSurfaceTint ?: 0x99ffffff.toInt()
            else 0x30ffffff
        val save = canvas.save()
        try {
            material.drawEditorPlate(canvas, config, radius, circle, config.rendersShadeGlass && !failed,
                tint = tint, palette = palette)
        } catch (error: Throwable) {
            // A missing renderer must not retry at every motion tick.
            failed = true
            material.release()
            material.drawEditorPlate(canvas, config, radius, circle, false, tint = tint, palette = palette)
            SystemUiGlass.renderFailed(this, error)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate() else material.trim()
    }

    override fun onDetachedFromWindow() {
        material.release()
        SystemUiScope.forget(this)
        super.onDetachedFromWindow()
    }
}

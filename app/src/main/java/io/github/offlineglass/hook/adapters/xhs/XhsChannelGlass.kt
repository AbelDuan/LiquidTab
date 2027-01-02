@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.xhs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.glass.render.*
import io.github.neoruaa.glasmio.glass.render.backdrops.*
import io.github.neoruaa.glasmio.ui.*
import io.github.offlineglass.hook.glasmio.glasmioLensWeight
import io.github.offlineglass.hook.glasmio.liftedGlasmioLayer
import kotlin.math.roundToInt

internal data class ChannelLens(val center: Float, val width: Float, val press: Float, val restingTint: Color? = null,
    val sequence: Int? = null, val menuEdge: Float = 0f, val heightPx: Float = 0f,
    val contour: androidx.compose.ui.graphics.Shape? = null)

// TabInk remains the sole text owner. Its measured tab widths also drive the glass.
@Composable
internal fun XhsChannelGlass(scene: Backdrop, lens: State<ChannelLens>) {
    val material = rememberGlassMaterialContext()
    val appearance = LocalGlassAppearance.current
    val own = rememberLayerBackdrop()
    val combined = rememberCombinedBackdrop(scene, own)
    val shadows = rememberNavigationInnerShadows(appearance.usesBackdrop, renderScale = .5f)
    val target = lens.value
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    // Android retains pointer ownership so native text overlays, secondary
    // menus and page bindings all use the same measured tab boundaries.
    val motion = if (target.sequence == null) null else remember(scope, density, target.heightPx) {
        NavigationTabMotion(scope, true, density, target.center, target.width, target.heightPx,
            { null }, { _ -> }, { _, _ -> }, {}, { _, _ -> })
    }
    if (motion != null) {
        val last = remember(motion) { intArrayOf(target.sequence ?: 0) }
        SideEffect {
            // A fast tap may have completed between two display frames.
            val held = target.press > 0f
            if (held || last[0] != target.sequence) motion.press()
            last[0] = target.sequence ?: 0
            motion.moveTo(target.center, target.width, tracking = held)
            if (!held) motion.release()
        }
    }
    val press = motion?.pressProgressState ?: remember(lens) { derivedStateOf { lens.value.press } }
    val tint = target.restingTint
    val gate = remember(press) { liftedGlasmioLayer(press) }
    ProvideGlassMaterialContext(material) {
        Box(Modifier.fillMaxSize().layerBackdrop(own, reuseContent = true)
            .navigationGlassBackground(
                backdrop = scene, shape = { lens.value.contour ?: Capsule() }, containerColor = material.colors.container,
                navigationMaterial = appearance.usesBackdrop, innerShadows = shadows,
                isDark = material.isDark, materialContext = material,
                pressProgressState = press, layerBlock = {},
            ))
        Box(Modifier.layout { measurable, constraints ->
            val lift = if (motion != null && appearance.usesRefraction) 16.dp.toPx() * press.value else 0f
            val minLeft = lens.value.menuEdge
            val limit = if (minLeft > 0f) (constraints.maxWidth - minLeft).toInt().coerceAtLeast(1) else Int.MAX_VALUE
            val w = ((motion?.widthPx ?: lens.value.width) + lift).roundToInt().coerceIn(1, limit)
            val h = (constraints.maxHeight - 8.dp.toPx() + lift).roundToInt().coerceAtLeast(1)
            val child = measurable.measure(Constraints.fixed(w, h))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val cx = motion?.centerPx ?: lens.value.center
                val flex = motion?.scaleX ?: 1f
                val left = cx + (motion?.flexOffsetPx ?: 0f) - w / 2f
                // Also constrain spring overshoot and the widened, lifted lens.
                val x = if (minLeft > 0f) left.coerceAtLeast(minLeft + w * (flex - 1f) / 2f) else left
                child.placeWithLayer(x.roundToInt(), (constraints.maxHeight - h) / 2) {
                    scaleX = flex
                    scaleY = motion?.scaleY ?: 1f
                    clip = false
                }
            }
        }) {
            val fill = tint
            if (fill != null) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = if (appearance.usesRefraction) 1f - glasmioLensWeight(press.value) else 1f
                }.background(fill, Capsule()))
            }
            if (fill == null || appearance.usesRefraction) {
                val optics = if (fill == null) Modifier else Modifier.graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = glasmioLensWeight(press.value)
                }.then(gate)
                Box(Modifier.fillMaxSize().then(optics).drawPlainBackdrop(
                    backdrop = combined, shape = { Capsule() }, effects = {
                        nativeControlLens(style = NativeControlLensStyle.TabBarIndicator,
                            liftProgress = press.value, isDark = material.isDark)
                    },
                ))
            }
        }
    }
}

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.mi_gallery

import io.github.neoruaa.glasmio.glass.NavigationMaterialRecipe
import io.github.neoruaa.glasmio.glass.forMinimumDimension
import io.github.neoruaa.glasmio.glass.navigationGlassGeometryProfile
import io.github.neoruaa.glasmio.glass.regularGlassDiffusionFillWeights
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import androidx.compose.ui.graphics.toArgb

internal fun GlassConfig.withGalleryFace(face: GlasmioFace): GlassConfig =
    if (activeGlasmioFace == null || face == glasmioFace) this else copy(
        glasmioTransparency = face.transparency, glasmioBlurRadius = face.blurRadius,
        glasmioDiffusionFill = face.diffusionFill, glasmioBlendWeight = face.blendWeight,
        glasmioDarkRollOff = face.darkRollOff)

/** The two surfaces share one appearance. Resolve it before the adapter's
 * forceDarkMode override is consulted, including on a live theme change. */
internal fun GlassConfig.galleryAppearance(): GlassConfig {
    val dark = when (themeMode) {
        GlassConfig.THEME_LIGHT -> false
        GlassConfig.THEME_DARK -> true
        else -> systemDark
    }
    val glasmio = glassmioEnabled || (liquidGlassEnabled && !solidBarEnabled)
    return if (dark == systemDark && glasmio == glassmioEnabled) this
        else copy(systemDark = dark, glassmioEnabled = glasmio)
}

/** One cached material per host, evaluated on the main thread. GlasmioFaceFactory
 * already adjusts the library's resolve(), roll-off and fill weights. Never
 * multiply those by the sliders again. The visible faceFill, outlines, idle
 * finish and icons stay on the shared Glasmio foreground. */
internal class GalleryOptics {
    private var heightDp = Float.NaN
    private var strength = Float.NaN
    private var dark = false
    private var face: GlasmioFace? = null
    val lens = FloatArray(4)
    val response = FloatArray(8)
    var tint = 0
        private set

    fun update(config: GlassConfig, extent: Float) {
        val selected = config.activeGlasmioFace
        val scale = config.refractionScale
        if (extent == heightDp && config.systemDark == dark && face == selected && scale == strength) return
        XhsGlassFace.commit(selected)
        heightDp = extent
        strength = scale
        dark = config.systemDark
        face = selected
        if (selected == null) {
            tint = 0
            lens.fill(0f)
            response.fill(0f)
            return
        }
        val geometry = navigationGlassGeometryProfile(extent)
        // The static Glasmio path uses the two displacements, separately
        // from the legacy refractionAmount used by interior motion.
        lens[0] = geometry.innerHeight
        lens[1] = geometry.innerAmount * scale
        lens[2] = geometry.outerHeight
        lens[3] = geometry.outerAmount * scale
        val recipe = NavigationMaterialRecipe.resolve(isDark = dark, material = null).forMinimumDimension(extent)
        tint = recipe.faceFill.toArgb()
        val fill = regularGlassDiffusionFillWeights(recipe.darkFraction, 1f, recipe.glassDiffusion)
        response[0] = recipe.saturation
        response[1] = recipe.black
        response[2] = recipe.white
        response[3] = recipe.luminanceRollOff
        response[4] = fill.darken
        response[5] = fill.lighten
        response[6] = fill.normal
        response[7] = XhsGlassFace.fillRadius(selected.blurRadius * 1.6f, 1f, false)
    }
}

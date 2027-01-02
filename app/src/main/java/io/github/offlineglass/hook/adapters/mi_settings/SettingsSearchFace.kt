package io.github.offlineglass.hook.adapters.mi_settings

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import io.github.neoruaa.glasmio.core.LocalGlassDimensions
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.ui.GlasmioSearchToolbar

/** The Glasmio scene draws only chrome. Its offscreen editor never takes focus
 * or receives queries. MIUIX keeps the actual text, cursor and clear button. */
internal class SettingsSearchFace {
    var left by mutableIntStateOf(0)
    var top by mutableIntStateOf(0)
    var width by mutableIntStateOf(0)
    var height by mutableIntStateOf(0)
    var progress by mutableFloatStateOf(0f)

    @Composable fun Content(scene: Backdrop) {
        val density = LocalDensity.current
        val h = with(density) { height.toDp() }
        val base = LocalGlassDimensions.current
        val size = remember(h, base) { base.copy(iconButtonSize = h) }
        CompositionLocalProvider(LocalGlassDimensions provides size, LocalGlassBackdrop provides scene) {
            GlasmioSearchToolbar(
                query = remember { TextFieldValue() }, placeholder = "", cancelLabel = "",
                onQueryChange = {}, onSearch = {}, onCancel = {}, autoFocus = false,
                enabled = false, morphProgress = progress,
                modifier = Modifier.offset { IntOffset(left, top) }
                    .requiredSize(with(density) { width.toDp() }, h),
            )
        }
    }
}

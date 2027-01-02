package io.github.offlineglass.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.systemui.formatSystemUiButtonBlurPx
import io.github.offlineglass.hook.adapters.systemui.rememberSystemUiNativeBlurMaximum
import io.github.offlineglass.hook.adapters.systemui.systemUiBlurFractionAtRadius
import io.github.offlineglass.hook.adapters.systemui.volumeBlurMaximum

@Composable
internal fun SystemUiVolumePage(config: GlassConfig, padding: PaddingValues, miuix: Boolean, save: (GlassConfig) -> Unit) {
    val maximum = volumeBlurMaximum(rememberSystemUiNativeBlurMaximum())
    val current by rememberUpdatedState(config)
    val commit = { px: Float ->
        save(current.copy(systemUiVolumeBlurFraction = systemUiBlurFractionAtRadius(px, maximum)))
    }
    val value = maximum * config.systemUiVolumeBlurFraction
    val range = 0f..maximum.toFloat()
    val card = Modifier.padding(padding).padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth()
    if (miuix) ManagerStyleCard(card, allowTilt = false) {
        MiuixEffectSlider("背景模糊半径", value, range, inCard = true,
            valueFormatter = ::formatSystemUiButtonBlurPx, onChange = commit)
    } else ManagerMaterialCard(card) {
        Column(Modifier.padding(16.dp)) {
            MaterialEffectSlider("背景模糊半径", value, range,
                valueFormatter = ::formatSystemUiButtonBlurPx, onChange = commit)
        }
    }
}

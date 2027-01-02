package io.github.offlineglass.hook.adapters.pdd

import kotlin.math.roundToInt

// Screen coordinates include the translation applied by the previous pass.
// Remove our integer displacement before measuring overlap again during a fold.
internal fun topActionTranslation(base: Float, current: Float, bottom: Int, limit: Int): Float {
    val originalBottom = bottom - (current - base).roundToInt()
    return base - (originalBottom - limit).coerceAtLeast(0)
}

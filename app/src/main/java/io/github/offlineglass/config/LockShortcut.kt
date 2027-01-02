package io.github.offlineglass.config

enum class LockScreenMaterial(val key: String) {
    GLASMIO("glasmio"), LEGACY("legacy"), NATIVE("native");

    companion object {
        fun decode(key: String?) = entries.firstOrNull { it.key == key } ?: GLASMIO
    }
}

/** Optical background only. The keyguard owns the icon, hit area and action. */
data class LockShortcut(
    val glass: Boolean = false,
    val diameterDp: Int = 56,
    val refractionPercent: Int = DEFAULT_REFRACTION,
) {
    fun normalized() = if (diameterDp in MIN..MAX && refractionPercent in 0..MAX_REFRACTION) this
        else copy(diameterDp = diameterDp.coerceIn(MIN, MAX),
            refractionPercent = refractionPercent.coerceIn(0, MAX_REFRACTION))

    companion object {
        const val MIN = 50
        const val MAX = 88
        const val DEFAULT_REFRACTION = 100
        const val MAX_REFRACTION = 200

        fun refractionScale(percent: Int) = percent.coerceIn(0, MAX_REFRACTION) / 100f

        // Older installs saved two sides. Keep the enabled side, preferring left on ties.
        internal fun shared(leftOn: Boolean, leftDp: Int, rightOn: Boolean, rightDp: Int,
                            refractionPercent: Int = DEFAULT_REFRACTION) =
            LockShortcut(leftOn || rightOn, if (rightOn && !leftOn) rightDp else leftDp, refractionPercent).normalized()
    }
}

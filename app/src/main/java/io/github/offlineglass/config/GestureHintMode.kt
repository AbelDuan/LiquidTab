package io.github.offlineglass.config

/** The master switch is separate. Disabled never means "hide". */
enum class GestureHintMode(val key: String, val label: String) {
    HIDDEN("hidden", "始终隐藏"),
    SHOWN("shown", "始终显示"),
    AUTO("auto", "自动隐藏");

    val supportsWindowFollow: Boolean get() = this != HIDDEN

    companion object {
        fun decode(key: String?, legacyAutoHide: Boolean) =
            entries.firstOrNull { it.key == key } ?: if (legacyAutoHide) AUTO else SHOWN
    }
}

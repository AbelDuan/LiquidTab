package io.github.offlineglass.config

/** Auto-follow operates on previously saved pairs independently of editor visibility. */
internal data class WallpaperSwitches(
    val follow: Boolean = false,
    val editor: Boolean = false,
    val personalization: Boolean = false,
) {
    fun showSelector(fromTheme: Boolean) = editor && (!fromTheme || personalization)

    companion object {
        const val SERVICE = "com.miui.miwallpaper"
        const val AOD = "com.miui.aod"
        const val THEME = "com.android.thememanager"
        const val EDITOR_PROCESS = "$AOD:keyguardeditor"
        val packages = listOf(SERVICE, AOD, THEME)
    }
}

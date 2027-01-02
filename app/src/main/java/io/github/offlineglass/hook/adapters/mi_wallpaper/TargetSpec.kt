package io.github.offlineglass.hook.adapters.mi_wallpaper

import io.github.offlineglass.config.WallpaperSwitches
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val wallpaperTarget = TargetSpec("mi_wallpaper", WallpaperSwitches.SERVICE, "小米壁纸", AdapterSource.DEDICATED)
internal val editorTarget = TargetSpec("mi_aod", WallpaperSwitches.AOD, "万象息屏", AdapterSource.DEDICATED)
// Only controls the personalization entry into Xiaomi's editor. The archived Theme Store
// navigation adapter remains inactive and no hook in the theme manager itself is required.
internal val personalizationTarget = TargetSpec("mi_personalization", WallpaperSwitches.THEME, "主题壁纸", AdapterSource.DEDICATED)

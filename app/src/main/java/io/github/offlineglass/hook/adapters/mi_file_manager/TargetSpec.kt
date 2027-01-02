package io.github.offlineglass.hook.adapters.mi_file_manager

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    "mi_file_manager", "com.android.fileexplorer", "文件管理", AdapterSource.DEDICATED,
    activityHints = setOf("com.android.fileexplorer.FileExplorerTabActivity"),
    idHints = setOf("bottom_navigation_container"),
    preferredSlots = 3..3, drawsNavigationInOptics = true,
    defaultAccentColor = 0xff3478f6.toInt(),
)

package io.github.offlineglass.hook.adapters.mi_clock

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    "mi_clock", "com.android.deskclock", "时钟", AdapterSource.DEDICATED,
    activityHints = setOf("com.android.deskclock.DeskClockTabActivity"),
    idHints = setOf("bottom_navigation_container"),
    preferredSlots = 4..4, drawsNavigationInOptics = true,
    defaultAccentColor = 0xff3478f6.toInt(),
)

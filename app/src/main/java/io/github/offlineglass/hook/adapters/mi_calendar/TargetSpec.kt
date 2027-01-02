package io.github.offlineglass.hook.adapters.mi_calendar

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    "mi_calendar", "com.android.calendar", "日历", AdapterSource.DEDICATED,
    activityHints = setOf("com.android.calendar.homepage.AllInOneActivity"),
    idHints = setOf("bottom_navigator"),
    preferredSlots = 4..4, drawsNavigationInOptics = true,
    defaultAccentColor = 0xff3478f6.toInt(),
)

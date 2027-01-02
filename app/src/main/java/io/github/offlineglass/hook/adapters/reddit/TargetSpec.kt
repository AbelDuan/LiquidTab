package io.github.offlineglass.hook.adapters.reddit

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = "reddit", packageName = "com.reddit.frontpage", displayName = "Reddit",
    source = AdapterSource.DEDICATED,
    activityHints = setOf("com.reddit.launch.main.MainActivity"),
    preferredSlots = 3..6, defaultIconOnly = false,
    // Settings remain usable before a first report, including when the manager
    // provider is not visible to Reddit. Slot 1 is account-dependent.
    entryLabels = listOf("主页", "", "创建", "收件箱", "你"),
    defaultAccentColor = 0xFFFF4500.toInt(),
)

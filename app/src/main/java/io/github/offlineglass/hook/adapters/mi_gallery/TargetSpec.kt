package io.github.offlineglass.hook.adapters.mi_gallery

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec


internal val targetSpec: TargetSpec = TargetSpec("mi_gallery", "com.miui.gallery", "小米相册", AdapterSource.DEDICATED,
    // Rust/Flutter owns the screen, so the shared host lives in a separate window.
    ownsFloatingWindowHooks = true, preferredSlots = 2..2, entryLabels = listOf("照片", "影集"))

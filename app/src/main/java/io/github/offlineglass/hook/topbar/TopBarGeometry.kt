package io.github.offlineglass.hook.topbar

/**
 * Shared top-bar geometry. The Xiaohongshu top bar is the reference: a
 * 40dp row, 40dp round/square buttons and 7dp gaps between controls.
 * Every injected top bar uses these numbers so height, button size and
 * spacing stay visually identical across apps.
 */
internal object TopBarGeometry {
    const val HEIGHT_DP = 40f
    const val BUTTON_DP = 40f
    const val GAP_DP = 7f
}

package io.github.offlineglass.hook.adapters.apple_music

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene

/** Both player states use the same match-parent sheet. Its translated top,
 * not the visibility of the mini player or the selected tab, distinguishes them. */
internal fun ViewGroup.playerCoversToolbar(coordinatorId: Int, sheetId: Int): Boolean {
    val coordinator = uniqueChild(coordinatorId) as? ViewGroup ?: return false
    val sheet = coordinator.uniqueChild(sheetId) as? ViewGroup ?: return false
    if (!sheet.isShown || coordinator.alpha <= .001f || sheet.alpha <= .001f ||
        sheet.childCount == 0 || height <= 0 || width <= 0 ||
        sheet.width < width || sheet.height < height) return false
    val top = coordinator.y + sheet.y - scrollY - coordinator.scrollY
    val toolbarBottom = (rootWindowInsets?.getInsetsIgnoringVisibility(
        android.view.WindowInsets.Type.statusBars())?.top ?: 0) + 64f * resources.displayMetrics.density
    return top < toolbarBottom
}

/** Share a single live HWUI raster between the edge filters, bar, mini player
 * and toolbar. Never force a layer on a media surface or replace an app layer. */
internal class AppleMusicLibraryScene {
    private var checked: ViewGroup? = null
    private var revision = -1L
    private var owned: ViewGroup? = null

    fun update(source: ViewGroup?) {
        val candidate = source?.takeIf { it.isAttachedToWindow && it.isHardwareAccelerated &&
            it.isShown && it.windowVisibility == View.VISIBLE && it.width > 0 && it.height > 0 }
        if (candidate === checked && revision == SurfaceSafeScene.revision()) return
        checked = candidate
        revision = SurfaceSafeScene.revision()
        val next = candidate?.takeIf { SurfaceSafeScene.canReplay() &&
            SurfaceSafeScene.paths(it)?.contains(it) != true }
        if (next === owned) return
        owned?.let { if (it.layerType == View.LAYER_TYPE_HARDWARE) it.setLayerType(View.LAYER_TYPE_NONE, null) }
        owned = null
        if (next != null && next.layerType == View.LAYER_TYPE_NONE) {
            next.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            owned = next
        }
    }
}

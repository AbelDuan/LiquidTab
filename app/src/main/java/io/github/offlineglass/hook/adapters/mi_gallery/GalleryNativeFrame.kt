package io.github.offlineglass.hook.adapters.mi_gallery

import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Path
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Box
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Control
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Layout

/** The Rust bridge owns capture, native semantics, window routing and chrome suppression.
 * The renderer accepts only native pixels/geometry from that same session and page.
 * It never guesses a circle from accessibility hit bounds or reads the composed display.
 * All coordinates are physical pixels relative to the overlay viewport, without scaling.
 */
internal data class GallerySceneTile(val pixels: Bitmap, val bounds: Box)

internal data class GalleryNativeArtwork(
    val bounds: Box,
    val normal: Bitmap,
    val selected: Bitmap = normal,
)

/** Popup pixels and outline come from the original native card, including its current animation.
 * Native menu items keep their own routing; the overlay never rebuilds menu contents or choices.
 */
internal data class GalleryNativeCard(
    val id: Long,
    val geometryRevision: Long,
    val anchor: Control,
    val bounds: Box,
    val outline: Path,
    val foreground: Bitmap,
    val alpha: Float = 1f,
)

internal data class GalleryNativeFrame(
    val session: Long,
    val sequence: Long,
    val layout: Layout,
    val viewport: Box,
    val density: Float,
    val dark: Boolean,
    val homeVisible: Boolean,
    /** Must acknowledge exclusion of BOTH native chrome and this overlay from capture. */
    val chromeExcludedFromScene: Boolean,
    val scene: List<GallerySceneTile>,
    /** Transparent control artwork, without material/selection backgrounds.
     * The user authorized module-owned redraw on 2026-10-18; pixel-identical native
     * icon extraction is no longer required. Native actions/state remain authoritative.
     */
    val artwork: Map<Control, GalleryNativeArtwork>,
    val cards: List<GalleryNativeCard> = emptyList(),
    val modalActive: Boolean = cards.isNotEmpty(),
) {
    fun valid(requireScene: Boolean = true): Boolean {
        if (!homeVisible || !chromeExcludedFromScene || session < 0 || sequence < 0 ||
            viewport.left() != 0f || viewport.top() != 0f ||
            !density.isFinite() || density <= 0f || (requireScene && scene.isEmpty())) return false
        if (cards.size > 2 || cards.map { it.id }.distinct().size != cards.size) return false
        if (cards.any { card ->
                val pathBounds = RectF().also { card.outline.computeBounds(it, true) }
                card.id < 0 || card.geometryRevision < 0 ||
                    card.anchor !in setOf(Control.FILTER, Control.MORE) ||
                    !card.alpha.isFinite() || card.alpha !in 0f..1f || card.outline.isEmpty ||
                    kotlin.math.abs(pathBounds.left - card.bounds.left()) > 1f ||
                    kotlin.math.abs(pathBounds.top - card.bounds.top()) > 1f ||
                    kotlin.math.abs(pathBounds.right - card.bounds.right()) > 1f ||
                    kotlin.math.abs(pathBounds.bottom - card.bounds.bottom()) > 1f ||
                    !card.foreground.usableAt(card.bounds)
            }) return false
        val surfaces = cards.map { it.bounds } + listOf(layout.panel()) + layout.controls().filterKeys {
            !GalleryGestureModel.isTab(it)
        }.values
        if (surfaces.any { !viewport.contains(it) ||
                (requireScene && scene.none { tile -> tile.bounds.contains(it) }) }) return false
        if (scene.any { it.pixels.isRecycled ||
                kotlin.math.abs(it.pixels.width - it.bounds.width()) > 1f ||
                kotlin.math.abs(it.pixels.height - it.bounds.height()) > 1f }) return false
        return layout.controls().all { (key, _) ->
            val image = artwork[key] ?: return@all false
            viewport.contains(image.bounds) && layout.controls().getValue(key).contains(image.bounds) &&
                image.normal.usableAt(image.bounds) &&
                image.selected.usableAt(image.bounds)
        }
    }
}

private fun Bitmap.usableAt(bounds: Box): Boolean = !isRecycled && hasAlpha() &&
    kotlin.math.abs(width - bounds.width()) <= 1f && kotlin.math.abs(height - bounds.height()) <= 1f

internal fun Box.rect(): RectF = RectF(left(), top(), right(), bottom())

/** No bridge implementation is enabled until native capture and original controls are verified.
 * Published bitmaps are immutable, retained by display lists, and never manually recycled/reused.
 * teardown MUST restore original chrome even on capture, routing or renderer failure.
 */
internal interface GalleryNativeBridge {
    val connected: Boolean
    /** Native Gallery foreground state, independent of a non-focusable overlay window. */
    val targetForeground: Boolean
    fun dispatch(control: Control, session: Long, layoutRevision: Long): Boolean
    fun restoreNativeChrome(session: Long)
    /** Apply to the window's real input region; View.onTouchEvent(false) alone is insufficient. */
    fun setTouchableRegion(session: Long, region: Region)
}

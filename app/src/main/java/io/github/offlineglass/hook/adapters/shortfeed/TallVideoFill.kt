package io.github.offlineglass.hook.adapters.shortfeed

import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/** Same one-pixel rounding allowance as the TikTok layout. */
internal fun isTallVideo(width: Int, height: Int): Boolean =
    width > 0 && height > 0 && height.toLong() * 9 + 16 >= width.toLong() * 16

/** Bound to the active native player only. Never resize the pager, overlays or action rows. */
internal class TallVideoFill {
    private var owner: View? = null
    private var renderer: View? = null
    private var applied = 1f
    private var retryAt = 0L
    private val matrix = Matrix()
    private val content = RectF()
    private var remaining = 0
    private var candidate: View? = null

    fun sync(player: View?, viewport: View, enabled: Boolean) {
        if (!enabled || player == null || viewport.width <= 0 || viewport.height <= viewport.width) {
            clear()
            return
        }
        if (owner !== player) {
            clear()
            owner = player
        }
        val previous = renderer
        if (previous != null && (!previous.isAttachedToWindow || !previous.isShown ||
                previous.rootView !== viewport.rootView || !belongsTo(previous, player))) {
            release()
            retryAt = 0L
        }
        if (renderer == null) {
            val now = SystemClock.uptimeMillis()
            if (now < retryAt) return
            retryAt = now + 250L
            remaining = 64
            candidate = null
            if (findUnique(player, 0)) renderer = candidate
            candidate = null
        }
        val view = renderer ?: return
        if (view.scaleX != applied || view.scaleY != applied || view.rotation != 0f ||
            view.rotationX != 0f || view.rotationY != 0f) {
            // The player took ownership for a native zoom or transition.
            applied = 1f
            return
        }
        content.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        if (view is TextureView) {
            view.getTransform(matrix)
            if (!matrix.mapRect(content)) { resetScale(view); return }
        }
        // A screen-sized texture may itself contain a letterboxed video.
        val w = content.width()
        val h = content.height()
        if (!isTallVideo(w.toInt(), h.toInt()) || w < viewport.width * .8f ||
            h >= viewport.height || abs(content.centerX() - view.pivotX) > 2f ||
            abs(content.centerY() - view.pivotY) > 2f) {
            resetScale(view)
            return
        }
        val scale = viewport.height / h
        if (scale == applied) return
        applied = scale
        view.scaleX = scale
        view.scaleY = scale
    }

    private fun belongsTo(view: View, player: View): Boolean {
        var current = view
        repeat(10) {
            if (current === player) return true
            current = current.parent as? View ?: return false
        }
        return false
    }

    private fun findUnique(view: View, depth: Int): Boolean {
        if (--remaining < 0 || depth > 9) return false
        if (view.visibility != View.VISIBLE || view.alpha == 0f) return true
        if (view is TextureView || view is SurfaceView) {
            if (candidate != null) return false
            candidate = view
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) if (!findUnique(view.getChildAt(i), depth + 1)) return false
        }
        return true
    }

    private fun resetScale(view: View) {
        if (applied != 1f && view.scaleX == applied && view.scaleY == applied) {
            view.scaleX = 1f
            view.scaleY = 1f
        }
        applied = 1f
    }

    private fun release() {
        renderer?.let(::resetScale)
        renderer = null
    }

    fun clear() {
        release()
        owner = null
        retryAt = 0L
    }
}

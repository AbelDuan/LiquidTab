package io.github.offlineglass.hook.adapters.bilibili

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.glasmio.GlasmioButton
import io.github.offlineglass.hook.glasmio.GlasmioButtons
import io.github.offlineglass.hook.glasmio.GlasmioControls
import kotlin.math.roundToInt

/** The input, route and screen widgets are siblings. Keep their native gesture owners. */
internal class BilibiliStoryActionRow private constructor(
    private val host: ViewGroup,
    private val input: ViewGroup,
    private val router: View?,
    private val immersion: View?,
    private val screen: View,
    private val seek: View?,
    private val paintVideo: (Canvas, View) -> Unit,
) : Drawable() {
    class Ids(view: View) {
        private fun View.idFor(name: String) = resources.getIdentifier(name, "id", context.packageName)
        val bottom = view.idFor("story_ctrl_bottom_layer")
        val danmaku = view.idFor("story_ctrl_layer_danmaku")
        val send = view.idFor("story_ctrl_danmaku_send")
        val toggle = view.idFor("story_ctrl_danmaku_toggle")
        val router = view.idFor("story_ctrl_router")
        val immersion = view.idFor("story_ctrl_immersion")
        val screen = view.idFor("story_ctrl_screen")
        val seek = view.idFor("story_ctrl_seekbar_layer")
    }

    companion object {
        private fun ViewGroup.unique(id: Int): View? {
            if (id <= 0 || childCount > 32) return null
            var result: View? = null
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.id != id) continue
                if (result != null) return null
                result = child
            }
            return result
        }

        fun bind(view: View, ids: Ids, current: BilibiliStoryActionRow?,
                 paintVideo: (Canvas, View) -> Unit): BilibiliStoryActionRow? {
            val host = view.parent as? ViewGroup ?: return null
            if (ids.bottom <= 0 || host.id != ids.bottom || view !is ViewGroup ||
                host.unique(ids.danmaku) !== view || view.unique(ids.send) == null ||
                view.unique(ids.toggle) == null) return null
            val screen = host.unique(ids.screen) ?: return null
            val router = host.unique(ids.router)
            val immersion = host.unique(ids.immersion)
            // Reject duplicate optional slots too. A hidden alternative is normal.
            for (i in 0 until host.childCount) {
                val child = host.getChildAt(i)
                if (child.id > 0 && ((child.id == ids.router && child !== router) ||
                        (child.id == ids.immersion && child !== immersion))) return null
            }
            val seek = (host.parent as? ViewGroup)?.unique(ids.seek)
            if (current != null && current.host === host && current.screen === screen &&
                current.router === router && current.immersion === immersion && current.seek === seek) return current
            return BilibiliStoryActionRow(host, view, router, immersion, screen, seek, paintVideo)
        }
    }

    private val buttons = GlasmioButtons(emptyList())
    private val controls = GlasmioControls { buttons.Content() }
    private val scene = RenderNode("Bilibili-story-actions")
    private var original: Drawable? = null
    private val location = IntArray(2)
    private val visible = Rect()
    private var config: GlassConfig? = null
    private var geometry = 0L
    private var revision = 0L
    private var recorded = -1L
    private var seekOffset = 0
    private var shiftedTop = Int.MIN_VALUE
    private var previousRoute: View? = null
    private var windowX = Int.MIN_VALUE
    private var windowY = Int.MIN_VALUE

    private fun center(view: View, x: Int, y: Int) {
        val l = x - view.width / 2
        val t = y - view.height / 2
        if (view.left != l) view.offsetLeftAndRight(l - view.left)
        if (view.top != t) view.offsetTopAndBottom(t - view.top)
    }

    fun sync(value: GlassConfig, dirty: Boolean): Boolean {
        if (!value.glassmioEnabled || !value.liquidGlassEnabled || value.solidBarEnabled ||
            input.parent !== host || screen.parent !== host || !input.isShown || !screen.isShown ||
            !host.isHardwareAccelerated || host.width <= 0 || host.height <= 0 || input.height <= 0 ||
            screen.width <= 0 || screen.height <= 0 || !host.getGlobalVisibleRect(visible)) return false
        val route = router?.takeIf { it.isShown }
        val alternate = immersion?.takeIf { it.isShown }
        if (route != null && alternate != null) return false
        val first = route ?: alternate
        if (first != null && (first.parent !== host || first.width <= 0 || first.height <= 0)) return false

        val dp = host.resources.displayMetrics.density
        val side = (20f * dp).roundToInt()
        val gap = (16f * dp).roundToInt()
        val h = minOf((48f * dp).roundToInt(), host.height)
        val top = minOf((4f * dp).roundToInt(), (host.height - h) / 2)
        val end = host.width - side
        val start = end - h * if (first == null) 1 else 2
        val inputWidth = start - gap - side
        if (h <= 0 || inputWidth < h * 2) return false
        val cy = top + h / 2
        // Let ConstraintLayout resolve the trailing toggle and divider for the new
        // width. Keep the native height so the artwork and baseline do not stretch.
        if (input.width != inputWidth || input.measuredWidth != inputWidth) {
            input.measure(View.MeasureSpec.makeMeasureSpec(inputWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(input.height, View.MeasureSpec.EXACTLY))
            val y = cy - input.measuredHeight / 2
            input.layout(side, y, side + inputWidth, y + input.measuredHeight)
        } else center(input, side + inputWidth / 2, cy)
        if (first != null) center(first, start + h / 2, cy)
        center(screen, end - h + h / 2, cy)
        // Some story layouts put the seek track exactly at the top of the row.
        // Leave a narrow gap without moving captions or changing the player.
        if (seek != null && seek.parent === host.parent && seek.height > 0) {
            val nativeTop = if (seek.top == shiftedTop) seek.top - seekOffset else seek.top
            val gapPx = (4f * dp).roundToInt()
            val distance = host.top + top - nativeTop - seek.height / 2
            seekOffset = if (distance in -gapPx..gapPx) distance - gapPx else 0
            shiftedTop = nativeTop + seekOffset
            if (seek.top != shiftedTop) seek.offsetTopAndBottom(shiftedTop - seek.top)
        }
        val next = ((host.width.toLong() * 31 + host.height) * 31 + h) * 31 + side
        val changed = previousRoute !== first || next != geometry || config == null
        if (changed) {
            geometry = next
            previousRoute = first
            fun button(l: Int, r: Int) = GlasmioButton(
                RectF(l.toFloat(), top.toFloat(), r.toFloat(), (top + h).toFloat()), 1f,
                surfaceColor = androidx.compose.ui.graphics.Color.Transparent, continuous = true)
            buttons.update(listOf(button(side, side + inputWidth), button(start, end)))
        }
        if (host.background !== this) {
            original = host.background
            host.background = this
        }
        if (input.background != null) input.background = null
        host.getLocationInWindow(location)
        if (changed || config != value || dirty || windowX != location[0] || windowY != location[1]) {
            windowX = location[0]
            windowY = location[1]
            config = value
            revision++
            invalidateSelf()
        }
        return true
    }

    override fun draw(canvas: Canvas) {
        val value = config ?: return
        if (!canvas.isHardwareAccelerated || bounds.isEmpty) return
        val w = bounds.width()
        val h = bounds.height()
        if (recorded != revision || !scene.hasDisplayList()) {
            scene.setPosition(0, 0, w, h)
            val recording = scene.beginRecording()
            try {
                recording.drawColor(Color.BLACK)
                paintVideo(recording, host)
            } finally { scene.endRecording() }
            recorded = revision
        }
        controls.draw(host, canvas, value, true, scene, 0f, 0f, w, h, signature = revision)
    }

    fun release() {
        if (config == null) return
        config = null
        controls.release()
        scene.discardDisplayList()
        if (host.background === this) host.background = original
        if (seek != null && seek.top == shiftedTop && seekOffset != 0) seek.offsetTopAndBottom(-seekOffset)
        shiftedTop = Int.MIN_VALUE
        seekOffset = 0
        host.requestLayout()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

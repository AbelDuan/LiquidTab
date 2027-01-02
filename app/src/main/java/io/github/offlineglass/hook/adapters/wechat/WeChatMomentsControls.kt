package io.github.offlineglass.hook.adapters.wechat

import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.animation.TranslateAnimation
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.glasmio.GlasmioMenuMotion
import kotlin.math.roundToInt

/** Both controls are siblings of the Moments list. Keep native input, focus,
 * adapter callbacks and hit targets. The list alone is the backdrop source. */
internal class WeChatMomentsControls(private val feed: View, private val host: RelativeLayout) {
    private var dirty = true
    private val changed = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> dirty = true }
    private var footer: ViewGroup? = null
    private var strip: LinearLayout? = null
    private var active: Surface? = null
    private var failed: View? = null
    private var childCount = -1

    init { host.addOnLayoutChangeListener(changed) }

    fun update(settings: GlassConfig) {
        if (dirty || childCount != host.childCount) {
            childCount = host.childCount
            dirty = false
            failed = null
            footer = host.unique { it.javaClass.name == "com.tencent.mm.plugin.sns.ui.SnsCommentFooter" } as? ViewGroup
            strip = (host.unique { it is FrameLayout && actionStrip(it) != null } as? FrameLayout)?.let(::actionStrip)
        }
        val target = footer?.takeIf { it.isShown } ?: strip?.takeIf { it.isShown }
        if (active?.target !== target || active?.valid() == false) {
            active?.dispose()
            active = null
        }
        if (target == null || target === failed || target.width == 0 || target.height == 0) return
        val current = active ?: bind(target, settings)?.also { active = it } ?: run {
            failed = target
            return
        }
        current.draw(settings)
    }

    fun dispose() {
        host.removeOnLayoutChangeListener(changed)
        active?.dispose()
        active = null
    }

    private fun bind(target: ViewGroup, settings: GlassConfig): Surface? {
        val row: LinearLayout
        val backgrounds: List<View>
        val rounded: View
        val owner: View
        if (target === footer) {
            val column = target.unique { it is LinearLayout } as? LinearLayout ?: return null
            row = column.unique { it is LinearLayout && it.orientation == LinearLayout.HORIZONTAL &&
                it.childCount == 2 && it.getChildAt(0) is LinearLayout && it.getChildAt(1) is LinearLayout
            } as? LinearLayout ?: return null
            val left = row.getChildAt(0) as LinearLayout
            val right = row.getChildAt(1) as LinearLayout
            val field = left.unique { group -> group is LinearLayout &&
                group.unique { it.javaClass.name == "com.tencent.mm.ui.widget.MMSpeechInputView" } != null
            } ?: return null
            rounded = right.unique { it is Button && it.visibility == View.VISIBLE } ?: return null
            owner = target
            val speech = (field as ViewGroup).unique { it.javaClass.name == "com.tencent.mm.ui.widget.MMSpeechInputView" } as? ViewGroup
            backgrounds = listOfNotNull(target, column, row, field, speech?.let(::dictationMask))
        } else {
            row = target as? LinearLayout ?: return null
            owner = row.parent as? FrameLayout ?: return null
            rounded = row
            backgrounds = listOf(owner, row)
        }
        val index = host.indexOfChild(owner)
        if (index <= host.indexOfChild(feed)) return null
        return Surface(target, row, owner, backgrounds, rounded, settings, index)
    }

    private inner class Surface(
        val target: ViewGroup,
        val row: LinearLayout,
        val owner: View,
        val backgrounds: List<View>,
        val rounded: View,
        settings: GlassConfig,
        index: Int
    ) {
        val menu = row === target
        val ink = if (menu) WeChatMenuInk(row) else null
        val originalOutline = rounded.outlineProvider
        val originalClip = rounded.clipToOutline
        private val sendSlot = if (menu) null else rounded.parent as? LinearLayout
        private val paddedClip = sendSlot?.clipToPadding == true
        private val originalX = rounded.translationX
        private val originalY = rounded.translationY
        private val entrance = if (menu) row.animation as? TranslateAnimation else null
        private var closing = false
        val position = IntArray(2)
        val origin = IntArray(2)
        var config = settings
        var material = appearance(settings)
        val glass = WeChatConversationGlassPanel(host.context, feed, material, 44f, 50f,
            nativeSurfaceColor = if (menu) 0xff4c4c4c.toInt() else null,
            fixedBlurDp = if (menu) WeChatMenuMaterial.BLUR_DP else null,
            darkHighlightColor = if (menu) WeChatMenuMaterial.DARK_HIGHLIGHT else null,
            shadowOpacity = .65f)

        init {
            host.addView(glass, index, RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            glass.layout(0, 0, host.width, host.height)
        }

        fun valid() = owner.parent === host && glass.parent === host &&
            row.isAttachedToWindow && rounded.isAttachedToWindow && rounded.visibility == View.VISIBLE

        fun appearance(settings: GlassConfig) = if (menu) WeChatMenuMaterial.apply(settings) else settings

        fun draw(settings: GlassConfig) {
            if (config != settings) {
                config = settings
                material = appearance(settings)
            }
            // The footer includes the emoji/IME spacer. Track only the moving
            // editor row in window coordinates, including parent translations.
            // A legacy row animation is applied during draw, after pre-draw.
            // Its parent is the stationary viewport ending at the ellipsis.
            if (menu) {
                owner.getLocationInWindow(position)
                position[0] += row.left - owner.scrollX
                position[1] += row.top - owner.scrollY
            } else row.getLocationInWindow(position)
            glass.getLocationInWindow(origin)
            val inset = if (menu) 0 else minOf(row.getChildAt(0).left / 2, row.height / 10).coerceAtLeast(0)
            val w = row.width - 2 * inset
            val h = row.height - 2 * inset
            if (w <= 0 || h <= 0 || !row.isShown) {
                glass.visibility = View.INVISIBLE
                return
            }
            for (view in backgrounds) WeChatChatComposerGlass.refreshBackgroundMask(view)
            if (rounded.outlineProvider !== pill) {
                rounded.outlineProvider = pill
                rounded.clipToOutline = true
            }
            val visible = if (menu) revealedWidth(w) else w
            if (visible == 0) {
                glass.visibility = View.INVISIBLE
                return
            }
            glass.visibility = View.VISIBLE
            glass.alpha = owner.alpha * row.alpha
            val radius = minOf(visible / 2f, h / 2f, 24f * row.resources.displayMetrics.density)
            if (!menu) alignSend(inset, radius)
            glass.update(material, position[0] - origin[0] + inset + w - visible, position[1] - origin[1] + inset,
                visible, h, radius * 100f / minOf(visible, h))
            glass.updateComposerShape(false, false, radius, continuousInput = true)
            ink?.update(if (GlasmioMenuMotion.enabled(material)) glass.isDarkGlass() else null)
        }

        // WeChat creates a new row for each popup and translates it by one
        // row width. Do not advance the animation or replace its end listener.
        private fun revealedWidth(width: Int): Int {
            val slide = row.animation as? TranslateAnimation ?: return if (closing) 0 else width
            closing = slide !== entrance
            val elapsed = AnimationUtils.currentAnimationTimeMillis() - slide.startTime - slide.startOffset
            val progress = when {
                slide.hasEnded() -> 1f
                slide.startTime == Animation.START_ON_FIRST_FRAME.toLong() || elapsed < 0 -> 0f
                elapsed >= slide.duration -> 1f
                else -> slide.interpolator.getInterpolation(elapsed.toFloat() / slide.duration).coerceIn(0f, 1f)
            }
            val distance = (width * progress).roundToInt()
            return if (closing) width - distance else distance
        }

        private fun alignSend(inset: Int, radius: Float) {
            val group = rounded.parent as? ViewGroup ?: return
            if (group !== sendSlot || group.parent !== row || rounded.height <= 0 || rounded.width <= 0) return
            // Align the bottom-right arc centres even as the editor grows
            // upwards. Move the native button and its touch target together.
            val gap = inset + radius - minOf(rounded.width, rounded.height) / 2f
            // The aligned capsule extends into the native slot padding. Keep the
            // entire hit rectangle inside the slot, including the padded portion.
            val left = (row.width - gap - group.x - rounded.width)
                .coerceIn(0f, (group.width - rounded.width).coerceAtLeast(0).toFloat())
            if (paddedClip && group.clipToPadding) group.clipToPadding = false
            val x = left - rounded.left
            val y = row.height - gap - group.y - rounded.bottom
            if (rounded.translationX != x) rounded.translationX = x
            if (rounded.translationY != y) rounded.translationY = y
        }

        fun dispose() {
            ink?.update(null)
            if (!menu) {
                if (paddedClip) sendSlot?.clipToPadding = true
                rounded.translationX = originalX
                rounded.translationY = originalY
            }
            if (rounded.outlineProvider === pill) {
                rounded.outlineProvider = originalOutline
                rounded.clipToOutline = originalClip
            }
            backgrounds.forEach(WeChatChatComposerGlass::restoreBackground)
            if (glass.parent === host) host.removeView(glass)
        }
    }

    companion object {
        private val pill = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
            }
        }

        private inline fun ViewGroup.unique(matches: (View) -> Boolean): View? {
            if (childCount > 16) return null
            var found: View? = null
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (!matches(child)) continue
                if (found != null) return null
                found = child
            }
            return found
        }

        // MMSpeechInputView overlays a separate, oversized text-colour mask
        // beside SpeechInputLayout. Leave the native mic and its events intact.
        private fun dictationMask(editor: ViewGroup): View? {
            val overlay = editor.unique { child ->
                child is FrameLayout && child.unique {
                    it.javaClass.name == "com.tencent.mm.pluginsdk.ui.SpeechInputLayout"
                } != null
            } as? FrameLayout ?: return null
            val clip = overlay.unique { it.javaClass == FrameLayout::class.java && (it as FrameLayout).childCount == 1 }
                as? FrameLayout ?: return null
            return clip.getChildAt(0).takeIf { it.javaClass == View::class.java && !it.isClickable && it.background != null }
        }

        private fun actionStrip(frame: FrameLayout): LinearLayout? {
            if (frame.childCount != 1) return null
            val row = frame.getChildAt(0) as? LinearLayout ?: return null
            if (!row.isClickable || row.orientation != LinearLayout.HORIZONTAL || row.childCount !in 3..4 ||
                row.getChildAt(row.childCount - 2) !is ImageView) return null
            if (!isAction(row.getChildAt(0)) || !isAction(row.getChildAt(row.childCount - 1))) return null
            return row
        }

        private fun isAction(view: View) = view is LinearLayout && view.isClickable &&
            view.childCount == 2 && view.getChildAt(0) is ImageView && view.getChildAt(1) is TextView
    }
}

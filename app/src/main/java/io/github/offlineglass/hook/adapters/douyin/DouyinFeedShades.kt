package io.github.offlineglass.hook.adapters.douyin

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout

/** Only the native paint leaves on pages of the verified vertical pager.
 * The upper one is a sibling of the caption inside the translated controls.
 * The lower segmented shade lives in a separate, full-height overlay. */
internal class DouyinFeedShades {
    private class PaintLeaf {
        private var view: View? = null
        private var original = 1f

        fun bind(next: View?) {
            val previous = view
            if (previous === next) return
            if (previous != null && previous.alpha == 0f) previous.alpha = original
            view = next
            original = next?.alpha ?: 1f
        }

        fun suppress(frame: ViewGroup?): Boolean {
            val v = view ?: return true
            if (frame == null || (v.parent as? View)?.parent !== frame || !decorative(v)) {
                bind(null)
                return false
            }
            if (v.alpha != 0f) {
                original = v.alpha
                v.alpha = 0f
            }
            return true
        }
    }

    private class Binding(val page: ViewGroup) {
        private val upper = PaintLeaf()
        private val lower = PaintLeaf()
        private var frame: ViewGroup? = null
        private var nextProbe = 0L
        private var count = -1

        fun sync(now: Long) {
            if (now >= nextProbe || page.childCount != count || frame?.let { it.parent !== page } == true) {
                nextProbe = now + 350L
                count = page.childCount
                frame = unique(page) { it is ViewGroup && it.javaClass.simpleName == "MonitorScrollFrameLayout" } as? ViewGroup
                val owner = frame
                val controls = owner?.let { f -> unique(f) {
                    it is RelativeLayout && it.javaClass.simpleName == "PenetrateTouchRelativeLayout" &&
                        it.width == page.width && it.top == 0 && it.height >= page.height / 2
                } as? ViewGroup }
                val density = page.resources.displayMetrics.density
                upper.bind(controls?.let { group -> unique(group) {
                    it.javaClass == View::class.java && decorative(it) && it.background != null &&
                        it.left == 0 && it.top == 0 && it.width == group.width &&
                        it.height / density in 48f..200f && it.height < group.height / 2
                } })
                lower.bind(owner?.let { f -> unique(f) { container ->
                    container is RelativeLayout && container !== controls && container.width == page.width &&
                        container.height == page.height && container.top == 0 &&
                        unique(container, ::segment) != null
                } as? ViewGroup }?.let { unique(it, ::segment) })
            }
            val topValid = upper.suppress(frame)
            val bottomValid = lower.suppress(frame)
            if (!topValid || !bottomValid) nextProbe = 0L
        }

        fun clear() {
            upper.bind(null)
            lower.bind(null)
        }
    }

    private val bindings = ArrayList<Binding>(4)

    fun sync(pager: ViewGroup) {
        for (i in bindings.lastIndex downTo 0) {
            val page = bindings[i].page
            if (page.parent !== pager || !page.isAttachedToWindow) bindings.removeAt(i).clear()
        }
        val now = SystemClock.uptimeMillis()
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i) as? ViewGroup ?: continue
            if (page.javaClass.simpleName != "VideoViewHolderRootView" || page.width <= 0 || page.height <= 0) continue
            val binding = bindings.firstOrNull { it.page === page } ?: Binding(page).also(bindings::add)
            binding.sync(now)
        }
    }

    fun clear() {
        for (i in bindings.indices) bindings[i].clear()
        bindings.clear()
    }

    private companion object {
        fun decorative(view: View) = !view.isClickable && !view.isLongClickable && !view.isFocusable &&
            view.contentDescription.isNullOrEmpty() && !view.hasOnClickListeners()

        fun segment(view: View) = view.javaClass.name == "com.ss.android.ugc.aweme.feed.mask.ui.MultiSegmentMaskView" &&
            view !is ViewGroup && decorative(view) && view.left == 0 &&
            (view.parent as? View)?.let { it.width == view.width && view.bottom == it.height && view.height in 1..it.height/2 } == true

        inline fun unique(group: ViewGroup, matches: (View) -> Boolean): View? {
            if (group.childCount !in 1..128) return null
            var found: View? = null
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (!matches(child)) continue
                if (found != null) return null
                found = child
            }
            return found
        }
    }
}

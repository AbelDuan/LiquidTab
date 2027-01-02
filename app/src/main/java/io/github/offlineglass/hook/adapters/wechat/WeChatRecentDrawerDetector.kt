package io.github.offlineglass.hook.adapters.wechat

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference

/** Native recent-page detection; the host owns both visibility animations. */
internal class WeChatRecentDrawerDetector {
    private var panel = WeakReference<View>(null)

    private var lastMissRoot = WeakReference<View>(null)
    private var nextProbeAt = 0L
    private val visibleBounds = Rect()

    fun isVisible(activity: Activity?, minimumVisibleFraction: Float = 0.25f): Boolean =
        visibleHeightFraction(activity?.window?.decorView as? ViewGroup) >= minimumVisibleFraction

    fun visibleHeightFraction(root: ViewGroup?): Float {
        if (root == null || !root.isAttachedToWindow || root.height <= 0) return 0f
        val cached = panel.get()
        if (cached != null && cached.isAttachedToWindow && cached.rootView === root) {
            return visibleHeightFraction(cached, root, visibleBounds)
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (lastMissRoot.get() === root && now < nextProbeAt) return 0f
        remaining = 4096
        val found = findPanel(root, 0)
        if (found != null) {
            nextProbeAt = 0L
            panel = WeakReference(found)
            return visibleHeightFraction(found, root, visibleBounds)
        }
        if (lastMissRoot.get() !== root) lastMissRoot = WeakReference(root)
        nextProbeAt = now + 48L
        return 0f
    }

    private var remaining = 0

    private fun findPanel(view: View, depth: Int): View? {
        remaining--
        if (view.javaClass.name == "com.tencent.mm.plugin.taskbar.ui.TaskBarContainer") return view
        if (view is ViewGroup && depth < 40) {
            // The desktop is a list header. Do not walk individual conversation cells.
            for (index in 0 until desktopChildCount(view)) {
                if (remaining <= 0) break
                findPanel(view.getChildAt(index), depth + 1)?.let { return it }
            }
        }
        return null
    }

    companion object {
        internal fun desktopChildCount(view: ViewGroup): Int =
            if (view is android.widget.ListView &&
                view.javaClass.name == "com.tencent.mm.ui.conversation.ConversationListView") {
                (view.headerViewsCount - view.firstVisiblePosition).coerceIn(0, view.childCount)
            } else view.childCount

        internal fun isExpanded(view: View, root: View, minimumVisibleFraction: Float, bounds: Rect): Boolean =
            visibleHeightFraction(view, root, bounds) >= minimumVisibleFraction

        private fun visibleHeightFraction(view: View, root: View, bounds: Rect): Float {
            if (!view.isShown || view.alpha <= 0.01f || root.height <= 0) return 0f
            if (!view.getGlobalVisibleRect(bounds) || bounds.width() < root.width * 0.75f) return 0f
            return bounds.height().toFloat() / root.height
        }
    }
}

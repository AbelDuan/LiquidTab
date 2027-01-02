package io.github.offlineglass.hook.adapters.wechat

import android.view.View
import android.view.ViewGroup

/** The fold list and the full-height chat slide side by side inside the same
 * inset owner. LAYOUT_FULLSCREEN on that window redispatches the status inset
 * to the list's AppCompat bar, even though its parent already consumed it. */
internal object WeChatChatWindowScope {
    fun isLocal(owner: View, decor: View): Boolean {
        val chat = WeChatChatInsets.embeddedHost(owner) ?: return false
        val stack = chat.parent as? ViewGroup ?: return false
        val fit = stack.parent as? ViewGroup ?: return false
        if (!WeChatChatInsets.hasType(fit, "com.tencent.mm.ui.HomeUI\$FitSystemWindowLayoutView") ||
            fit.parent !== decor || stack.childCount !in 2..16) return false
        var list: ViewGroup? = null
        for (i in 0 until stack.childCount) {
            val sibling = stack.getChildAt(i) as? ViewGroup ?: continue
            if (sibling === chat || !WeChatChatInsets.hasType(sibling, "com.tencent.mm.ui.widget.SwipeBackLayout")) continue
            if (list != null) return false
            list = sibling
        }
        // Inspect only the top of the sibling, never its rows. A launcher
        // pager or a chat inside the content frame keeps its existing policy.
        var branch = list ?: return false
        repeat(6) {
            if (branch.childCount !in 1..12) return false
            if (WeChatChatInsets.hasType(branch, "androidx.appcompat.widget.ActionBarOverlayLayout")) {
                var content = 0
                var bars = 0
                for (i in 0 until branch.childCount) {
                    val child = branch.getChildAt(i)
                    if (child.id == android.R.id.content) content++
                    if (WeChatChatInsets.hasType(child, "androidx.appcompat.widget.ActionBarContainer")) bars++
                }
                return content == 1 && bars == 1
            }
            var next: ViewGroup? = null
            for (i in 0 until branch.childCount) {
                val child = branch.getChildAt(i) as? ViewGroup ?: continue
                if (child.visibility == View.GONE) continue
                if (next != null) return false
                next = child
            }
            branch = next ?: return false
        }
        return false
    }
}

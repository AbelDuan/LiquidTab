package io.github.offlineglass.hook.adapters.wechat

import android.app.Activity
import android.view.Menu
import android.view.View
import io.github.offlineglass.config.WeChatShortcut
import io.github.offlineglass.hook.compat.XC_MethodHook
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** LauncherUI creates both native action views even when Me hides its menu.
 * Keep only this window's current pair, never another tab's captured click listener. */
internal object WeChatLauncherActions {
    private class Actions(search: View, more: View) {
        val search = WeakReference(search)
        val more = WeakReference(more)
    }
    private val windows = WeakHashMap<View, Actions>()

    fun kind(description: CharSequence?): Int = when (description?.toString()?.trim()) {
        "搜索", "搜尋", "Search" -> WeChatShortcut.SEARCH
        "更多功能按钮", "更多功能按鈕", "More function buttons" -> WeChatShortcut.MORE
        else -> WeChatShortcut.NONE
    }

    fun install(loader: ClassLoader) {
        val owner = WeChatUiHooks.findClass("com.tencent.mm.ui.LauncherUI", loader)
        val method = owner.getDeclaredMethod("onCreateOptionsMenu", Menu::class.java)
        WeChatUiHooks.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                val root = activity.window.peekDecorView() ?: return
                val menu = param.args.firstOrNull() as? Menu ?: return
                if (param.result != true) return
                windows.remove(root)
                if (menu.size() !in 2..16) return
                var search: View? = null
                var more: View? = null
                for (i in 0 until menu.size()) {
                    val item = menu.getItem(i)
                    val role = kind(item.title)
                    if (role == WeChatShortcut.NONE) continue
                    val action = item.actionView ?: return
                    if (kind(action.contentDescription) != role || !action.hasOnClickListeners()) return
                    if (role == WeChatShortcut.SEARCH) {
                        if (search != null) return
                        search = action
                    } else {
                        if (more != null) return
                        more = action
                    }
                }
                windows[root] = Actions(search ?: return, more ?: return)
            }
        })
    }

    // Native plus actions show the popup synchronously. Never leave an anchor
    // pending for a subsequent toolbar tap, even if WeChat rejects this click.
    private var menuSource: Pair<View, android.graphics.Rect>? = null

    fun bottomAnchor(window: View): android.graphics.Rect? =
        menuSource?.takeIf { it.first === window }?.second

    fun click(button: View, shortcut: Int, page: Int,
              bar: io.github.offlineglass.hook.adapters.AdapterBarLayout): Boolean {
        if (!button.isShown || !button.hasWindowFocus() || page !in 0..3) return false
        val window = button.rootView
        val current = if (page == 3) null else WeChatChatToolbarGradient.currentButton(window, shortcut)
        val target = current ?: run {
            val actions = windows[window] ?: return false
            val native = if (shortcut == WeChatShortcut.SEARCH) actions.search else actions.more
            native.get() ?: return false
        }
        if (kind(target.contentDescription) != shortcut || !target.hasOnClickListeners()) return false
        if (target.isAttachedToWindow && target.rootView !== window) return false
        if (page != 3 && (!target.isShown || !target.isEnabled)) return false
        // Me disables the MenuItems. Their action views still own the native search routing and plus menu.
        if (shortcut != WeChatShortcut.MORE) return target.performClick()
        val location = IntArray(2)
        button.getLocationInWindow(location)
        val left = location[0] + bar.actionLeft
        val bottom = location[1] + bar.actionBottomY(button.height.toFloat())
        val rect = android.graphics.Rect(left.toInt(), (bottom - bar.actionSize).toInt(),
            (left + bar.actionSize).toInt(), bottom.toInt())
        val previous = menuSource
        menuSource = window to rect
        return try { target.performClick() } finally { menuSource = previous }
    }
}

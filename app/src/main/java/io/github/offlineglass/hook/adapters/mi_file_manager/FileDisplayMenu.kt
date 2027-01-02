package io.github.offlineglass.hook.adapters.mi_file_manager

import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem as Item
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Modifier

/** The app builds a different visible menu for recent files, folders and remote storage.
 * Let Xiaomi initialize the controller, checks and page listener. Replace only show(). */
internal class FileDisplayMenu(loader: ClassLoader) {
    private val popup = loader.loadClass("miuix.appcompat.widget.HyperPopupMenu")
    private val controller = loader.loadClass("com.android.fileexplorer.controller.DisplaySettingMenu")
    private val listen = popup.methods.single {
        it.name == "setOnMenuItemClickListener" && it.parameterCount == 1 &&
            it.parameterTypes[0].isInterface && it.parameterTypes[0].isAssignableFrom(controller)
    }
    private val invoke = controller.getMethod("onMenuItemClick", MenuItem::class.java)
    private val menu = popup.getMethod("getMenu").also { require(Menu::class.java.isAssignableFrom(it.returnType)) }
    private val show = popup.getDeclaredMethod("show").also { require(it.returnType == Void.TYPE) }
    private val owner = controller.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == popup
    }.apply { isAccessible = true }
    private val anchor = controller.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type == View::class.java
    }.apply { isAccessible = true }
    private val checks = controller.declaredFields.singleOrNull {
        !Modifier.isStatic(it.modifiers) && Map::class.java.isAssignableFrom(it.type)
    }?.apply { isAccessible = true }
    private var pending: Request? = null
    private class Request(val source: View, val current: () -> Boolean, val present: (List<Item>) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 1200L
        var listener: Any? = null
    }
    private val listenerHook = XposedBridge.hookMethod(listen, object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            val request = pending ?: return
            val target = param.args.firstOrNull() ?: return
            if (!controller.isInstance(target) || param.hasThrowable()) return
            runCatching {
                if (owner.get(target) === param.thisObject &&
                    (anchor.get(target) as? View)?.rootView === request.source.rootView)
                    request.listener = target
            }.onFailure { android.util.Log.w("LiquidTabFiles", "Display menu owner", it) }
        }
    })
    private val showHook = try {
        XposedBridge.hookMethod(show, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val request = pending ?: return
                val target = request.listener ?: return
                runCatching {
                    val instance = param.thisObject
                    if (owner.get(target) !== instance) return
                    pending = null
                    if (SystemClock.uptimeMillis() > request.deadline || !request.current()) return
                    val native = menu.invoke(instance) as Menu
                    val saved = checks?.get(target) as? Map<*, *>
                    val choices = displayItems(native, saved) { item ->
                        if (request.current() && owner.get(target) === instance &&
                            native.findItem(item.itemId) === item && item.isVisible && item.isEnabled) {
                            runCatching { invoke.invoke(target, item) }
                                .onFailure { android.util.Log.w("LiquidTabFiles", "Display action", it) }
                        }
                    }
                    if (choices.isNotEmpty() && request.present(choices)) param.result = null
                }.onFailure { android.util.Log.w("LiquidTabFiles", "Keeping native display menu", it) }
            }
        })
    } catch (failure: Throwable) {
        listenerHook.unhook()
        throw failure
    }

    fun open(source: View, current: () -> Boolean, present: (List<Item>) -> Boolean) {
        pending = Request(source, current, present)
        source.performClick()
    }
    fun cancel() { pending = null }
    fun release() {
        cancel()
        listenerHook.unhook()
        showHook.unhook()
    }
}

internal fun displayItems(menu: Menu, checked: Map<*, *>?, click: (MenuItem) -> Unit): List<Item> {
    if (menu.size() !in 1..32) return emptyList()
    val result = ArrayList<Item>()
    var previous: Int? = null
    var position = 0
    for (i in 0 until menu.size()) {
        val item = menu.getItem(i)
        if (!item.isVisible) continue
        if (item.title.isNullOrBlank() || item.hasSubMenu() || menu.findItem(item.itemId) !== item)
            return emptyList()
        // MIUIX inserts one divider between sections in its checked-position map.
        if (previous != null && previous != item.groupId) position++
        previous = item.groupId
        val state = checked?.get(position++) as? Boolean ?: item.isChecked.takeIf { item.isCheckable }
        result += Item(item.title.toString(), checked = state, enabled = item.isEnabled,
            onClick = { click(item) })
    }
    return result
}

package io.github.offlineglass.hook.adapters.zhihu

import android.graphics.Rect
import android.util.Log
import android.view.ViewGroup
import android.widget.ScrollView
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Method
import java.util.WeakHashMap

/** React asks the scroll parent for an output Rect before detaching offscreen
 * rows. Keep precisely the additional strip consumed by the two lenses and
 * status layer. Never change the scroll range, hit testing or the stored Rect. */
internal class SearchViewport {
    private val location = IntArray(2)
    private var owner: ScrollView? = null
    private var content: ViewGroup? = null
    private var extent = 0

    fun bind(list: ScrollView?, body: ViewGroup?) {
        val next = list?.takeIf { body != null && body.parent === it && it.childCount == 1 }
        val top = if (next == null) 0 else {
            next.getLocationInWindow(location)
            location[1].coerceIn(0, next.height)
        }
        if (owner === next && content === body && extent == top) return
        val old = owner
        if (old != null && old !== next) {
            strips.remove(old)
            refresh(old)
        }
        owner = next
        content = body
        extent = top
        if (next == null || contract(next) == null) return
        if (top > 0) strips[next] = top else strips.remove(next)
        refresh(next)
    }

    private fun refresh(list: ScrollView) {
        if (list.isAttachedToWindow && list.childCount == 1) {
            runCatching { contract(list)?.invoke(list) }.onFailure {
                Log.w(ZhihuSearchPage.TAG, "Cannot refresh result clipping", it)
            }
        }
    }

    companion object {
        private val strips = WeakHashMap<ScrollView, Int>()
        private val updates = mutableMapOf<Class<*>, Method?>()
        private val installed = mutableSetOf<Method>()

        private fun contract(list: ScrollView): Method? {
            val type = list.javaClass
            if (type in updates) return updates[type]
            val method = runCatching {
                val copy = type.getMethod("getClippingRect", Rect::class.java)
                val update = type.getMethod("updateClippingRect")
                require(copy.returnType == Void.TYPE && update.returnType == Void.TYPE &&
                    ScrollView::class.java.isAssignableFrom(copy.declaringClass) &&
                    type.getMethod("getRemoveClippedSubviews").returnType == Boolean::class.javaPrimitiveType)
                if (copy !in installed) {
                    XposedBridge.hookMethod(copy, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val view = param.thisObject as? ScrollView ?: return
                            val extra = strips[view] ?: return
                            val rect = param.args[0] as? Rect ?: return
                            if (!param.hasThrowable() && !rect.isEmpty && rect.top > 0)
                                rect.top = (rect.top - extra).coerceAtLeast(0)
                        }
                    })
                    installed.add(copy)
                }
                update
            }.onFailure { Log.w(ZhihuSearchPage.TAG, "No React scroll clipping contract", it) }.getOrNull()
            updates[type] = method
            return method
        }
    }
}

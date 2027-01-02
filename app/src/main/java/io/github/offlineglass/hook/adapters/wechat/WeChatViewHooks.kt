package io.github.offlineglass.hook.adapters.wechat

import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Method

/** One framework interception per platform method. UI registrations publish
 * immutable snapshots so nested draws and hot replacement keep their own order. */
internal object WeChatViewHooks {
    private sealed interface Rule
    private class Hide(val matches: (View) -> Boolean) : Rule
    private class After(val owner: Class<*>, val action: (View) -> Unit) : Rule
    private class Edit<T : Any>(
        val owner: (View) -> T?,
        val change: (View, T, Array<Any?>) -> Unit,
    ) : Rule {
        fun apply(view: View, chain: XposedInterface.Chain, args: Array<Any?>?): Array<Any?>? {
            val state = owner(view) ?: return args
            val values = args ?: chain.args.toTypedArray()
            // Match the compatibility bridge even when a writer fails after
            // changing one argument. The remaining writers still see it.
            try { change(view, state, values) } catch (error: Throwable) {
                XposedBridge.log("[LiquidTab][WeChat] view argument callback failed: $error")
            }
            return values
        }
    }

    private class Slot(private val parentDraw: Boolean) {
        @Volatile var rules = emptyArray<Rule>()
        lateinit var unhook: () -> Unit

        fun dispatch(chain: XposedInterface.Chain): Any? {
            val view = chain.thisObject as? View ?: return chain.proceed()
            val snapshot = rules
            var entered = 0
            var after = false
            var hidden = false
            var args: Array<Any?>? = null
            while (entered < snapshot.size) {
                val rule = snapshot[entered++]
                try {
                    when (rule) {
                        is Hide -> if (rule.matches(view)) {
                            // Android's parent draw owns animation bookkeeping
                            // and returns a boolean. Never short-circuit it.
                            if (parentDraw) view.invalidate() else {
                                hidden = true
                                break
                            }
                        }
                        is After -> if (rule.owner.isInstance(view)) after = true
                        is Edit<*> -> args = rule.apply(view, chain, args)
                    }
                } catch (error: Throwable) {
                    XposedBridge.log("[LiquidTab][WeChat] before view callback failed: $error")
                }
            }
            // A miss must not read, box or copy the argument list. Keep
            // downstream exceptions intact even when an after callback fails.
            try {
                return if (hidden) null else if (args == null) chain.proceed() else chain.proceed(args)
            } finally {
                if (after) while (entered > 0) {
                    val rule = snapshot[--entered] as? After ?: continue
                    if (!rule.owner.isInstance(view)) continue
                    try { rule.action(view) } catch (error: Throwable) {
                        XposedBridge.log("[LiquidTab][WeChat] after view callback failed: $error")
                    }
                }
            }
        }
    }

    // Only the registration thread reads this map. Draws see the slot directly.
    private val slots = HashMap<Method, Slot>()
    private fun add(method: Method, rule: Rule, parentDraw: Boolean = false) {
        WeChatUiHooks.register {
            val slot = slots.getOrPut(method) {
                val created = Slot(parentDraw)
                val handle = XposedBridge.framework().hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept(created::dispatch)
                created.unhook = { handle.unhook() }
                created
            }
            slot.rules = slot.rules + rule
            XC_MethodHook.Unhook {
                slot.rules = slot.rules.filterNot { it === rule }.toTypedArray()
                if (slot.rules.isEmpty() && slots.remove(method, slot)) slot.unhook()
            }
        }
    }

    fun hide(refreshParent: Boolean = false, matches: (View) -> Boolean) {
        val rule = Hide(matches)
        add(View::class.java.getDeclaredMethod("draw", Canvas::class.java), rule)
        if (refreshParent) {
            // The platform's optional parent entry point can be hidden.
            val parent = try {
                View::class.java.getDeclaredMethod("draw", Canvas::class.java, ViewGroup::class.java, java.lang.Long.TYPE)
            } catch (_: NoSuchMethodException) { null }
            if (parent?.returnType == java.lang.Boolean.TYPE) add(parent, rule, parentDraw = true)
        }
        add(ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java), rule)
    }

    fun afterDispatch(owner: Class<*>, action: (View) -> Unit) {
        add(ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java), After(owner, action))
    }

    fun afterTranslation(owner: Class<*>, action: (View) -> Unit) {
        add(View::class.java.getDeclaredMethod("setTranslationY", java.lang.Float.TYPE), After(owner, action))
    }

    fun <T : Any> background(owner: (View) -> T?, change: (View, T, Array<Any?>) -> Unit) {
        add(View::class.java.getDeclaredMethod("setBackgroundDrawable", Drawable::class.java), Edit(owner, change))
    }

    fun <T : Any> padding(owner: (View) -> T?, change: (View, T, Array<Any?>) -> Unit) {
        val int = Integer.TYPE
        add(View::class.java.getDeclaredMethod("setPadding", int, int, int, int), Edit(owner, change))
    }

    fun <T : Any> alpha(owner: (View) -> T?, change: (View, T, Array<Any?>) -> Unit) {
        add(View::class.java.getDeclaredMethod("setAlpha", java.lang.Float.TYPE), Edit(owner, change))
    }

    fun <T : Any> clipping(name: String, owner: (ViewGroup) -> T?, change: (ViewGroup, T, Array<Any?>) -> Unit) {
        val method = ViewGroup::class.java.getDeclaredMethod(name, java.lang.Boolean.TYPE)
        add(method, Edit({ owner(it as ViewGroup) }) { view, state, args -> change(view as ViewGroup, state, args) })
    }
}

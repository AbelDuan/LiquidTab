package io.github.offlineglass.hook.adapters.reddit

import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** Move the inset from the inbox viewport to the scrolling list's end. */
internal class RedditInbox {
    private var lastList: Any? = null
    private var lastBar: Any? = null
    private var restore: (() -> Unit)? = null
    private var valid: (() -> Boolean)? = null
    var status = "off"; private set

    fun clear() {
        restore?.let { runCatching(it) }
        restore = null
        valid = null
        lastList = null
        lastBar = null
        status = "off"
    }

    fun bind(list: Any?, bar: RedditSemantics.Binding?) {
        if (list === lastList && bar?.bar?.layout === lastBar && runCatching { valid?.invoke() != false }.getOrDefault(false)) return
        clear()
        if (list == null || bar == null) return
        lastList = list
        lastBar = bar.bar.layout
        runCatching { install(list, bar) }.onFailure {
            restore?.let { runCatching(it) }
            restore = null
            valid = null
            status = "unavailable: ${it.cause ?: it}"
        }
    }

    private fun fields(value: Any) = value.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }

    private class Inset(val node: Any, val source: Field)
    private class Viewport(val layout: Any, val padding: Any, val bottom: Field, val bars: Inset)
    private fun install(list: Any, bar: RedditSemantics.Binding) {
        val owner = bar.owner
        val type = list.javaClass
        val parent = RedditReflection.method(type) { it.parameterCount == 0 && it.returnType == type } ?: error("parent")
        val remeasure = RedditReflection.method(owner.javaClass) {
            it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(type, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
        } ?: error("remeasure")
        val modifiers = RedditModifiers(type)
        val candidates = ArrayList<Viewport>()
        val density = owner.resources.displayMetrics.density
        val pixels = bar.bounds.height()
        val system = owner.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
        // The non-scrolling inbox uses navigationBarsPadding + imePadding +
        // the remaining bar height. Leave IME and all other branches untouched.
        var layout: Any? = list
        repeat(28) {
            val current = layout ?: return@repeat
            layout = parent.invoke(current)
            val nodes = modifiers.nodes(current)
            val insets = nodes.mapNotNull { node ->
                val source = node.javaClass.superclass?.declaredFields?.singleOrNull { f ->
                    !Modifier.isStatic(f.modifiers) && f.type.isInterface && f.type.methods.count {
                        it.returnType == Integer.TYPE && it.parameterCount in 1..2
                    } == 4
                } ?: return@mapNotNull null
                source.isAccessible = true
                Inset(node, source)
            }
            val bars = insets.singleOrNull { it.source.get(it.node)?.toString()?.startsWith("navigationBars(") == true } ?: return@repeat
            if (insets.none { it.source.get(it.node)?.toString()?.startsWith("ime(") == true }) return@repeat
            for (node in nodes) {
                val sizes = fields(node).filter { it.type == java.lang.Float.TYPE }
                if (sizes.size != 4 || sizes.count { it.getFloat(node) == 0f } != 3) continue
                val bottom = sizes.singleOrNull { kotlin.math.abs(it.getFloat(node) * density + system - pixels) <= 1f } ?: continue
                candidates += Viewport(current, node, bottom, bars)
            }
        }
        val match = candidates.singleOrNull() ?: error("viewport matches=${candidates.size} height=$pixels system=$system")
        val (policy, padding) = listPadding(list)
        val previous = padding.get(policy)
        val dp = pixels / density
        val constructor = previous.javaClass.getDeclaredConstructor(*Array(4) { java.lang.Float.TYPE })
        val replacement = constructor.newInstance(0f, 0f, 0f, dp)
        check(replacement?.toString()?.contains("bottom=${dp}") == true) { "bottom padding contract" }
        val bars = match.bars
        val old = bars.source.get(bars.node)
        val empty = old.javaClass.getConstructor(Integer.TYPE, String::class.java).newInstance(0, "redditInbox")
        val update = bars.source.declaringClass.declaredMethods.single {
            it.parameterCount == 0 && it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers)
        }.apply { isAccessible = true }
        val before = match.bottom.getFloat(match.padding)
        fun invalidate() {
            if (owner.isAttachedToWindow && parent.invoke(match.layout) != null) {
                update.invoke(bars.node)
                remeasure.invoke(owner, match.layout, false, true, true)
            }
        }
        restore = {
            if (bars.source.get(bars.node) === empty) bars.source.set(bars.node, old)
            if (match.bottom.getFloat(match.padding) == 0f) match.bottom.setFloat(match.padding, before)
            if (padding.get(policy) === replacement) padding.set(policy, previous)
            invalidate()
        }
        padding.set(policy, replacement)
        match.bottom.setFloat(match.padding, 0f)
        bars.source.set(bars.node, empty)
        valid = { bars.source.get(bars.node) === empty && padding.get(policy) === replacement &&
            match.bottom.getFloat(match.padding) == 0f && bar.bounds.height() == pixels }
        invalidate()
        status = "edge=$pixels end=$dp"
    }

    private fun listPadding(list: Any): Pair<Any, Field> {
        val root = fields(list).singleOrNull { f ->
            f.type.isInterface && f.type.methods.any { m ->
                m.parameterCount == 3 && m.parameterTypes[1] == List::class.java &&
                    m.parameterTypes[2] == java.lang.Long.TYPE && m.returnType.isInterface
            }
        }?.get(list) ?: error("list measure policy")
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val matches = ArrayList<Pair<Any, Field>>()
        var level = listOf(root)
        repeat(6) {
            val next = ArrayList<Any>()
            for (value in level) {
                if (!seen.add(value)) continue
                check(seen.size <= 64) { "policy depth" }
                for (f in fields(value)) {
                    if (f.type.isPrimitive) continue
                    val child = f.get(value) ?: continue
                    if (child is View || child.javaClass == list.javaClass || child.javaClass.classLoader != list.javaClass.classLoader) continue
                    if (f.type.isInterface && f.type.methods.count { it.returnType == java.lang.Float.TYPE && it.parameterCount == 0 } == 2 &&
                        f.type.methods.count { it.returnType == java.lang.Float.TYPE && it.parameterCount == 1 &&
                            it.parameterTypes[0].name == "androidx.compose.ui.unit.LayoutDirection" } == 2 &&
                        child.toString().startsWith("PaddingValues(start=") &&
                        fields(child).let { it.size == 4 && it.all { field -> field.type == java.lang.Float.TYPE && field.getFloat(child) == 0f } }) {
                        matches += value to f
                    }
                    if (child.javaClass.interfaces.any { api -> api.methods.any { method ->
                        method.name == "invoke" || (method.parameterCount == 2 && method.parameterTypes.last() == java.lang.Long.TYPE)
                    } }) next.add(child)
                }
            }
            if (matches.isNotEmpty()) return matches.singleOrNull() ?: error("multiple list paddings")
            level = next
        }
        error("no list padding, visited ${seen.size}")
    }
}

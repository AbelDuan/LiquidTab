package io.github.offlineglass.hook.adapters.bilibili

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.WeakHashMap

/** Only full-page, forward vertical feeds under the home pager. No channel identities.
 * Native Compose reads these values in measurement, so the viewport stays full bleed. */
internal object BilibiliHomeComposeInsets {
    private const val HOST = "androidx.compose.ui.platform.ComposeView"
    private val active = WeakHashMap<View, Boolean>()
    private val edges = WeakHashMap<View, Edges>()
    private var installed = false

    fun isHost(view: View) = view.javaClass.name == HOST
    fun drawsBehindNavigation(view: View) = isHost(view) && active.containsKey(view)

    fun update(view: View, top: Int, bottom: Int): Boolean {
        if (active.put(view, true) == null) view.requestApplyInsets()
        val state = edges[view] ?: return false
        state.update(top, bottom, view.resources.displayMetrics.density)
        return true
    }

    fun restore(view: View) {
        if (active.remove(view) != null) view.requestApplyInsets()
        edges[view]?.update(0, 0, 1f)
    }

    fun install(loader: ClassLoader, grid: String?) {
        if (installed) return
        installed = true
        val api = Api(loader)
        fun hook(owner: String, name: String?, state: String, padding: Int) {
            runCatching {
                val targets = loader.loadClass(owner).declaredMethods.filter { method ->
                    val types = method.parameterTypes
                    val index = types.indexOf(api.composer)
                    Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE &&
                        (name == null || method.name == name) && index > padding + 1 &&
                        types[padding-2].name == "androidx.compose.ui.Modifier" &&
                        types[padding-1].name == "androidx.compose.foundation.lazy.$state" &&
                        types[padding] == api.padding && types[index-1].name == "kotlin.jvm.functions.Function1" &&
                        types.size - index in 3..4 && (index+1 until types.size).all { types[it] == Integer.TYPE } &&
                        types.any { it.name == if (name == null) "androidx.compose.foundation.layout.Arrangement\$Horizontal"
                            else "androidx.compose.foundation.layout.Arrangement\$Vertical" }
                }
                check(targets.isNotEmpty() && targets.size <= 6)
                for (method in targets) {
                    val types = method.parameterTypes
                    val composer = types.indexOf(api.composer)
                    val reverse = types[padding+1] == java.lang.Boolean.TYPE
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val args = param.args
                            if (reverse && args[padding+1] == true) return
                            val native = args[padding]
                            if (native != null && Proxy.isProxyClass(native.javaClass) &&
                                Proxy.getInvocationHandler(native) is Wrapped) return
                            runCatching {
                                val host = api.host(args[composer] ?: return) ?: return
                                val modifier = args[padding-2] ?: return
                                if (!api.fullScreen(modifier)) return
                                val state = edges.getOrPut(host) { Edges(api) }
                                val mask = args.last() as Int
                                val value = if (mask and (1 shl padding) != 0) null else native
                                args[padding] = state.wrap(value)
                                args[args.lastIndex] = mask and (1 shl padding).inv()
                                if (!state.notified) {
                                    state.notified = true
                                    host.postInvalidateOnAnimation()
                                }
                            }.onFailure { api.warn(it) }
                        }
                    })
                }
            }.onFailure { XposedBridge.log("LiquidTab home $state binding: $it") }
        }
        hook("androidx.compose.foundation.lazy.LazyDslKt", "LazyColumn", "LazyListState", 2)
        hook("androidx.compose.foundation.lazy.grid.LazyGridDslKt", "LazyVerticalGrid", "grid.LazyGridState", 3)
        if (grid != null && grid.startsWith("L") && grid.endsWith(";"))
            hook(grid.substring(1,grid.length-1).replace('/', '.'), null, "staggeredgrid.LazyStaggeredGridState", 3)
        else XposedBridge.log("LiquidTab home staggered grid contract missing or ambiguous")
    }

    private class Api(val loader: ClassLoader) {
        val composer = loader.loadClass("androidx.compose.runtime.Composer")
        private val local = loader.loadClass("androidx.compose.ui.platform.AndroidCompositionLocals_androidKt")
            .getMethod("getLocalView").invoke(null)
        private val consume = composer.getMethod("consume", loader.loadClass("androidx.compose.runtime.CompositionLocal"))
        val padding = loader.loadClass("androidx.compose.foundation.layout.PaddingValues")
        private fun edge(prefix: String) = padding.methods.single {
            it.name.startsWith(prefix) && it.parameterCount == 0 && it.returnType == java.lang.Float.TYPE
        }
        val top = edge("calculateTopPadding")
        val bottom = edge("calculateBottomPadding")
        val create = loader.loadClass("androidx.compose.runtime.SnapshotIntStateKt").getMethod("mutableIntStateOf", Integer.TYPE)
        val get = loader.loadClass("androidx.compose.runtime.IntState").getMethod("getIntValue")
        val set = loader.loadClass("androidx.compose.runtime.MutableIntState").getMethod("setIntValue", Integer.TYPE)
        private val modifier = loader.loadClass("androidx.compose.ui.Modifier")
        private val function = loader.loadClass("kotlin.jvm.functions.Function1")
        private val any = modifier.getMethod("any", function)
        private val fill = loader.loadClass("androidx.compose.foundation.layout.SizeKt")
            .getMethod("fillMaxSize", modifier, java.lang.Float.TYPE)
            .invoke(null, modifier.getField("Companion").get(null), 1f)
        private val matches = Proxy.newProxyInstance(loader, arrayOf(function)) { p, m, a ->
            when (m.name) {
                "invoke" -> a?.get(0) == fill
                "equals" -> p === a?.get(0)
                "hashCode" -> System.identityHashCode(p)
                else -> "Home fill"
            }
        }
        fun fullScreen(value: Any) = any.invoke(value, matches) == true
        private var warned = false
        fun warn(error: Throwable) {
            if (!warned) XposedBridge.log("LiquidTab home list padding: $error")
            warned = true
        }
        private var pageId = 0
        private var pagerId = 0
        fun host(composition: Any): View? {
            val owner = consume.invoke(composition, local) as? View ?: return null
            val view = owner.parent as? ViewGroup ?: return null
            if (!isHost(view)) return null
            if (pageId == 0) {
                pageId = view.resources.getIdentifier("primary_multi_page_layout", "id", "tv.danmaku.bili")
                pagerId = view.resources.getIdentifier("pager", "id", "tv.danmaku.bili")
            }
            if (pageId == 0 || pagerId == 0) return null
            var parent = view.parent as? ViewGroup
            repeat(8) {
                val container = parent ?: return null
                if (container.id == pagerId && (container.parent as? View)?.id == pageId) return view
                if (container.javaClass.name.endsWith("RecyclerView") || isHost(container)) return null
                parent = container.parent as? ViewGroup
            }
            return null
        }
    }

    private class Edges(val api: Api) {
        val version = api.create.invoke(null, 0)
        var notified = false
        var start = 0f
        var end = 0f
        private var revision = 0
        private var proxy: WeakReference<Any>? = null
        fun update(top: Int, bottom: Int, density: Float) {
            val a = top / density
            val b = bottom / density
            if (a == start && b == end) return
            start = a
            end = b
            runCatching { api.set.invoke(version, ++revision) }.onFailure { api.warn(it) }
        }
        fun wrap(native: Any?): Any {
            proxy?.get()?.let { if ((Proxy.getInvocationHandler(it) as Wrapped).native == native) return it }
            val result = Proxy.newProxyInstance(api.loader, arrayOf(api.padding), Wrapped(this, native))
            proxy = WeakReference(result)
            return result
        }
    }

    private class Wrapped(val edges: Edges, val native: Any?) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            when (method.name) {
                "equals" -> return proxy === args?.get(0)
                "hashCode" -> return System.identityHashCode(proxy)
                "toString" -> return "Home feed padding"
            }
            val value = if (native == null) 0f else if (args == null) method.invoke(native) else method.invoke(native, *args)
            val api = edges.api
            if (method != api.top && method != api.bottom) return value
            api.get.invoke(edges.version)
            return maxOf(value as Float, if (method == api.top) edges.start else edges.end)
        }
    }
}

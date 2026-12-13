package io.github.offlineglass.hook.adapters.xhs

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object XhsSearch {
    const val INDEX = 5
    private const val ROUTE = "xhsdiscover://search/recommend"
    private data class Binding(val build: Method, val open: Method)
    /** 9.x 起官方入口是 RouterProxyImpl.route(uri, context)；旧 Routers 已被标注废弃。 */
    private data class Proxy(val instance: Any, val route: Method)
    @Volatile private var binding: Binding? = null
    @Volatile private var proxy: Proxy? = null
    val available get() = proxy != null || binding != null

    fun openFromBottomBar(host: View, inStore: Boolean): Boolean {
        if (!inStore) return open(host.context)
        val resources = host.resources
        val packageName = host.context.packageName

        val containerId = resources.getIdentifier("shopSearchBarContainer", "id", packageName)
        val searchBarId = resources.getIdentifier("mSearchBar", "id", packageName)
        val hintAreaId = resources.getIdentifier("mHintTextArea", "id", packageName)
        if (containerId == 0 || searchBarId == 0 || hintAreaId == 0) return false
        val container = XhsTopBinding.find(host.rootView) {
            it.id == containerId && it is ViewGroup && it.isShown && it.getGlobalVisibleRect(Rect())
        } ?: return false
        val searchBar = container.findViewById<ViewGroup>(searchBarId) ?: return false
        // The hint area opens the editor. The adjacent searchTv submits the suggested term.
        val hintArea = searchBar.findViewById<View>(hintAreaId) ?: return false
        return hintArea.parent === searchBar && hintArea.isShown && hintArea.isEnabled &&
            hintArea.hasOnClickListeners() && hintArea.getGlobalVisibleRect(Rect()) &&
            hintArea.performClick()
    }

    fun install(loader: ClassLoader) {
        proxy = runCatching {
            val impl = loader.loadClass("com.xingin.xhs.routers.RouterProxyImpl")
            val instance = impl.getField("INSTANCE").get(null)
            val route = impl.getMethod("route", String::class.java, Context::class.java)
            Proxy(instance, route)
        }.onFailure { android.util.Log.w("LiquidTabXhsSearch", "RouterProxy unavailable", it) }.getOrNull()
        binding = runCatching {
            val routers = loader.loadClass("com.xingin.android.xhscomm.router.Routers")
            val build = routers.getMethod("build", String::class.java)
            val open = build.returnType.getMethod("open", Context::class.java)
            check(Modifier.isStatic(build.modifiers) && open.returnType == Boolean::class.javaPrimitiveType)
            Binding(build, open)
        }.onFailure { android.util.Log.w("LiquidTabXhsSearch", "Native search router unavailable", it) }.getOrNull()
    }

    /**
     * 打开搜索页：先走应用自己的 RouterProxy（9.x 的正式入口，返回 void，不抛异常即视为已接管），
     * 老版本才退回已被标注废弃的 Routers.Builder。两条路径都是应用自己的入口，不猜布局。
     */
    fun open(context: Context): Boolean {
        val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeIf { base -> base !== it } }
            .filterIsInstance<Activity>().firstOrNull()?.takeUnless { it.isDestroyed || it.isFinishing } ?: return false
        proxy?.let { live ->
            val handled = runCatching { live.route.invoke(live.instance, ROUTE, activity); true }
                .onFailure { android.util.Log.w("LiquidTabXhsSearch", "RouterProxy route failed", it) }
                .getOrDefault(false)
            if (handled) return true
        }
        val routeBinding = binding ?: return false
        return runCatching {
            val route = routeBinding.build.invoke(null, ROUTE) ?: return false
            routeBinding.open.invoke(route, activity) == true
        }.onFailure { android.util.Log.w("LiquidTabXhsSearch", "Native search route unavailable", it) }.getOrDefault(false)
    }
}

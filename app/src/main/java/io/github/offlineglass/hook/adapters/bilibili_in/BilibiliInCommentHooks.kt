package io.github.offlineglass.hook.adapters.bilibili_in

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.util.Log
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import io.github.offlineglass.hook.adapters.bilibili.BilibiliCommentGlass
import io.github.offlineglass.hook.adapters.bilibili.BilibiliDetailInsetsHooks
import io.github.offlineglass.hook.adapters.bilibili.BilibiliInCommentIndex
import io.github.offlineglass.hook.adapters.bilibili.BilibiliStoryCommentHooks
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.glassHostBottomMarginPx
import java.lang.reflect.Proxy

internal object BilibiliInCommentHooks {
    private class InputPass {
        var capsule = false
    }

    private val composing = ThreadLocal<InputPass>()
    private val listDepth = ThreadLocal<Int>()
    private var started = false
    private var viewportType: Class<*>? = null
    private const val TAG = "LiquidTab.InComment"

    fun install(loader: ClassLoader) {
        BilibiliDetailInsetsHooks.install(loader, BilibiliInAdapter.PACKAGE_NAME, nativeCommentViewport = ::isNativeViewport)
        BilibiliStoryCommentHooks.install(loader, BilibiliInAdapter.PACKAGE_NAME, nativeActivityComments = true,
            nativeCommentLayout = BilibiliInCommentConstraints::extend)
    }

    private fun isNativeViewport(view: View): Boolean = viewportType?.isInstance(view) == true

    fun prepare(context: Context, loader: ClassLoader) {
        if (started) return
        started = true
        val cache = context.codeCacheDir.resolve("liquidtab-in-comment-contract.properties")
        val apk = context.applicationInfo.sourceDir
        val main = Handler(Looper.getMainLooper())
        fun activate(abi: BilibiliInCommentAbi) {
            installCompose(loader, abi)
            runCatching {
                val layout = abi.viewportLayout()
                viewportType = layout.declaringClass
                runCatching {
                    abi.viewportInsetCallers().forEach { XposedBridge.framework().deoptimize(it) }
                    BilibiliDetailInsetsHooks.bindCommentViewportDispatch(layout.declaringClass)
                }.onFailure { Log.w(TAG, "Comment inset dispatch unavailable", it) }
                val invalidate = runCatching { abi.compositionInvalidator() }
                    .onFailure { Log.w(TAG, "Existing comment composition unavailable", it) }.getOrNull()
                if (invalidate != null) runCatching {
                    val id = context.resources.getIdentifier("comment_container", "id", context.packageName)
                    if (id > 0) XposedBridge.hookMethod(layout, CommentLayout(id, invalidate))
                }.onFailure { Log.w(TAG, "Comment layout recovery unavailable", it) }
                BilibiliDetailInsetsHooks.refreshCommentInsets(layout.declaringClass) { host ->
                    if (invalidate != null) runCatching { invalidate(host) }
                        .onFailure { Log.w(TAG, "Existing comment composition", it) }
                }
            }.onFailure { Log.w(TAG, "Native viewport geometry retained", it) }
        }

        // A validated cache needs only reflection. Install it before the page
        // can make its first composition, without waiting for a posted callback.
        BilibiliInCommentIndex.cached(apk, cache.path)?.let { cached ->
            val linked = runCatching {
                BilibiliInCommentAbi(cached, loader).also {
                    if (!cached.containsKey("listFailure")) it.listBinding
                }
            }.onFailure { Log.w(TAG, "Rebuilding invalid cached comment contract", it) }.getOrNull()
            if (linked != null) {
                runCatching { activate(linked) }.onFailure { Log.w(TAG, "Comment installation failed", it) }
                return
            }
        }
        Thread({
            val linked = runCatching { BilibiliInCommentAbi(BilibiliInCommentIndex.rebuild(apk, cache.path), loader) }
            main.post {
                linked.mapCatching(::activate)
                    .onSuccess { Log.i(TAG, "Verified comment controls, list=${linked.getOrNull()?.listInstalled}") }
                    .onFailure { Log.w(TAG, "Native comment UI retained", it) }
            }
        }, "LiquidTab-in-comment-contract").start()
    }

    // Discovery can finish before the detail window is registered or while
    // Compose has no slots. Catch that first usable layout without polling.
    private class CommentLayout(
        private val containerId: Int,
        private val recover: (View) -> Unit,
    ) : XC_MethodHook() {
        private val containers = WeakHashMap<View, WeakReference<ViewGroup>>()
        private val pending = WeakHashMap<View, Boolean>()
        override fun afterHookedMethod(param: MethodHookParam) {
            val viewport = param.thisObject as? ViewGroup ?: return
            if (!viewport.isAttachedToWindow || viewport.height <= 0 || viewport.width <= 0) return
            val slot = containers[viewport]?.get()?.takeIf { it.isAttachedToWindow &&
                generateSequence(it.parent as? View) { parent -> parent.parent as? View }.any { parent -> parent === viewport } }
                ?: (viewport.findViewById<View>(containerId) as? ViewGroup)?.also {
                    containers[viewport] = WeakReference(it)
                } ?: return
            if (slot.childCount != 1) return
            val host = slot.getChildAt(0) as? ViewGroup ?: return
            if (host.javaClass.name != "androidx.compose.ui.platform.ComposeView" ||
                host.width <= 0 || host.height <= 0 || host.childCount == 0 ||
                BilibiliCommentGlass.hasInternationalControls(host.getChildAt(0)) || pending.put(host, true) != null) return
            host.post {
                pending.remove(host)
                if (host.parent === slot && host.isAttachedToWindow) runCatching { recover(host) }
                    .onFailure { Log.w(TAG, "Comment layout recovery failed", it) }
            }
        }
    }

    private fun installCompose(loader: ClassLoader, abi: BilibiliInCommentAbi) {
        val keys = abi.color.parameterTypes.single()
        check(keys.isEnum)
        fun key(name: String) = requireNotNull(keys.getField(name).get(null))
        val inputKey = key("INPUT_BAR_BACKGROUND")
        val section = key("SECTION_BACKGROUND")
        val divider = key("CARD_DIVIDER")
        val page = key("PAGE_BACKGROUND")
        val sort = key("SORT")
        XposedBridge.framework().deoptimize(abi.input)

        // Install the entry hook last so a partial hook installation never strips native backgrounds.
        XposedBridge.hookMethod(abi.color, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pass = composing.get() ?: return
                when (param.args[0]) {
                    inputKey -> pass.capsule = true
                    section, divider -> param.result = 0L
                    sort -> BilibiliCommentGlass.foregroundColor()?.let { param.result = it }
                }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.args[0] === page) (param.result as? Long)?.let(BilibiliCommentGlass::pageColor)
            }
        })
        XposedBridge.hookMethod(abi.background, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pass = composing.get() ?: return
                if (!pass.capsule) return
                pass.capsule = false
                val original = param.args[0] ?: return
                BilibiliCommentGlass.decorateInternational(original, circular = false)?.let { param.result = it }
            }
        })
        XposedBridge.hookMethod(abi.size, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (composing.get() == null || param.args[1] != 44f) return
                val original = param.result ?: return
                BilibiliCommentGlass.decorateInternational(original, circular = true)?.let { param.result = it }
            }
        })
        XposedBridge.hookMethod(abi.minHeight, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (composing.get() != null && param.args[0] == 30f) param.args[0] = 44f
            }
        })
        XposedBridge.hookMethod(abi.rowPadding, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (composing.get() == null || param.args[1] != 12f || param.args[5] != 10) return
                param.args[1] = 0f
                param.args[3] = 0f
            }
        })
        runCatching { installList(loader, abi, abi.listBinding) }
            .onSuccess { abi.listInstalled = true }
            .onFailure { Log.w(TAG, "Comment list unavailable, retaining native row space", it) }
        XposedBridge.hookAllMethods(Activity::class.java, "dispatchTouchEvent", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (activity.packageName == BilibiliInAdapter.PACKAGE_NAME)
                    BilibiliCommentGlass.touchActivity(activity, param.args[0] as MotionEvent)
            }
        })
        BilibiliCommentGlass.installInternational(loader, abi)
        XposedBridge.hookMethod(abi.input, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (BilibiliCommentGlass.begin(param.args)) composing.set(InputPass())
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                composing.remove()
                BilibiliCommentGlass.end()
            }
        })
    }

    private fun installList(loader: ClassLoader, abi: BilibiliInCommentAbi, binding: BilibiliInCommentAbi.ListBinding) {
        val composerIndex = binding.composerIndex
        val paddingType = binding.paddingType
        XposedBridge.framework().deoptimize(binding.list)
        XposedBridge.hookMethod(binding.list, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) { listDepth.set((listDepth.get() ?: 0) + 1) }
            override fun afterHookedMethod(param: MethodHookParam) {
                val depth = (listDepth.get() ?: 1) - 1
                if (depth == 0) listDepth.remove() else listDepth.set(depth)
            }
        })
        XposedBridge.hookMethod(binding.lazyColumn, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if ((listDepth.get() ?: 0) == 0) return
                runCatching {
                    val view = abi.view(param.args[composerIndex]) ?: return
                    if (!view.isAttachedToWindow || view.rootView !is android.view.ViewGroup) return
                    val current = param.args[0] ?: abi.empty
                    val listKey = param.args[1] ?: param.args[composerIndex - 1] ?: return
                    val padding = param.args[2]
                    val density = view.resources.displayMetrics.density
                    val bottom = 44f + glassHostBottomMarginPx(view) / density + 8f
                    val withSafeEnd = Proxy.newProxyInstance(loader, arrayOf(paddingType)) { self, method, args ->
                        when {
                            method == binding.bottomPadding -> maxOf(bottom, (padding?.let { method.invoke(it) } as? Float) ?: 0f)
                            method.name == "equals" -> self === args?.firstOrNull()
                            method.name == "hashCode" -> System.identityHashCode(self)
                            method.name == "toString" -> "LiquidTabCommentPadding"
                            padding != null -> method.invoke(padding, *(args ?: emptyArray()))
                            else -> 0f
                        }
                    }
                    val modifier = BilibiliCommentGlass.viewport(view, current, listKey = listKey)
                    param.args[0] = modifier
                    param.args[2] = withSafeEnd
                    // Modifier and content padding are arguments 0 and 2.
                    param.args[param.args.lastIndex] = (param.args.last() as Int) and 5.inv()
                }.onFailure { Log.w(TAG, "Comment list binding", it) }
            }
        })
    }
}


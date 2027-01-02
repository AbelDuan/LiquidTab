package io.github.offlineglass.hook.adapters.taobao

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge

internal val TaobaoCartRenderSurface = TaobaoEngineSurface()

/** One binding per scene. The engine owns renderer attachment and first-frame handoff. */
internal class TaobaoEngineSurface {
    private data class FrameTarget(val root: WeakReference<View>, val callback: () -> Unit)
    private companion object {
        val targets = java.util.WeakHashMap<Any, FrameTarget>()
        val hooked = java.util.WeakHashMap<Class<*>, Boolean>()
    }
    private var listenerKey = WeakReference<Any>(null)
    private var registered: FrameTarget? = null

    fun release() {
        listenerKey.get()?.let { if (targets[it] === registered) targets.remove(it) }
        registered = null
        listenerKey.clear()
        observed.clear()
        pendingRoot.clear()
        retryAt = 0L
    }

    fun texture(root: View): TextureView? {
        val view = observed.get() ?: return null
        return view.takeIf { it.isAvailable && it.isShown && it.isAttachedToWindow &&
            it.parent === root && it.surfaceTextureListener?.let { key -> targets[key]?.root?.get() } === root }
    }

    private var pendingRoot = WeakReference<View>(null)
    private var observed = WeakReference<TextureView>(null)
    private var retryAt = 0L

    fun bound(root: View): Boolean {
        val texture = observed.get()
        if (texture != null && texture.isAttachedToWindow &&
            texture.surfaceTextureListener?.let { targets[it]?.root?.get() } === root) return true
        return pendingRoot.get() === root && android.os.SystemClock.uptimeMillis() < retryAt
    }

    private fun observe(texture: TextureView, root: View, onFrame: () -> Unit) {
        val listener = texture.surfaceTextureListener ?: return
        val type = listener.javaClass
        if (hooked[type] != true) {
            val method = type.getMethod("onSurfaceTextureUpdated", android.graphics.SurfaceTexture::class.java)
            require(method.returnType == Void.TYPE)
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val target = targets[param.thisObject] ?: return
                    if (target.root.get()?.isAttachedToWindow == true) target.callback()
                }
            })
            hooked[type] = true
        }
        listenerKey = WeakReference(listener)
        registered = FrameTarget(WeakReference(root), onFrame).also { targets[listener] = it }
        observed = WeakReference(texture)
        retryAt = 0L
    }

    fun attach(root: View, onFrame: () -> Unit) {
        release()
        val reference = WeakReference(root)
        pendingRoot = reference
        retryAt = android.os.SystemClock.uptimeMillis() + 300L
        root.post {
            if (pendingRoot !== reference || !root.isShown) return@post
            val current = reference.get()?.takeIf { it.isAttachedToWindow } ?: return@post
            runCatching {
                val candidates = ArrayList<ViewGroup>()
                val queue = ArrayDeque<Pair<View, Int>>()
                queue.add(current to 0)
                var visited = 0
                while (queue.isNotEmpty() && visited++ < 64) {
                    val (view, depth) = queue.removeFirst()
                    if (view.javaClass.name == "io.unicorn.embedding.android.UnicornView" && view is ViewGroup)
                        candidates.add(view)
                    else if (view is ViewGroup && depth < 4)
                        for (i in 0 until view.childCount) queue.add(view.getChildAt(i) to depth + 1)
                }
                require(queue.isEmpty() && candidates.size == 1) { "Cart engine ownership is ambiguous or incomplete" }
                val engine = candidates.single()
                val convert = engine.javaClass.getMethod("convertToTextureView")
                val restore = engine.javaClass.getMethod("convertToSurfaceView")
                val attached = engine.javaClass.getMethod("isAttachedToFlutterEngine")
                require(convert.returnType == Void.TYPE && restore.returnType == Void.TYPE &&
                    attached.returnType == Boolean::class.javaPrimitiveType)
                if (attached.invoke(engine) != true) return@runCatching
                val children = (0 until engine.childCount).map { engine.getChildAt(it) }
                val existing = children.filterIsInstance<TextureView>()
                require(existing.size <= 1) { "Cart texture ownership is ambiguous" }
                if (existing.isEmpty()) {
                    require(children.count { it is SurfaceView } == 1) { "Cart engine has no unique native surface" }
                    convert.invoke(engine)
                }
                val texture = (0 until engine.childCount).map { engine.getChildAt(it) }
                    .filterIsInstance<TextureView>().single()
                observe(texture, current, onFrame)
            }.onFailure {
                retryAt = android.os.SystemClock.uptimeMillis() + 5_000L
            }
        }
    }
}

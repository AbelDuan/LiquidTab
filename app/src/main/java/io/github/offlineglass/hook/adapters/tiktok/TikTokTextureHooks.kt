package io.github.offlineglass.hook.adapters.tiktok

import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.TextureView
import android.view.View
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Observe the actual native player view instead of binding a renamed factory. */
internal object TikTokTextureHooks {
    private class TextureBounds {
        val visible = Rect()
        var frame = -1L
        var valid = false

        fun refresh(texture: TextureView, now: Long): Boolean {
            if (now > 0 && frame == now) return valid
            frame = now
            valid = texture.isAttachedToWindow && texture.isShown && texture.isAvailable &&
                texture.getGlobalVisibleRect(visible) &&
                runCatching { (texture.surfaceTexture?.timestamp ?: 0L) > 0L }.getOrDefault(false)
            return valid
        }
    }
    private val textures = WeakHashMap<TextureView, TextureBounds>()
    private val position = IntArray(2)
    private val bar = Rect()
    private val rect = Rect()

    fun registered(view: View) = view is TextureView && synchronized(textures) { textures.containsKey(view) }
    fun observe(view: TextureView) { synchronized(textures) { textures.getOrPut(view) { TextureBounds() } } }

    // The player remains the sole owner of the listener. A SurfaceTexture can migrate
    // to a different holder, so match all three identities before delivering a frame.
    private class Subscription(texture: TextureView, surface: SurfaceTexture, listener: Any) {
        val view = WeakReference(texture)
        val buffer = WeakReference(surface)
        val owner = WeakReference(listener)
        var last = Long.MIN_VALUE
    }
    private val subscriptions = WeakHashMap<GlassHostLayout, Subscription>()
    private val installed = HashMap<Method, Boolean>()
    private val listenerTypes = HashMap<Class<*>, Boolean>()
    private fun install(type: Class<*>): Boolean = listenerTypes.getOrPut(type) {
        runCatching {
            val method = type.getMethod("onSurfaceTextureUpdated", SurfaceTexture::class.java)
            check(method.returnType == Void.TYPE && !java.lang.reflect.Modifier.isAbstract(method.modifiers))
            installed.getOrPut(method) {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() !== Looper.getMainLooper() || param.hasThrowable()) return
                        val surface = param.args.firstOrNull() as? SurfaceTexture ?: return
                        var stamp = Long.MIN_VALUE
                        for ((panel, binding) in subscriptions) {
                            if (binding.owner.get() !== param.thisObject || binding.buffer.get() !== surface) continue
                            if (stamp == Long.MIN_VALUE) stamp = runCatching { surface.timestamp }.getOrNull() ?: return
                            if (stamp <= 0L || binding.last == stamp) continue
                            val texture = binding.view.get() ?: continue
                            if (!panel.isShown || panel.alpha <= .001f || !panel.hasWindowFocus() ||
                                panel.rootView !== texture.rootView || !texture.isShown ||
                                texture.surfaceTexture !== surface || texture.surfaceTextureListener !== param.thisObject) continue
                            // Leave the pre-draw fallback armed if the lens is not ready.
                            runCatching { panel.onGlasmioTextureFrame() }.onSuccess { binding.last = stamp }
                        }
                    }
                })
                true
            }
        }.onFailure { android.util.Log.w("TikTokGlassDiag", "Using native pre-draw frame clock", it) }
            .getOrDefault(false)
    }

    fun watch(host: GlassHostLayout, texture: TextureView?) {
        val surface = texture?.surfaceTexture
        val owner = texture?.surfaceTextureListener
        if (texture == null || surface == null || owner == null || !host.config.glassmioEnabled ||
            !host.config.liquidGlassEnabled || host.config.solidBarEnabled || !host.config.backdropCapture ||
            !install(owner.javaClass)) {
            subscriptions.remove(host)
            return
        }
        val binding = subscriptions[host]
        if (binding != null && binding.view.get() === texture && binding.buffer.get() === surface &&
            binding.owner.get() === owner) return
        subscriptions[host] = Subscription(texture, surface, owner)
    }

    fun delivered(host: GlassHostLayout, timestamp: Long) = subscriptions[host]?.last == timestamp

    fun active(host: View): TextureView? = synchronized(textures) {
        host.getLocationOnScreen(position)
        bar.set(position[0], position[1], position[0]+host.width, position[1]+host.height)
        var best: TextureView? = null
        var bestOverlap = -1L
        var bestVisibleArea = -1L
        val root = host.rootView
        val frame = host.drawingTime
        for ((texture, bounds) in textures) {
            if (texture.rootView !== root || !bounds.refresh(texture, frame)) continue
            rect.set(bounds.visible)
            val visibleArea = rect.width().toLong()*rect.height()
            val overlap = if (rect.intersect(bar)) rect.width().toLong()*rect.height() else 0L
            // Select decoded pixels actually behind this host. A neighbouring
            // texture elsewhere on screen must not suppress a live Surface
            // or the native photo scene during a feed transition.
            if (overlap > 0L && (overlap > bestOverlap || (overlap == bestOverlap && visibleArea > bestVisibleArea))) {
                best = texture; bestOverlap = overlap; bestVisibleArea = visibleArea
            }
        }
        best
    }

}

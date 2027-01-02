package io.github.offlineglass.hook.adapters.douyin

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * ProTouchDelegateFrameLayout checks a cached delegate Rect on DOWN. The feed builds
 * it from the track hit rect and ancestor left/top, ignoring the DProSeekBar's
 * translation. Offset a copy only. Native gesture routing, slop and priority stay intact.
 */
internal class DouyinSeekTouch(private val motion: DouyinControlMotion) {
    private var track: SeekBar? = null
    private var frame: ViewGroup? = null
    private var retryAt = 0L
    val activeTrack get() = track?.takeIf {
        it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 &&
            (it.parent as? View)?.parent === frame
    }

    fun clear() {
        track?.let { if (bindings[it]?.get() === this) bindings.remove(it) }
        track = null
        frame = null
        retryAt = 0L
    }

    fun bind(next: SeekBar?, now: Long) {
        val container = (next?.parent as? View)?.parent as? ViewGroup
        if (next !== track || container !== frame) {
            clear()
            track = next
            frame = container
        }
        if (container == null || next == null || now < retryAt || !next.isShown) return
        // Registration can trail attachment. Do not reflect every layout pass.
        retryAt = now + 1000L
        if (runCatching { install(container, next) }.getOrDefault(false)) {
            bindings[next] = WeakReference(this)
            retryAt = Long.MAX_VALUE
        } else if (!reported) {
            reported = true
            XposedBridge.log("LiquidTab Douyin: unique registered seek delegate unavailable, keeping native bounds")
        }
    }

    private fun adjusted(native: Rect, source: SeekBar): Rect? {
        if (native.isEmpty || source !== activeTrack) return null
        val owner = source.parent as? View ?: return null
        val shift = motion.appliedShift(owner)
        if (shift == 0) return null
        val original = owner.top + (source.top + source.bottom) / 2
        // A newer delegate may already return visual coordinates.
        if (original !in native.top until native.bottom) return null
        return Rect(native).apply { offset(0, shift) }
    }

    private companion object {
        val bindings = WeakHashMap<SeekBar, WeakReference<DouyinSeekTouch>>()
        val installed = HashSet<Method>()
        var reported = false

        fun install(container: ViewGroup, source: SeekBar): Boolean {
            val manager = container.javaClass.getMethod("getManager").invoke(container) ?: return false
            val fields = manager.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            if (fields.none { ViewGroup::class.java.isAssignableFrom(it.type) &&
                    it.apply { isAccessible = true }.get(manager) === container }) return false
            val registry = fields.singleOrNull { Set::class.java.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }?.get(manager) as? Set<*> ?: return false
            if (registry.size !in 1..16) return false
            // The ordered set wraps several kinds of gesture. Only one receiver
            // directly owns this concrete track and implements both contracts.
            val entry = registry.mapNotNull { wrapper ->
                val type = wrapper?.javaClass ?: return@mapNotNull null
                val link = type.declaredFields.singleOrNull {
                    !Modifier.isStatic(it.modifiers) && it.type.isInterface && it.type.isInstance(wrapper)
                } ?: return@mapNotNull null
                val delegate = link.apply { isAccessible = true }.get(wrapper) ?: return@mapNotNull null
                val field = delegate.javaClass.declaredFields.singleOrNull {
                    !Modifier.isStatic(it.modifiers) && SeekBar::class.java.isAssignableFrom(it.type)
                } ?: return@mapNotNull null
                if (field.apply { isAccessible = true }.get(delegate) !== source) return@mapNotNull null
                val touch = delegate.javaClass.getMethod("onTouchEvent", MotionEvent::class.java)
                val bounds = delegate.javaClass.getMethod("getDelegateBound")
                if (touch.returnType != Boolean::class.javaPrimitiveType || bounds.returnType != Rect::class.java ||
                    bounds.declaringClass !== delegate.javaClass) return@mapNotNull null
                bounds to field
            }.singleOrNull() ?: return false
            val (bounds, field) = entry
            if (bounds in installed) return true
            XposedBridge.hookMethod(bounds, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val native = param.result as? Rect ?: return
                    val current = field.get(param.thisObject) as? SeekBar ?: return
                    val patched = bindings[current]?.get()?.adjusted(native, current) ?: return
                    param.result = patched
                }
            })
            installed.add(bounds)
            return true
        }
    }
}

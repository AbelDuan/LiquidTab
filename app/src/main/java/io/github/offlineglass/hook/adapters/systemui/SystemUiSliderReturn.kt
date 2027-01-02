package io.github.offlineglass.hook.adapters.systemui

import android.graphics.Matrix
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Field
import java.util.WeakHashMap

/** The detail slider is a different view. Its native track has no independent
 * shade lens. Hand the moving column back to the original live control during
 * the tail of the OEM spring, before onSecondaryVisible swaps the two trees. */
internal object SystemUiSliderReturn {
    private val active = WeakHashMap<Any, Handoff>()

    // The detail card itself reaches zero alpha at size=.2. Stay inside this
    // last interval, keep the opaque fill covered and ease both endpoints.
    internal fun mix(size: Float): Float {
        if (!size.isFinite() || size >= .16f) return 0f
        val t = (1f - size / .16f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private class Handoff(val compact: ViewGroup, val moving: View) : View.OnAttachStateChangeListener {
        private val parent = compact.parent as ViewGroup
        private val movingParent = moving.parent
        private val matrix = Matrix()
        private val box = RectF()
        private val sx = compact.scaleX
        private val sy = compact.scaleY
        private val tx = compact.translationX
        private val ty = compact.translationY
        private val alpha = compact.alpha
        private var nativeAlpha = moving.alpha
        private var writtenAlpha = Float.NaN
        private var showing = false
        private var disposed = false

        init {
            compact.addOnAttachStateChangeListener(this)
            moving.addOnAttachStateChangeListener(this)
        }

        fun frame(size: Float): Boolean {
            if (disposed || compact.parent !== parent || moving.parent !== movingParent ||
                compact.rootView !== moving.rootView || !compact.isAttachedToWindow || !moving.isAttachedToWindow ||
                compact.visibility != (if (showing) View.VISIBLE else View.INVISIBLE) ||
                compact.width <= 0 || compact.height <= 0 || moving.width <= 0 || moving.height <= 0 ||
                SystemUiGlass.config?.rendersShadeGlass != true) return false
            val blend = mix(size)
            if (blend <= 0f || !parent.isShown || !moving.isShown) {
                reset()
                return true
            }

            // Map both controls into the RecyclerView's coordinates. Using screen
            // offsets alone would double the parent's own scale during collapse.
            matrix.reset()
            moving.transformMatrixToGlobal(matrix)
            parent.transformMatrixToLocal(matrix)
            box.set(0f, 0f, moving.width.toFloat(), moving.height.toFloat())
            if (!matrix.mapRect(box)) return false
            box.offset(parent.scrollX.toFloat(), parent.scrollY.toFloat())
            val x = box.width() / compact.width
            val y = box.height() / compact.height
            if (x !in .5f..1.6f || y !in .5f..1.6f ||
                !box.left.isFinite() || !box.top.isFinite()) return false
            // Settle exactly at the source transform even with spring overshoot.
            val residual = (size / .04f).coerceIn(0f, 1f)
            compact.scaleX = sx + (x - sx) * residual
            compact.scaleY = sy + (y - sy) * residual
            compact.translationX = tx + (box.left - compact.left - compact.pivotX * (1f - x) - tx) * residual
            compact.translationY = ty + (box.top - compact.top - compact.pivotY * (1f - y) - ty) * residual
            if (moving.alpha != writtenAlpha) nativeAlpha = moving.alpha
            compact.alpha = alpha * (blend * 2f).coerceAtMost(1f)
            if (!showing) {
                showing = true
                compact.visibility = View.VISIBLE
            }
            // Do not fade both fills at once. Even two white fills at 50%
            // opacity expose 25% of the underlying shade.
            val fade = (2f * blend - 1f).coerceAtLeast(0f)
            writtenAlpha = nativeAlpha * (1f - fade * fade * (3f - 2f * fade))
            moving.alpha = writtenAlpha
            return true
        }

        private fun reset(restoreVisibility: Boolean = true) {
            if (!showing) return
            showing = false
            if (restoreVisibility && compact.visibility == View.VISIBLE) compact.visibility = View.INVISIBLE
            compact.scaleX = sx
            compact.scaleY = sy
            compact.translationX = tx
            compact.translationY = ty
            compact.alpha = alpha
            if (moving.alpha == writtenAlpha) moving.alpha = nativeAlpha
            writtenAlpha = Float.NaN
        }

        fun release(nativeVisibility: Boolean = false) {
            if (disposed) return
            disposed = true
            compact.removeOnAttachStateChangeListener(this)
            moving.removeOnAttachStateChangeListener(this)
            reset(restoreVisibility = !nativeVisibility)
        }
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            active.values.remove(this)
            release()
        }
    }

    private fun release(owner: Any) = active.remove(owner)?.release()

    fun clear(loader: ClassLoader? = null) {
        active.keys.toList().forEach { if (loader == null || it.javaClass.classLoader === loader) release(it) }
    }

    // Resolve the same controls as the plugin's calculateViewValues. Only the
    // first native volume column returns to the compact slider, not its peers.
    private fun movingView(animator: Class<*>, brightness: Boolean): (Any) -> View? {
        if (brightness) {
            val controller = SystemUiMemberContract.unique(animator, "getToView", Any::class.java)
                .apply { isAccessible = true }
            val track = SystemUiMemberContract.unique(controller.returnType, "getToggleSlider", ViewGroup::class.java)
            return { owner -> track.invoke(controller.invoke(owner)) as? ViewGroup }
        }
        val column = animator.classLoader!!.loadClass("com.android.systemui.miui.volume.VolumeColumn")
        val columns = animator.getDeclaredField("volumeColumnList").apply {
            require(type == List::class.java && (genericType as? java.lang.reflect.ParameterizedType)
                ?.actualTypeArguments?.singleOrNull() == column)
            isAccessible = true
        }
        val root = SystemUiMemberContract.unique(column, "getView", View::class.java)
        val slider = SystemUiMemberContract.unique(column, "getSlider", android.widget.SeekBar::class.java)
        return resolve@{ owner ->
            val list = columns.get(owner) as? List<*> ?: return@resolve null
            val first = list.firstOrNull() ?: return@resolve null
            if (list.size > 16 || !column.isInstance(first)) return@resolve null
            val host = root.invoke(first) as? ViewGroup ?: return@resolve null
            val child = slider.invoke(first) as? View ?: return@resolve null
            var parent = child.parent
            repeat(5) {
                if (parent === host) return@resolve host
                parent = (parent as? View)?.parent ?: return@resolve null
            }
            null
        }
    }

    fun install(type: Class<*>, controller: Class<*>, brightness: Boolean, progress: Field,
                handles: MutableList<XC_MethodHook.Unhook>, sourceView: (Any) -> ViewGroup?) = runCatching {
        val target = movingView(type, brightness)
        val visibility = SystemUiMemberContract.unique(controller, "onSecondaryVisible", Void.TYPE,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val animatorBase = type.superclass
        require(animatorBase != null && animatorBase != Any::class.java)
        val ownerField = requireNotNull(controller.superclass).declaredFields.single {
            it.type == animatorBase && !java.lang.reflect.Modifier.isStatic(it.modifiers)
        }.apply { isAccessible = true }
        val collapse = SystemUiMemberContract.unique(type, "collapse", Void.TYPE, Boolean::class.javaPrimitiveType)
        val frame = SystemUiMemberContract.unique(type, "frameCallback", Void.TYPE)
        val expand = SystemUiMemberContract.unique(type, "expand", Void.TYPE)
        val end = SystemUiMemberContract.unique(type, "onAnimComplete", Void.TYPE)
        val closing = type.getMethod("isCollapsing").apply { require(returnType == Boolean::class.javaPrimitiveType) }
        val leavingShade = type.getMethod("isMainPanelCollapsing").apply { require(returnType == Boolean::class.javaPrimitiveType) }
        handles += XposedBridge.hookMethod(visibility, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val owner = runCatching { ownerField.get(p.thisObject) }.getOrNull() ?: return
                active.remove(owner)?.release(nativeVisibility = !p.hasThrowable())
            }
        })
        handles += XposedBridge.hookMethod(expand, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) { release(p.thisObject) }
        })
        // performComplete waits for BOTH animations. The last doFrame can
        // precede onHidden by a frame or more. Keep the real slider visible
        // until the controller has actually swapped the two view trees.
        handles += XposedBridge.hookMethod(end, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val owner = p.thisObject
                val pair = active[owner] ?: return
                if (p.hasThrowable() || !runCatching {
                        leavingShade.invoke(owner) == false && pair.frame(0f)
                    }.getOrDefault(false)) release(owner)
            }
        })
        handles += XposedBridge.hookMethod(frame, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                val owner = p.thisObject
                val pair = active[owner] ?: return
                if (p.hasThrowable() || !runCatching { pair.frame(progress.getFloat(owner)) }.getOrDefault(false))
                    release(owner)
            }
        })
        handles += XposedBridge.hookMethod(collapse, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) { release(p.thisObject) }
            override fun afterHookedMethod(p: MethodHookParam) {
                if (p.hasThrowable() || SystemUiGlass.config?.rendersShadeGlass != true) return
                runCatching {
                    val owner = p.thisObject
                    if (closing.invoke(owner) != true || leavingShade.invoke(owner) == true) return
                    val source = sourceView(owner) ?: return
                    val destination = target(owner) ?: return
                    if (!source.isAttachedToWindow || !destination.isAttachedToWindow || source.parent !is ViewGroup || source === destination ||
                        source.rootView !== destination.rootView || source.visibility != View.INVISIBLE) return
                    active[owner] = Handoff(source, destination)
                }.onFailure { SystemUiGlass.diagnostic("slider return unavailable: ${it.javaClass.simpleName}") }
            }
        })
    }.onFailure { SystemUiGlass.diagnostic("slider return contract: ${it.message}") }
}

package io.github.offlineglass.hook.adapters.mi_settings

import android.graphics.Canvas
import android.graphics.Rect
import android.util.Log
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.glasmio.EdgeBlurBackdrop
import java.lang.reflect.Modifier
import kotlin.math.roundToInt

/** Replace just the active home mask. MIUIX still controls when to draw,
 * the collapse animation, the search transition and all title children. */
internal class SettingsTopBlur(private val bar: ViewGroup, private val list: ViewGroup) {
    private val blur = EdgeBlurBackdrop()
    private val area = Rect()
    private var active = true
    private var reported = false
    private val hook: XC_MethodHook.Unhook

    init {
        val type = bar.javaClass
        val mask = type.getDeclaredMethod("drawOverlayMask", Canvas::class.java)
        require(mask.returnType == Void.TYPE && !Modifier.isStatic(mask.modifiers))
        val extra = type.getMethod("getMaskExtraHeight")
        require(extra.returnType == java.lang.Float.TYPE)
        val dp = extra.invoke(bar) as Float
        require(dp in 0f..128f)
        val extension = (dp * bar.resources.displayMetrics.density).roundToInt()
        val alpha = type.getDeclaredField("mMaskAlpha").apply {
            require(this.type == java.lang.Float.TYPE && !Modifier.isStatic(modifiers))
            isAccessible = true
        }
        hook = XposedBridge.hookMethod(mask, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!active || param.thisObject !== bar || !list.isShown || !bar.isShown) return
                val canvas = param.args[0] as? Canvas ?: return
                val save = canvas.save()
                try {
                    area.set(0, 0, bar.width, bar.height + extension)
                    if (blur.draw(canvas, bar, area, alpha.getFloat(bar))) param.result = null
                } catch (error: Throwable) {
                    if (!reported) Log.w("LiquidTabSettings", "Using native title mask", error)
                    reported = true
                } finally {
                    canvas.restoreToCount(save)
                }
            }
        })
        bar.invalidate()
    }

    fun sync() {
        val changed = if (bar.isShown && list.isShown) blur.sync(bar, list) else blur.clear()
        if (changed) bar.invalidate()
    }

    fun close() {
        active = false
        runCatching { hook.unhook() }.onFailure { Log.w("LiquidTabSettings", "Mask unhook failed", it) }
        blur.clear()
        bar.invalidate()
    }
}

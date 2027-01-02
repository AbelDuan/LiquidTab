package io.github.offlineglass.hook.adapters.mi_file_manager

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.mi_navigation.onlyChild
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.glasmio.EdgeBlurBackdrop
import java.lang.reflect.Modifier
import kotlin.math.roundToInt

/** MIUIX alternates between the title mask and the nested list's sticky mask.
 * Sample only the pager or the inner list, never the ancestor being drawn. */
internal class FileTopBlur(private val bar: ViewGroup, private val pager: ViewGroup) {
    private val header = runCatching { Mask(bar, pager, false) }
        .onFailure { android.util.Log.w("LiquidTabFiles", "Title mask unavailable", it) }.getOrNull()
    private var sticky: Mask? = null
    private var nextProbe = 0L
    private var active = false
    private var stickyActive = false
    private var pagerCount = -1
    fun sync(visible: Boolean) {
        active = visible
        if (sticky?.valid() == false) { sticky?.close(); sticky = null; nextProbe = 0L }
        if (visible && sticky == null && nextProbe != Long.MAX_VALUE &&
            (pager.childCount != pagerCount || SystemClock.uptimeMillis() >= nextProbe)) {
            pagerCount = pager.childCount
            nextProbe = SystemClock.uptimeMillis() + 1000L
            runCatching {
                fun id(key: String) = pager.resources.getIdentifier(key, "id", pager.context.packageName)
                val recentId = id("recent_page_frame").takeIf { it != 0 } ?: return@runCatching
                val recent = pager.onlyChild<ViewGroup> { it.id == recentId } ?: return@runCatching
                val groupId = id("nested_header_layout").takeIf { it != 0 } ?: return@runCatching
                val group = recent.findViewById<ViewGroup>(groupId) ?: return@runCatching
                val list = group.findViewById<ViewGroup>(android.R.id.list) ?: return@runCatching
                val overlay = group.onlyChild<View> {
                    it.javaClass.name == "miuix.nestedheader.widget.NestedHeaderOverlayMaskView"
                } ?: return@runCatching
                sticky = Mask(overlay, list, true)
            }.onFailure {
                nextProbe = Long.MAX_VALUE
                android.util.Log.w("LiquidTabFiles", "Sticky mask unavailable", it)
            }
        }
        val enabled = visible && sticky?.enabled() == true
        if (enabled != stickyActive) { stickyActive = enabled; bar.invalidate() }
        sticky?.update(enabled)
        header?.update(visible)
    }
    fun release() { active = false; sticky?.close(); header?.close() }

    private inner class Mask(val view: View, val source: View, val nested: Boolean) {
        private val blur = EdgeBlurBackdrop()
        private val area = Rect()
        private val type = view.javaClass
        private val enabled = if (nested) type.getMethod("isStickyMaskEnabled") else null
        private val alpha = if (nested) null else type.getDeclaredField("mMaskAlpha").apply {
            require(this.type == java.lang.Float.TYPE && !Modifier.isStatic(modifiers))
            isAccessible = true
        }
        private val extension = if (nested) 0 else {
            val dp = type.getMethod("getMaskExtraHeight").invoke(view) as Float
            require(dp in 0f..128f)
            (dp * view.resources.displayMetrics.density).roundToInt()
        }
        private val draw = type.getDeclaredMethod(if (nested) "drawStickyMaskIfNeed" else "drawOverlayMask",
            Canvas::class.java).also { require(it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers)) }
        private var open = true
        private var reported = false
        private val hook = XposedBridge.hookMethod(draw, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!active || !open || param.thisObject !== view || !source.isShown || !view.isShown) return
                if (nested && !stickyActive) return
                val canvas = param.args.firstOrNull() as? Canvas ?: return
                val save = canvas.save()
                try {
                    area.set(0, 0, view.width, view.height + extension)
                    if (blur.draw(canvas, view, area, alpha?.getFloat(view) ?: 1f)) param.result = null
                } catch (failure: Throwable) {
                    if (!reported) android.util.Log.w("LiquidTabFiles", "Retaining native mask", failure)
                    reported = true
                } finally { canvas.restoreToCount(save) }
            }
        })
        fun valid() = view.isAttachedToWindow && source.isAttachedToWindow
        fun enabled() = view.isShown && view.width > 0 && view.height > 0 &&
            runCatching { enabled?.invoke(view) == true }.getOrDefault(false)
        fun update(show: Boolean) {
            val changed = if (show) blur.sync(view, source) else blur.clear()
            if (changed) view.invalidate()
        }
        fun close() {
            open = false
            runCatching { hook.unhook() }
            blur.clear()
            view.invalidate()
        }
    }
}

package io.github.offlineglass.hook.adapters.mi_settings

import android.graphics.Canvas
import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** Resolve the public RecyclerView / MIUIX contract on the bound home list.
 * Other lists (including search results) can share these exact same methods. */
internal class SettingsGroups(private val list: ViewGroup) {
    private val int = Integer.TYPE
    private val getAdapter = list.javaClass.getMethod("getAdapter")
    private val adapter = requireNotNull(getAdapter.invoke(list))
    private val count = adapter.javaClass.getMethod("getItemCount")
    private val group = adapter.javaClass.getMethod("getItemViewGroup", int)
    private val position = list.javaClass.getMethod("getChildAdapterPosition", View::class.java)
    private val invalidate = list.javaClass.getMethod("invalidateItemDecorations")
    private val decorationAt = list.javaClass.getMethod("getItemDecorationAt", int)
    private val decoration = requireNotNull(decorationAt.invoke(list, 0))
    private val offsets: Method
    private val draw: Method
    private var offsetHook: XC_MethodHook.Unhook? = null
    private var drawHook: XC_MethodHook.Unhook? = null
    private var palette: CardColors? = null
    private var gap = 0
    private var firstBottom = 0
    private val visibleGroups = android.util.SparseIntArray()
    private var itemCount = 0

    init {
        require(listOf(count, group, position).all { it.returnType == int })
        val methods = decoration.javaClass.methods
        offsets = methods.single { method ->
            val p = method.parameterTypes
            method.name == "getItemOffsets" && method.returnType == Void.TYPE &&
                p.size == 4 && p[0] == Rect::class.java && p[1] == View::class.java &&
                ViewGroup::class.java.isAssignableFrom(p[2]) && p[2].isInstance(list)
        }
        val params = offsets.parameterTypes
        draw = methods.single { method ->
            val p = method.parameterTypes
            method.name == "calculateGroupRectAndDraw" && method.returnType == Void.TYPE &&
                p.size == 4 && p[0] == Canvas::class.java && p[1] == params[2] &&
                p[2] == params[3] && p[3] == getAdapter.returnType
        }
    }

    fun current() = getAdapter.invoke(list) === adapter && decorationAt.invoke(list, 0) === decoration

    // Adjacent rows share two of their three group lookups. Never keep these
    // IDs across layout passes: Settings can update the same adapter in place.
    fun beginLayout() {
        visibleGroups.clear()
        itemCount = count.invoke(adapter) as Int
    }

    fun edge(view: View): SettingsCardLayout.Edge? {
        val index = position.invoke(list, view) as Int
        if (index !in 0 until itemCount) return null
        fun id(i: Int): Int? {
            if (i !in 0 until itemCount) return null
            val slot = visibleGroups.indexOfKey(i)
            if (slot >= 0) return visibleGroups.valueAt(slot)
            return (group.invoke(adapter, i) as Int).also { visibleGroups.put(i, it) }
        }
        return SettingsCardLayout.groupEdge(id(index - 1), id(index)!!, id(index + 1))
    }

    fun apply(colors: CardColors, density: Float) {
        val spacing = (SettingsCardLayout.GROUP_GAP * density).roundToInt()
        val first = list.getChildAt(0)
        val bottom = if (position.invoke(list, first) == 0)
            first.paddingBottom + ((first.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
        else firstBottom
        val update = spacing != gap || firstBottom != bottom || palette == null
        gap = spacing
        firstBottom = bottom
        palette = colors
        if (offsetHook == null) {
            offsetHook = XposedBridge.hookMethod(offsets, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.thisObject !== decoration || param.args[2] !== list ||
                        palette == null || param.hasThrowable() || getAdapter.invoke(list) !== adapter) return
                    val rect = param.args[0] as Rect
                    val index = position.invoke(list, param.args[1]) as Int
                    if (index <= 0) return
                    if (rect.top > 0) rect.top = SettingsCardLayout.gapAbove(gap, index, firstBottom)
                    if (rect.bottom > 0) rect.bottom = gap / 2
                }
            })
            drawHook = XposedBridge.hookMethod(draw, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.thisObject !== decoration || param.args[1] !== list ||
                        param.args[3] !== adapter) return
                    val color = palette?.page ?: return
                    // Rows draw their own continuous corners. Keep MIUIX's foreground
                    // feedback and list scrolling, replace only the card underlay.
                    (param.args[0] as Canvas).drawColor(color)
                    param.result = null
                }
            })
        }
        if (update) invalidate.invoke(list)
    }

    fun close() {
        palette = null
        listOfNotNull(drawHook, offsetHook).forEach { handle ->
            runCatching { handle.unhook() }.onFailure { Log.w("LiquidTabSettings", "Decoration unhook failed", it) }
        }
        if (offsetHook != null) runCatching { invalidate.invoke(list) }
        offsetHook = null
        drawHook = null
    }
}

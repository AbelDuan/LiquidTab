package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup

/** RecyclerView retains an already laid out first row at its old coordinate
 * when padding changes. Only re-anchor if the native list was at its start. */
internal object XhsFeedInset {
    fun apply(list: ViewGroup, top: Int) {
        if (list.paddingTop == top) return
        val first = list.getChildAt(0)
        val atStart = first != null && first.top >= list.paddingTop && first.top < top &&
            !list.canScrollVertically(-1)
        list.setPadding(list.paddingLeft, top, list.paddingRight, list.paddingBottom)
        if (!atStart) return
        // Resolve the app's AndroidX API only on an inset change. The two
        // layout managers used by channels and messages share this contract.
        runCatching {
            val type = list.javaClass
            val position = type.getMethod("getChildAdapterPosition", View::class.java).invoke(list, first)
            if (position != 0) return
            val manager = type.getMethod("getLayoutManager").invoke(list) ?: return
            manager.javaClass.getMethod("scrollToPositionWithOffset",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(manager, 0, 0)
        }
    }
}

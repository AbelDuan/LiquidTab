package io.github.offlineglass.hook.adapters.mihome

import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView

/** Native device selection overlay above the home content. */
internal class MiHomeDeviceEditor private constructor(
    private val content: ViewGroup,
    private val overlay: ViewGroup,
    private val toolbar: ViewGroup,
    private val done: ImageButton,
    private val panel: ViewGroup,
    private val actions: ViewGroup,
) {
    fun isVisible(): Boolean =
        overlay.parent === content && toolbar.parent === overlay && panel.parent === overlay &&
            actions.parent === panel && done.parent === toolbar && done.isShown

    companion object {
        private const val RECYCLER_VIEW = "androidx.recyclerview.widget.RecyclerView"
        private val doneLabels = setOf("完成", "Done")

        fun find(root: View): MiHomeDeviceEditor? {
            val content = root.findViewById<ViewGroup>(android.R.id.content) ?: return null
            var match: MiHomeDeviceEditor? = null
            for (index in 0 until content.childCount) {
                val overlay = content.getChildAt(index) as? ViewGroup ?: continue
                val candidate = bind(content, overlay) ?: continue
                if (match != null) return null
                match = candidate
            }
            return match
        }

        private fun bind(content: ViewGroup, overlay: ViewGroup): MiHomeDeviceEditor? {
            if (!overlay.isShown || overlay.childCount !in 2..6) return null
            var doneButton: ImageButton? = null
            for (i in 0 until overlay.childCount) {
                val group = overlay.getChildAt(i) as? ViewGroup ?: continue
                var button: ImageButton? = null
                var ambiguous = false
                var hasTitle = false
                for (j in 0 until group.childCount) {
                    when (val child = group.getChildAt(j)) {
                        is TextView -> if (child.isShown && !child.text.isNullOrBlank()) hasTitle = true
                        is ImageButton -> if (child.isShown && child.isClickable &&
                            child.contentDescription?.toString()?.trim() in doneLabels) {
                            if (button != null) ambiguous = true
                            button = child
                        }
                    }
                }
                if (!hasTitle || button == null) continue
                if (ambiguous || doneButton != null) return null
                doneButton = button
            }
            val done = doneButton ?: return null
            val toolbar = done.parent as? ViewGroup ?: return null
            var actionList: ViewGroup? = null
            for (i in 0 until overlay.childCount) {
                val group = overlay.getChildAt(i) as? ViewGroup ?: continue
                // The list and empty-state text remain mounted when no devices are selected.
                if (group === toolbar || (0 until group.childCount).none { group.getChildAt(it) is TextView }) continue
                for (j in 0 until group.childCount) {
                    val child = group.getChildAt(j) as? ViewGroup ?: continue
                    var type: Class<*>? = child.javaClass
                    while (type != null && type.name != RECYCLER_VIEW) type = type.superclass
                    if (type == null) continue
                    if (actionList != null) return null
                    actionList = child
                }
            }
            val actions = actionList ?: return null
            val panel = actions.parent as? ViewGroup ?: return null
            if (toolbar.top >= panel.top || toolbar.width < overlay.width / 2 ||
                panel.width < overlay.width / 2) return null
            return MiHomeDeviceEditor(content, overlay, toolbar, done, panel, actions)
        }
    }
}

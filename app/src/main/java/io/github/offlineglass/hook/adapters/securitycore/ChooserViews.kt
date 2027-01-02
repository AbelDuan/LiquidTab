package io.github.offlineglass.hook.adapters.securitycore

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.adapters.dialogs.DialogViews

/** Bind the two native app choices inside a single custom MIUIX panel.
 * Resource roles and relationships survive changes to the vendor's implementation classes. */
internal class ChooserViews private constructor(
    override val root: ViewGroup,
    override val panel: ViewGroup,
    override val buttons: ViewGroup,
    private val first: ViewGroup,
    private val second: ViewGroup,
) : DialogViews {
    override fun current(decor: View) = root.rootView === decor && panel.parent === root &&
        buttons.parent === panel && first.parent === second.parent &&
        first.inside(panel) // Siblings have the same chain of ancestors.

    companion object {
        private fun View.inside(owner: ViewGroup): Boolean {
            var ancestor = parent
            while (ancestor is ViewGroup) {
                if (ancestor === owner) return true
                ancestor = ancestor.parent
            }
            return false
        }

        fun resolve(decor: ViewGroup): ChooserViews? {
            val roles = HashMap<String, View>()
            val icons = ArrayList<View>()
            val labels = ArrayList<View>()
            val pending = ArrayDeque<View>()
            pending.add(decor)
            var remaining = 128
            while (pending.isNotEmpty()) {
                if (--remaining < 0) return null
                val v = pending.removeLast()
                val id = v.id
                // Generated IDs cannot name roles. Keep duplicate checks for all
                // resource-backed views, including ones with an unexpected type.
                if (id != View.NO_ID && (id ushr 24) != 0) {
                    val role = try { v.resources.getResourceEntryName(id) }
                        catch (_: Resources.NotFoundException) { null }
                    if (role != null) when (role) {
                        "dialog_root_view", "parentPanel", "custom", "buttonPanel",
                        "app1", "app2", "always_option" -> if (roles.put(role, v) != null) return null
                        "icon" -> if (v is ImageView) icons.add(v)
                        "text1" -> if (v is TextView) labels.add(v)
                    }
                }
                if (v is ViewGroup) {
                    if (v.childCount + pending.size > remaining) return null
                    for (i in 0 until v.childCount) pending.add(v.getChildAt(i))
                }
            }
            val root = roles["dialog_root_view"] as? ViewGroup ?: return null
            val panel = roles["parentPanel"] as? ViewGroup ?: return null
            val buttons = roles["buttonPanel"] as? ViewGroup ?: return null
            val custom = roles["custom"] as? ViewGroup ?: return null
            val first = roles["app1"] as? ViewGroup ?: return null
            val second = roles["app2"] as? ViewGroup ?: return null
            val remember = roles["always_option"] as? CompoundButton ?: return null
            if (panel.parent !== root || buttons.parent !== panel || !custom.inside(panel) ||
                first.parent !== second.parent || !first.inside(custom) || !remember.inside(custom)) return null
            for (choice in listOf(first, second)) {
                if (icons.count { it.inside(choice) } != 1 || labels.count { it.inside(choice) } != 1) return null
            }
            return ChooserViews(root, panel, buttons, first, second)
        }
    }
}

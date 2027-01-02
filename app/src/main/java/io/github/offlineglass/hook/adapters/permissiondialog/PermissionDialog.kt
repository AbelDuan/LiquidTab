package io.github.offlineglass.hook.adapters.permissiondialog

import android.app.Activity
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import io.github.offlineglass.config.ConfigContract.PERMISSION_CONTROLLER_PACKAGE
import io.github.offlineglass.hook.adapters.dialogs.BottomDialog
import io.github.offlineglass.hook.adapters.dialogs.DialogViews
import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = "permission_dialog",
    packageName = PERMISSION_CONTROLLER_PACKAGE,
    displayName = "系统权限控制器",
    source = AdapterSource.DEDICATED,
    ownsFloatingWindowHooks = true,
)

internal val permissionDialog = BottomDialog(PERMISSION_CONTROLLER_PACKAGE, "LiquidTabPermissions", ::resolve)

private fun isPermissionRequest(decor: ViewGroup): Boolean {
    // Themed dialogs normally retain their activity. DecorContext may wrap only the application.
    var context = decor.context
    for (depth in 0 until 12) {
        if (context is Activity) {
            return context.packageName == PERMISSION_CONTROLLER_PACKAGE &&
                context.intent?.action == "android.content.pm.action.REQUEST_PERMISSIONS"
        }
        context = (context as? ContextWrapper)?.baseContext ?: break
    }
    val title = (decor.layoutParams as? WindowManager.LayoutParams)?.title ?: return false
    val owner = ComponentName.unflattenFromString(title.toString()) ?: return false
    return owner.packageName == PERMISSION_CONTROLLER_PACKAGE &&
        owner.className == "$PERMISSION_CONTROLLER_PACKAGE.permission.ui.GrantPermissionsActivity"
}

private fun resolve(decor: ViewGroup): DialogViews? {
    if (!isPermissionRequest(decor)) return null
    val binding = PermissionPanel.resolve(ViewTree, decor) ?: return null
    return PermissionViews(binding)
}

private object ViewTree : PermissionPanel.Tree<View> {
    override fun role(view: View): String? {
        if (view !is ViewGroup && view !is TextView) return null
        val id = view.id
        // generateViewId() leaves the package byte empty. These button IDs
        // can never supply a resource role and would throw on every lookup.
        if (id == View.NO_ID || (id ushr 24) == 0) return null
        val name = try { view.resources.getResourceEntryName(id) }
            catch (_: Resources.NotFoundException) { return null } // Runtime button IDs.
        return when {
            name == "permission_list" -> name.takeIf { view is TextView }
            view is ViewGroup -> name
            else -> null
        }
    }
    override fun parent(view: View) = view.parent as? View
    override fun children(view: View) = (view as? ViewGroup)?.childCount ?: 0
    override fun child(view: View, index: Int): View = (view as ViewGroup).getChildAt(index)
}

private class PermissionViews(private val binding: PermissionPanel<View>) : DialogViews {
    override val root = binding.root as ViewGroup
    override val panel = binding.panel as ViewGroup
    override val buttons = binding.buttons as ViewGroup
    override fun current(decor: View) = binding.current(ViewTree, decor)

    override fun ready(): Boolean {
        if (root.left != 0 || root.top != 0 || buttons.childCount !in 1..32) return false
        var actions = 0
        for (i in 0 until buttons.childCount) {
            val child = buttons.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            if (child !is TextView || !child.isClickable || child.height <= 0 || child.bottom > buttons.height) return false
            actions++
        }
        return actions > 0
    }
}

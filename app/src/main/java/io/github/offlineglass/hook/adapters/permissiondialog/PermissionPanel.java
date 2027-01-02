package io.github.offlineglass.hook.adapters.permissiondialog;

import java.util.ArrayDeque;
import java.util.HashMap;

/** Resource roles of the MIUIX permission request. No labels, button codes or vendor classes. */
final class PermissionPanel<V> {
    interface Tree<V> {
        String role(V view);
        V parent(V view);
        int children(V view);
        V child(V view, int index);
    }

    private static final int LIMIT = 128;
    final V root, panel, buttons;
    private final V custom, descriptions, list;
    private final int rootCount, panelCount;

    private PermissionPanel(Tree<V> tree, HashMap<String, V> roles) {
        root = roles.get("dialog_root_view");
        panel = roles.get("parentPanel");
        buttons = roles.get("buttonPanel");
        custom = roles.get("custom");
        descriptions = roles.get("permission_desc_list_group");
        list = roles.get("permission_list");
        rootCount = tree.children(root);
        panelCount = tree.children(panel);
    }

    private static <V> boolean inside(Tree<V> tree, V view, V ancestor) {
        for (int i = 0; i < LIMIT && view != null; i++) {
            if (view == ancestor) return true;
            view = tree.parent(view);
        }
        return false;
    }

    boolean current(Tree<V> tree, V decor) {
        return tree.children(root) == rootCount && tree.children(panel) == panelCount &&
                tree.parent(panel) == root && tree.parent(buttons) == panel &&
                tree.parent(list) == descriptions && inside(tree, descriptions, custom) &&
                inside(tree, custom, panel) && inside(tree, root, decor);
    }

    static <V> PermissionPanel<V> resolve(Tree<V> tree, V decor) {
        var pending = new ArrayDeque<V>();
        var roles = new HashMap<String, V>();
        pending.add(decor);
        int remaining = LIMIT;
        while (!pending.isEmpty()) {
            V v = pending.removeLast();
            String role = tree.role(v);
            if (role != null) {
                switch (role) {
                    case "dialog_root_view", "parentPanel", "buttonPanel", "custom",
                            "permission_desc_list_group", "permission_list" -> {
                        if (roles.put(role, v) != null) return null;
                    }
                }
            }
            int count = tree.children(v);
            if (count + pending.size() > --remaining) return null;
            for (int i = 0; i < count; i++) pending.add(tree.child(v, i));
        }
        if (roles.size() != 6) return null;
        var result = new PermissionPanel<>(tree, roles);
        return result.current(tree, decor) ? result : null;
    }
}

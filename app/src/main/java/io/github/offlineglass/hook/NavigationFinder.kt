package io.github.offlineglass.hook

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.targets.TargetSpec

data class NavigationCandidate(val view: ViewGroup, val slotCount: Int, val score: Int)

object NavigationFinder {
    private val navigationWords = arrayOf("bottom", "navigation", "tab", "footer")

    fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int {
        val density = group.resources.displayMetrics.density
        TargetAdapterRegistry.forSpec(spec)?.estimateSlotCount(group, spec)?.let { return it }
        val measured = horizontalSlotCount(group, spec, density)
        if (measured in 2..7) return measured
        return spec.preferredSlots.first.coerceIn(2, 7)
    }

    fun find(root: View, spec: TargetSpec, activity: android.app.Activity? = null): NavigationCandidate? {
        if (root.width <= 0 || root.height <= 0) return null
        val adapter = TargetAdapterRegistry.forSpec(spec)
        if (adapter != null) {
            val match = adapter.findNavigation(root, spec)
            if (adapter.ownsNavigationFinding || match != null) return match
            // Only the generic finder can reuse its existing installation. Custom
            // discovery always runs first. Normal install() still owns rebind and chrome.
            if (activity != null && !adapter.recheckNavigationBindingOnLayout) {
                val retained = GlassInstaller.retainedNavigation(activity, root)
                if (retained != null && adapter.acceptsNavigationSource(retained)) {
                    return NavigationCandidate(retained, estimateSlotCount(retained, spec), 0)
                }
            }
        }
        val density = root.resources.displayMetrics.density
        val rootRect = Rect().also(root::getGlobalVisibleRect)
        val candidates = ArrayList<NavigationCandidate>()


        val rect = Rect()
        walk(root, 14) { view ->
            if (view !is ViewGroup || view.width <= 0 || view.height <= 0) return@walk
            val heightDp = view.height / density
            val widthRatio = view.width.toFloat() / root.width
            // Reject impossible rectangles before walking ancestors for visibility and clipping.
            if (heightDp !in 42f..190f || widthRatio < 0.52f || !view.isShown) return@walk
            if (!view.getGlobalVisibleRect(rect)) return@walk
            val bottomRatio = (rect.bottom - rootRect.top).toFloat() / root.height
            if (bottomRatio < 0.66f) return@walk

            val idName = resourceEntryName(view)
            val slots = adapter?.estimateSlotCount(view, spec)
                ?: horizontalSlotCount(view, spec, density)
            if (slots < 2) return@walk
            val className = view.javaClass.name
            val text = if (spec.textHints.isEmpty()) "" else collectText(view, 3)
            var score = 0

            if (bottomRatio > 0.82f) score += 22
            if (widthRatio > 0.78f) score += 10
            if (heightDp in 56f..118f) score += 12
            if (slots in spec.preferredSlots) score += 35 else if (slots in 2..7) score += 18
            if (idName != null) {
                spec.idHints.forEach { hint ->
                    if (idName.equals(hint, true)) score += 42
                    else if (idName.contains(hint, true)) score += 18
                }
                if (navigationWords.any { idName.contains(it, true) }) score += 14
            }
            spec.classHints.forEach { hint -> if (className.contains(hint, true)) score += 35 }
            spec.textHints.forEach { hint -> if (text.contains(hint)) score += 7 }
            if (className.contains("BottomNavigation", true) || className.contains("NavigationBar", true)) score += 30
            score = adapter?.adjustNavigationScore(view, idName, score) ?: score
            if (view.isClickable) score += 3

            if (score >= 48) candidates += NavigationCandidate(view, slots, score)
        }
        adapter?.onNavigationCandidates(candidates)
        return candidates.maxWithOrNull(
            compareBy<NavigationCandidate> { it.score }
                .thenBy { it.view.width * it.view.height }
        )
    }

    private fun horizontalSlotCount(group: ViewGroup, spec: TargetSpec, density: Float): Int {
        val groups = ArrayList<View>()
        fun collect(view: View, depth: Int) {
            if (!view.isShown || view.width < 26f * density || view.height < 24f * density) return
            if (view !== group && (view.isClickable || view.isSelected || view.isActivated)) groups += view
            if (view is ViewGroup && depth < 4) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i), depth + 1)
            }
        }
        collect(group, 0)

        val location = IntArray(2)
        fun distinctCenters(items: List<View>): Int {
            if (items.size < 2) return items.size
            // All centers share the same window origin, which cancels in the comparison.
            val centers = IntArray(items.size) { index ->
                val item = items[index]
                item.getLocationInWindow(location)
                location[0] + item.width / 2
            }
            centers.sort()
            val threshold = 30f * density
            var last = centers[0]
            var count = 1
            for (i in 1 until centers.size) {
                if (centers[i] - last < threshold) continue
                last = centers[i]
                count++
            }
            return count
        }

        val clickable = distinctCenters(groups)
        if (clickable in spec.preferredSlots) return clickable

        groups.clear()
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.width >= 32f * density && child.isShown) groups += child
        }
        val direct = distinctCenters(groups)
        if (direct in 2..7) return direct

        groups.clear()
        walk(group, 5) { view ->
            if (view is TextView && view.text?.isNotBlank() == true) groups += view
        }
        return distinctCenters(groups).coerceIn(0, 7)
    }

    private fun collectText(root: View, maxDepth: Int): String = buildString {
        walk(root, maxDepth) { view ->
            if (view is TextView) append(view.text).append('|')
        }
    }

    private fun resourceEntryName(view: View): String? = runCatching {
        if (view.id == View.NO_ID) null else view.resources.getResourceEntryName(view.id)
    }.getOrNull()

    // Depth-first child order, bounded by depth even on very wide feed trees.
    private inline fun walk(root: View, maxDepth: Int, block: (View) -> Unit) {
        val parents = arrayOfNulls<ViewGroup>(maxDepth)
        val next = IntArray(maxDepth)
        var view = root
        var depth = 0
        var visited = 0
        while (visited++ < 4_000) {
            block(view)
            if (depth < maxDepth && view is ViewGroup && view.childCount > 0) {
                parents[depth] = view
                next[depth++] = 1
                view = view.getChildAt(0)
                continue
            }
            while (true) {
                if (depth == 0) return
                val parent = parents[depth - 1]!!
                if (next[depth - 1] < parent.childCount) {
                    view = parent.getChildAt(next[depth - 1]++)
                    break
                }
                depth--
            }
        }
    }

}

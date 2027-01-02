package io.github.offlineglass.hook.adapters.douyin

import android.view.View
import kotlin.math.roundToInt

/** Keep layout anchored to the expanded bar. Only the validated overlay owners
 * move, never the video surface or the SeekBar's own input/animation layer. */
internal class DouyinControlMotion {
    private class Target(val view: View) {
        val parent = view.parent
        var base = view.translationY
        var applied = base
        var bound = true
        var followsParent = false
        fun set(dy: Float) {
            val current = view.translationY
            if (current != applied) base = current
            applied = base + dy
            if (applied != current) view.translationY = applied
        }
        fun restore() {
            if (view.translationY == applied && applied != base) view.translationY = base
        }
    }

    private val targets = ArrayList<Target>(6)
    private var shift = 0f
    val hasTargets get() = targets.isNotEmpty()

    fun move(root: View, dy: Float) {
        shift = dy.roundToInt().toFloat()
        for (i in targets.lastIndex downTo 0) {
            val target = targets[i]
            val v = target.view
            if (!v.isAttachedToWindow || v.parent !== target.parent || v.rootView !== root) {
                targets.removeAt(i).restore()
            } else target.set(if (target.followsParent) 0f else shift)
        }
    }

    fun beginBinding() {
        for (i in targets.indices) targets[i].bound = false
    }

    fun bind(view: View): Float {
        val target = targets.firstOrNull { it.view === view } ?: Target(view).also(targets::add)
        target.bound = true
        // An independent chip can also be reparented into a lifted page.
        // The page is bound first, so account for its shift exactly once.
        var ancestor = view.parent as? View
        target.followsParent = false
        while (ancestor != null) {
            if (targets.any { it.bound && it.view === ancestor }) {
                target.followsParent = true
                break
            }
            ancestor = ancestor.parent as? View
        }
        target.set(if (target.followsParent) 0f else shift)
        return shift
    }

    fun ownShift(view: View): Float =
        if (targets.any { it.view === view && it.followsParent }) 0f else shift

    fun appliedShift(view: View): Int {
        val target = targets.firstOrNull { it.view === view && it.parent === view.parent } ?: return 0
        if (view.translationY != target.applied) return 0
        return (target.applied - target.base).roundToInt()
    }

    fun finishBinding() {
        for (i in targets.lastIndex downTo 0) {
            if (!targets[i].bound) targets.removeAt(i).restore()
        }
    }

    fun clear() {
        for (i in targets.indices) targets[i].restore()
        targets.clear()
        shift = 0f
    }
}

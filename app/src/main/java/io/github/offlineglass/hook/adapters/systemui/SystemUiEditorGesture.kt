package io.github.offlineglass.hook.adapters.systemui

import java.lang.ref.WeakReference

/** One touch stream in the plugin's current editor. A detached holder cannot
 * cancel a new holder's claim, even when both belong to the same dispatcher. */
internal class SystemUiEditorGesture(dispatcher: Any) {
    private val owner = WeakReference(dispatcher)
    private var down = -1L
    private var held = false

    fun begin(time: Long) {
        finish()
        down = time
    }

    fun hold(value: Boolean): Boolean {
        if (held == value || value && down < 0L) return false
        held = value
        if (value) current = this else if (current === this) current = null
        return true
    }

    fun finish(): Boolean {
        down = -1L
        return hold(false)
    }

    companion object {
        private var current: SystemUiEditorGesture? = null
        fun claimed(dispatcher: Any?, downTime: Long): Boolean {
            val gesture = current ?: return false
            return dispatcher != null && gesture.owner.get() === dispatcher && gesture.down == downTime
        }
    }
}

package io.github.offlineglass.hook.adapters.bilibili_in

import java.lang.ref.WeakReference

/** A restart lambda passes the previous input argument back to the same composable.
 * Only unwrap an object we produced. Equal native modifiers can belong to different rows. */
internal class BilibiliInCommentRebind {
    private class Entry(base: Any, output: Any, val side: Float, val bottom: Float, val floating: Boolean) {
        val original = WeakReference(base)
        val decorated = WeakReference(output)
    }

    private val inputs = ArrayList<Entry>()

    fun input(value: Any, side: Float, bottom: Float, floating: Boolean,
              layout: (Any) -> Any): Any {
        var base = value
        for (i in inputs.lastIndex downTo 0) {
            val entry = inputs[i]
            val original = entry.original.get()
            val decorated = entry.decorated.get()
            if (original == null || decorated == null) {
                inputs.removeAt(i)
            } else if (decorated === value) {
                base = original
            }
        }
        for (entry in inputs) {
            if (entry.original.get() === base && entry.side == side && entry.bottom == bottom &&
                entry.floating == floating) entry.decorated.get()?.let { return it }
        }
        return layout(base).also { output ->
            if (output !== base) inputs.add(Entry(base, output, side, bottom, floating))
        }
    }

    // Do not keep an old Activity alive. The wrapper changes when the same ComposeView
    // is disposed and recreated, including on return from replies.
    private val recovered = java.util.WeakHashMap<Any, WeakReference<Any>>()

    fun recover(view: Any, composition: Any?, registered: Boolean, invalidate: (Any) -> Unit) {
        if (composition == null || recovered[view]?.get() === composition) return
        recovered[view] = WeakReference(composition)
        if (!registered) invalidate(composition)
    }
}

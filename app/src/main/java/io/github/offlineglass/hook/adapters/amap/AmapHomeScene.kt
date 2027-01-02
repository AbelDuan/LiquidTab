package io.github.offlineglass.hook.adapters.amap

/* Archived: AMap only customizes the bottom navigation. See WORKSPACE.md.

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** A validated home header is itself a glass consumer. Never play that branch
 * into the enlarged slider or into the independent edge blur. Keep the native
 * sibling order, including the gradient, service grid and other page overlays. */
internal class AmapHomeScene(private val header: ViewGroup) {
    private val path = ArrayList<View>(12)
    private var map: ViewGroup? = null
    private var lastBackground: Drawable? = null
    private var panelColor: Int? = null

    // SlideContainer puts the header in its content container, one level
    // below the panel that paints the opaque area below the transition band.
    // Read the fill command once per drawable, without reading any pixels or
    // depending on the private Paint field. Theme changes replace the drawable.
    private class Fill : Canvas() {
        var color: Int? = null
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            if (right > left && bottom > top && paint.shader == null) color = paint.color
        }
    }

    private fun backing(): Int? {
        val panel = path.getOrNull(2) as? ViewGroup ?: return null
        val background = panel.background ?: return null
        if (background is ColorDrawable) return background.color
        if (background === lastBackground) return panelColor
        if (background.bounds.isEmpty) return null
        lastBackground = background
        panelColor = if (background.javaClass.name ==
            "com.autonavi.bundle.uitemplate.container.internal.BottomFormPanelDrawable") {
            runCatching { Fill().also(background::draw).color }
                .onFailure { Log.w(AmapHomeSearch.TAG, "Cannot resolve native panel fill", it) }.getOrNull()
        } else null
        return panelColor
    }

    fun bind(next: ViewGroup?) {
        if (map === next && next != null && path.isNotEmpty() && path.last().parent === next.parent &&
            (1 until path.size).all { path[it - 1].parent === path[it] }) return
        unbind()
        val root = next?.parent as? ViewGroup ?: return
        var view: View = header
        repeat(20) {
            path.add(view)
            val parent = view.parent as? ViewGroup ?: return
            if (parent === root) {
                if (root.indexOfChild(view) <= root.indexOfChild(next)) return
                map = next
                scenes.getOrPut(next) { ArrayList(2) }.add(WeakReference(this))
                return
            }
            view = parent
        }
    }

    fun unbind() {
        map?.let { key ->
            val entries = scenes[key] ?: return@let
            entries.removeAll { it.get() == null || it.get() === this }
            if (entries.isEmpty()) scenes.remove(key)
        }
        map = null
        lastBackground = null
        panelColor = null
        path.clear()
    }

    companion object {
        private val scenes = WeakHashMap<ViewGroup, MutableList<WeakReference<AmapHomeScene>>>()

        fun backingColor(map: ViewGroup, fallback: Int): Int? {
            val entries = scenes[map] ?: return null
            var active: AmapHomeScene? = null
            for (i in entries.indices) {
                val scene = entries[i].get() ?: continue
                if (!scene.header.isShown || scene.path.indices.any { scene.path[it].alpha <= 0f }) continue
                if (active != null) return fallback or Color.BLACK
                active = scene
            }
            return active?.let { (it.backing() ?: fallback) or Color.BLACK }
        }

        private fun append(view: View, depth: Int, entries: List<WeakReference<AmapHomeScene>>, result: MutableList<View>) {
            if (view.visibility != View.VISIBLE || view.alpha <= 0f || view is SurfaceView) return
            for (index in entries.indices) {
                val scene = entries[index].get() ?: continue
                val level = scene.path.lastIndex - depth
                if (level < 0 || scene.path[level] !== view || !scene.header.isShown) continue
                if (level == 0 || view !is ViewGroup || view.childCount > 64) return
                for (i in 0 until view.childCount) append(view.getChildAt(i), depth + 1, entries, result)
                return
            }
            result.add(view)
        }

        fun collect(map: ViewGroup, root: ViewGroup, start: Int, result: MutableList<View>) {
            val entries = scenes[map]
            for (i in start + 1 until root.childCount) {
                val child = root.getChildAt(i)
                if (entries != null) append(child, 0, entries, result)
                else if (child.visibility == View.VISIBLE && child !is SurfaceView) result.add(child)
            }
        }
    }
}

*/

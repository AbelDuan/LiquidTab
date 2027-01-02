package io.github.offlineglass.hook.adapters.amap

/* Archived: AMap only customizes the bottom navigation. See WORKSPACE.md.

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RenderNode
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene

/** The map is composited separately. Only retain native overlays and the
 * siblings painted BEFORE the header, in the container's coordinate space. */
internal class AmapSearchInput(private val container: ViewGroup) {
    private class Layer {
        var view: View? = null
        var node: RenderNode? = null
        val transform = Matrix()
    }

    private val layers = ArrayList<Layer>(6)
    private val inverse = Matrix()
    private val local = Matrix()
    private var count = 0
    private var changed = false
    private var revision = -1L
    private var missing = false

    fun sync(header: ViewGroup, widgets: View?): Boolean {
        val previous = count
        count = 0
        changed = false
        inverse.reset()
        container.transformMatrixToGlobal(inverse)
        if (inverse.invert(inverse) && SurfaceSafeScene.canReplay()) {
            widgets?.let { add(it) }
            val parent = header.parent as? ViewGroup
            val index = parent?.indexOfChild(header) ?: -1
            if (parent != null && index in 1..16) {
                for (i in 0 until index) add(parent.getChildAt(i))
            }
        }
        while (layers.size > count) layers.removeAt(layers.lastIndex)
        val next = SurfaceSafeScene.revision()
        if (revision != next) {
            revision = next
            changed = true
        }
        return changed || count != previous
    }

    private fun add(view: View) {
        if (!view.isShown || view.alpha <= 0f || view is SurfaceView || view.width <= 0 || view.height <= 0) return
        val parent = view.parent as? ViewGroup ?: return
        val layer = layers.getOrNull(count++) ?: Layer().also(layers::add)
        local.reset()
        parent.transformMatrixToGlobal(local)
        local.preTranslate(-parent.scrollX.toFloat(), -parent.scrollY.toFloat())
        local.setConcat(inverse, local)
        if (layer.view !== view || layer.transform != local) {
            layer.view = view
            layer.node = null
            layer.transform.set(local)
            changed = true
        }
        if (view.isDirty || (missing && layer.node == null && SurfaceSafeScene.retained(view) != null))
            changed = true
    }

    fun draw(canvas: Canvas) {
        if (count == 0) return
        val paths = SurfaceSafeScene.paths(container)
        var pending = false
        for (i in 0 until count) {
            val layer = layers[i]
            val view = layer.view ?: continue
            val node = SurfaceSafeScene.retained(view)
            layer.node = node
            if (node == null) {
                pending = true
                continue
            }
            val save = canvas.save()
            try {
                canvas.concat(layer.transform)
                SurfaceSafeScene.draw(canvas, view, node, paths)
            } finally { canvas.restoreToCount(save) }
        }
        if (pending && !missing) container.postInvalidateOnAnimation()
        missing = pending
    }

    fun clear() {
        layers.clear()
        count = 0
        missing = false
    }
}

*/

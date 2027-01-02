package io.github.offlineglass.hook.adapters.x

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RenderNode
import java.lang.reflect.Field

/** Reuse X's selected Haze sources. Never redraw or intercept recording of the page. */
internal class XReplyPageSource(private val bridge: XComposeBridge) {
    private val selection=requireNotNull(bridge.bindings.fields["hazeAreas"])
    private val recording=requireNotNull(bridge.bindings.fields["hazeAreaRecording"])
    private val layer=requireNotNull(bridge.bindings.methods["hazeAreaLayer"])
    private val areaType=layer.declaringClass
    private val coordinates=bridge.bindings.fields["hazeAreaCoordinate"]
        ?: bridge.fields(areaType).single { it.type==bridge.coordinateType }
    private val nativePaths=mutableMapOf<Class<*>,List<Field>?>()
    private var layerCount=0
    val diagnostic: String get()=if(layerCount==0) "awaiting native Haze areas" else "native Haze source layers=$layerCount"
    init {
        require(selection.declaringClass==bridge.drawMethod.declaringClass && selection.type==List::class.java)
        require(recording.declaringClass==areaType && recording.type==Boolean::class.javaPrimitiveType)
        require(coordinates.declaringClass==areaType && coordinates.type==bridge.coordinateType)
        require(layer.parameterCount==0 && layer.returnType.name.startsWith("androidx.compose.ui.graphics.layer."))
    }

    private fun nativeNode(graphicsLayer: Any): RenderNode? {
        val path=nativePaths.getOrPut(graphicsLayer.javaClass) {
            val found=mutableListOf<List<Field>>()
            // GraphicsLayer -> platform implementation -> hardware RenderNode.
            for(backend in bridge.fields(graphicsLayer.javaClass)) {
                if(!backend.type.name.startsWith("androidx.compose.ui.graphics.layer.")) continue
                val value=backend.get(graphicsLayer) ?: continue
                for(node in bridge.fields(value.javaClass)) if(node.type==RenderNode::class.java) found+=listOf(backend,node)
            }
            found.singleOrNull()
        } ?: return null
        val backend=path[0].get(graphicsLayer) ?: return null
        return path[1].get(backend) as? RenderNode
    }
    data class Input(val node: RenderNode,val transform: Matrix)
    private val scratch=Matrix()
    fun resolve(consumer: Any,coordinate: Any,previous: List<Input>?): List<Input>? {
        if(!selection.declaringClass.isInstance(consumer)) return null
        val selected=selection.get(consumer) as? List<*> ?: return null
        if(selected.isEmpty() || selected.size>32) return null
        var updated=if(previous?.size==selected.size) null else ArrayList<Input>(selected.size)
        for(i in selected.indices) {
            val area=selected[i]
            if(area==null || !areaType.isInstance(area) || recording.getBoolean(area)) return null
            val position=coordinates.get(area) ?: return null
            if(!bridge.hasBounds(position)) return null
            val graphicsLayer=layer.invoke(area) ?: return null
            val node=nativeNode(graphicsLayer) ?: return null
            if(!node.hasDisplayList()) return null
            bridge.transform(position,coordinate,scratch)
            // Only immutable snapshots may be retained by the front RenderNode.
            // Keep sampling the live layer, including video and IME movement.
            val old=previous?.getOrNull(i)
            if(old!=null && old.node===node && old.transform==scratch) {
                updated?.add(old)
            } else {
                val next=updated ?: ArrayList<Input>(selected.size).also { list ->
                    for(j in 0 until i) list.add(requireNotNull(previous)[j])
                    updated=list
                }
                next.add(Input(node,Matrix(scratch)))
            }
        }
        layerCount=selected.size
        return updated ?: previous
    }
    fun draw(canvas: Canvas,inputs: List<Input>,padding: Float) {
        for(input in inputs) {
            val save=canvas.save()
            try {
                canvas.translate(padding,padding)
                canvas.concat(input.transform)
                canvas.drawRenderNode(input.node)
            } finally { canvas.restoreToCount(save) }
        }
    }
    fun clear() { nativePaths.clear();layerCount=0 }
}

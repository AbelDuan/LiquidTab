package io.github.offlineglass.hook.adapters.mi_gallery

import android.graphics.*
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.BottomBarIndicatorStyle
import kotlin.math.ceil

/** Same resting optical finish as the shared selected pill; small local nodes. */
internal class GalleryIndicatorFinish {
    private val shade = RenderNode("Gallery-indicator-shade")
    private val caustics = RenderNode("Gallery-indicator-caustics")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val local = RectF()
    private val path = Path()
    private var key: List<Any>? = null
    fun draw(canvas: Canvas, bounds: RectF, density: Float, dark: Boolean, curve: Float) {
        val padding = ceil(4*density).toInt()
        val w = ceil(bounds.width()).toInt()+padding*2
        val h = ceil(bounds.height()).toInt()+padding*2
        val signature = listOf(bounds.width(), bounds.height(), density, dark, curve)
        if (key != signature) {
            local.set(padding.toFloat(), padding.toFloat(), padding+bounds.width(), padding+bounds.height())
            path.setBottomBarSquircle(local, bounds.height()/2, curve)
            shade.setPosition(0,0,w,h)
            val shadowCanvas = shade.beginRecording(w,h)
            paint.blendMode = BlendMode.SRC_OVER
            paint.color = Color.argb((BottomBarIndicatorStyle.idleShadeAlpha(dark)*255).toInt(),0,0,0)
            shadowCanvas.drawPath(path, paint)
            shade.endRecording()
            shade.setRenderEffect(RenderEffect.createBlurEffect(.55f*density,.55f*density,Shader.TileMode.CLAMP))
            caustics.setPosition(0,0,w,h)
            val lights = caustics.beginRecording(w,h)
            paint.blendMode = BlendMode.PLUS
            paint.color = Color.argb((BottomBarIndicatorStyle.idleBlueAlpha(dark)*255).toInt(),100,200,255)
            path.offset(-.25f*density,-.15f*density)
            lights.drawPath(path,paint)
            path.setBottomBarSquircle(local,bounds.height()/2,curve)
            path.offset(.225f*density,-.075f*density)
            paint.color = Color.argb((BottomBarIndicatorStyle.idlePinkAlpha(dark)*255).toInt(),255,160,216)
            lights.drawPath(path,paint)
            caustics.endRecording()
            caustics.setRenderEffect(RenderEffect.createBlurEffect(.3f*density,.3f*density,Shader.TileMode.CLAMP))
            key = signature
        }
        path.setBottomBarSquircle(bounds,bounds.height()/2,curve)
        val save=canvas.save()
        canvas.clipPath(path)
        paint.blendMode=BlendMode.PLUS
        paint.color=Color.argb((BottomBarIndicatorStyle.idleLiftAlpha(dark)*255).toInt(),255,255,255)
        canvas.drawPath(path,paint)
        paint.blendMode=null
        canvas.translate(bounds.left-padding,bounds.top-padding)
        canvas.drawRenderNode(shade)
        canvas.drawRenderNode(caustics)
        canvas.restoreToCount(save)
    }
}

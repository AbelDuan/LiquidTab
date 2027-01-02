package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.glasmio.GlasmioControls

/** A small, retained backdrop for the glass thumb. No editor screenshots or frame loop. */
internal class ModeSelector(
    context: Context,
    initial: Mode,
    select: (Mode) -> Unit,
    pause: () -> Unit
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val optics = GlasmioControls()
    private val glass = GlassConfig(glassmioEnabled = true, liquidGlassEnabled = true)
    private val rail = RenderNode("Wallpaper mode rail")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = arrayOf(RectF())
    private var progress = initial.ordinal.toFloat()
    private var animation: ValueAnimator? = null
    private var fallback = false

    init {
        isSaveEnabled = false
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setWillNotDraw(false)
        for (mode in Mode.entries) {
            addView(TextView(context).apply {
                text = if (mode == Mode.LIGHT) "浅色模式" else "深色模式"
                gravity = Gravity.CENTER
                isSingleLine = true
                isSaveEnabled = false
                includeFontPadding = false
                setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_DIP)
                setOnClickListener { select(mode) }
                setOnLongClickListener { pause(); true }
            }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        update(initial, false)
    }

    fun update(mode: Mode, busy: Boolean) {
        alpha = if (busy) .55f else 1f
        for (i in 0 until childCount) {
            (getChildAt(i) as TextView).apply {
                isEnabled = !busy
                isSelected = i == mode.ordinal
                setTextColor(if (isSelected) -1 else 0xffc3c3ca.toInt())
                paint.isFakeBoldText = isSelected
            }
        }
        val target = mode.ordinal.toFloat()
        if (busy || progress == target) return
        animation?.cancel()
        animation = ValueAnimator.ofFloat(progress, target).apply {
            duration = 190L
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun background(canvas: Canvas) {
        val radius = height / 2f
        paint.color = 0xff333336.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        background(canvas)
        val pad = 1.6f * density
        val left = pad + (width / 2f - pad) * progress
        val thumb = bounds[0]
        thumb.set(left, pad, left + width / 2f - pad, height - pad)
        val radius = thumb.height() / 2
        paint.color = 0xff626268.toInt()
        canvas.drawRoundRect(thumb, radius, radius, paint)
        if (fallback || !canvas.isHardwareAccelerated) return
        runCatching {
            if (!rail.hasDisplayList() || rail.width != width || rail.height != height) {
                rail.setPosition(0, 0, width, height)
                val c = rail.beginRecording()
                try { background(c) } finally { rail.endRecording() }
            }
            optics.draw(this, canvas, glass, true, rail, 0f, 0f, width, height,
                boxes = bounds, tint = 0x45ffffff, signature = width.toLong() * 4096 + height)
        }.onFailure { fallback = true; runCatching { optics.release() } }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        runCatching { optics.release() }
        rail.discardDisplayList()
        super.onDetachedFromWindow()
    }
}

package io.github.offlineglass.hook.adapters.wechat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/**
 * Unread-count badge layer for one WeChat glass host.
 *
 * It is a sibling above the host in the host's parent and spans the parent,
 * so neither the host's bounds nor the selection foreground clip can crop or
 * tint the badge. Positions are supplied in host-local coordinates; the host's
 * transform is applied here so the badges follow the capsule during motion.
 */
internal class WeChatBadgeOverlay(context: Context, host: View) : View(context) {
    data class Badge(
        val centerX: Float,
        val centerY: Float,
        val radius: Float,
        val text: String,
        val textSize: Float,
    )

    private val hostRef = WeakReference(host)
    private var badges: List<Badge> = emptyList()
    private var lastTransformSignature = Long.MIN_VALUE
    private var lastDrawLog: String? = null
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
    }

    var badgeEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var observed: ViewTreeObserver? = null
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncWithHost()
        true
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val observer = viewTreeObserver
        observed = observer
        observer.addOnPreDrawListener(preDrawListener)
        syncWithHost()
    }

    override fun onDetachedFromWindow() {
        observed?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
        observed = null
        super.onDetachedFromWindow()
    }

    fun setBadges(next: List<Badge>) {
        if (badges == next) return
        badges = next
        invalidate()
    }

    private fun syncWithHost() {
        val host = hostRef.get()
        val parent = parent as? ViewGroup
        if (host == null || parent == null || host.parent !== parent) {
            if (visibility != INVISIBLE) visibility = INVISIBLE
            return
        }
        val visible = badgeEnabled && host.isShown && host.visibility == VISIBLE && host.alpha > 0.001f
        val wanted = if (visible) VISIBLE else INVISIBLE
        if (visibility != wanted) visibility = wanted
        if (alpha != host.alpha) alpha = host.alpha
        if (visible && parent.indexOfChild(this) < parent.indexOfChild(host)) {
            parent.bringChildToFront(this)
        }
        val signature = transformSignature(host)
        if (signature != lastTransformSignature) {
            lastTransformSignature = signature
            invalidate()
        }
    }

    private fun transformSignature(host: View): Long {
        var hash = 1125899906842597L
        fun mix(value: Long) {
            hash = 31L * hash + value
        }
        mix(host.left.toLong())
        mix(host.top.toLong())
        mix(host.width.toLong())
        mix(host.height.toLong())
        mix(java.lang.Float.floatToIntBits(host.translationX).toLong())
        mix(java.lang.Float.floatToIntBits(host.translationY).toLong())
        mix(java.lang.Float.floatToIntBits(host.scaleX).toLong())
        mix(java.lang.Float.floatToIntBits(host.scaleY).toLong())
        mix(java.lang.Float.floatToIntBits(host.pivotX).toLong())
        mix(java.lang.Float.floatToIntBits(host.pivotY).toLong())
        mix(java.lang.Float.floatToIntBits(host.rotation).toLong())
        mix(java.lang.Float.floatToIntBits(host.alpha).toLong())
        return hash
    }

    override fun onDraw(canvas: Canvas) {
        val host = hostRef.get() ?: return
        val parentView = parent as? ViewGroup ?: return
        if (!badgeEnabled || !host.isShown || host.visibility != VISIBLE || host.alpha <= 0.001f) return
        if (host.parent !== parentView || badges.isEmpty()) return
        val drawKey = "draw host=${host.left},${host.top} ${host.width}x${host.height} alpha=${host.alpha} " +
            "badges=$badges"
        if (drawKey != lastDrawLog) {
            lastDrawLog = drawKey
            android.util.Log.i("LiquidTabWeChatTop", drawKey)
        }
        canvas.save()
        // Canvas origin is this overlay's own top-left, which may be inset by
        // the parent's padding; convert the sibling host's position into it.
        canvas.translate((host.left - left).toFloat(), (host.top - top).toFloat())
        canvas.concat(host.matrix)
        for (badge in badges) {
            canvas.drawCircle(badge.centerX, badge.centerY, badge.radius, circlePaint)
            textPaint.textSize = badge.textSize
            val width = textPaint.measureText(badge.text)
            val metrics = textPaint.fontMetrics
            val baseline = badge.centerY - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(badge.text, badge.centerX - width / 2f, baseline, textPaint)
        }
        canvas.restore()
    }

    companion object {
        /** Full-parent overlay parameters; the parent is the launcher content FrameLayout. */
        fun layoutParams(parent: ViewGroup): ViewGroup.LayoutParams =
            if (parent is FrameLayout) {
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            } else {
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
    }
}

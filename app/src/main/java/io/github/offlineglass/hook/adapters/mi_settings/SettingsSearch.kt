package io.github.offlineglass.hook.adapters.mi_settings

import android.content.res.Configuration
import android.graphics.*
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.widget.FrameLayout
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.glassHostHeightPx
import io.github.offlineglass.hook.globalGlassBottomGapPx
import io.github.offlineglass.hook.scaleBottomBarMarginPx
import io.github.offlineglass.hook.glasmio.GlasmioControls
import io.github.offlineglass.hook.glasmio.GlasmioLiveSource
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene
import io.github.offlineglass.hook.adapters.xhs.XhsGlassFace
import io.github.offlineglass.rendering.*
import kotlin.math.roundToInt

/** A sibling of the native page, never part of the list's sampled display list.
 * Settings retains its search listener, policy checks, action mode and IME. */
internal class SettingsSearch(
    private val decor: ViewGroup, private val list: ViewGroup, private val anchor: Anchor,
) : FrameLayout(decor.context), AdapterOwnedOverlay {
    class Anchor(val header: ViewGroup, val input: TextView, val mode: SettingsSearchMode?)
    private val oldVisibility = anchor.header.visibility
    private var nativeBottom = list.paddingBottom
    private var appliedBottom = -1
    private val nativeClip = list.clipToPadding
    private val box = RectF()
    // The normal path uses the Glasmio navigation filter directly. Only build
    // a Compose toolbar if the renderer doesn't expose the native atlas.
    private var glass: SettingsSearchGlass? = null
    private var fallback: Fallback? = null
    private var useFallback = false
    private val mode = anchor.mode
    private var progress = 0f
    private var preview: io.github.offlineglass.config.GlasmioFace? = null
    private var preparing = false
    private var firstDraw: String? = null
    private inner class Fallback {
        val source = GlasmioLiveSource(list)
        val face = SettingsSearchFace()
        val controls = GlasmioControls { face.Content(it) }
        val results = mode?.let { page ->
            GlasmioLiveSource(page.results).apply { observeList(page.history); observeList(page.items) }
        }
        fun close() { controls.release(); source.release(); results?.release() }
    }
    private fun releaseGlass() {
        glass?.close()
        glass = null
        fallback?.close()
        fallback = null
    }
    private val morph = SettingsCardLayout.Spring()
    private val lift = SettingsCardLayout.Spring()
    private var lastTime = 0L
    private var toolbar = false
    private var editing = false
    private var imeFrame: Int? = null
    private val imeType = WindowInsets.Type.ime()
    private var imeRun: WindowInsetsAnimation? = null
    private val imeCallback = object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        override fun onPrepare(animation: WindowInsetsAnimation) {
            if (animation.typeMask and imeType == 0) return
            imeRun = animation
            imeFrame = rootWindowInsets?.getInsets(imeType)?.bottom
        }
        override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets {
            if (imeRun != null) imeFrame = insets.getInsets(imeType).bottom
            return insets
        }
        override fun onEnd(animation: WindowInsetsAnimation) {
            if (imeRun !== animation) return
            imeRun = null
            imeFrame = null
            invalidate()
        }
    }
    private val here = IntArray(2)
    private val there = IntArray(2)
    private var scene: RenderNode? = null
    private var dx = 0f
    private var dy = 0f
    private var revision = 0L
    private var config: GlassConfig? = null
    private var dark = false
    private val d get() = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val homeShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val sample = RenderNode("Settings search backdrop")
    private val lens by lazy { PostureGlass.shader(KYANT_LENS_SHADER, flowing = false) }
    private var opticalFailure = false
    private val label = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setPaddingRelative((46*d).roundToInt(), 0, (18*d).roundToInt(), 0)
        isFocusable = true
        setOnClickListener {
            if (valid() && list.isShown && anchor.header.isEnabled && anchor.header.hasOnClickListeners()) {
                anchor.header.performClick()
                mode?.update(list.isShown, true)?.finishMotion()
                invalidate()
            }
        }
    }

    init {
        setWillNotDraw(false)
        isTransitionGroup = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        if (mode != null) setWindowInsetsAnimationCallback(imeCallback)
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun valid() = anchor.header.isAttachedToWindow && anchor.input.isAttachedToWindow &&
        anchor.header.parent === list.parent?.parent && list.rootView === decor.rootView && mode?.valid() != false

    private var side = 0
    private var bar = 0
    private var inset = 0
    private var gap = 0
    private var pad = 0

    /** Join the same measurement as the native list, even if it has no rows yet. */
    fun prepare(next: GlassConfig): Boolean {
        val owner = mode?.host ?: return false
        if (owner.javaClass != FrameLayout::class.java || owner.isInLayout ||
            owner.rootView !== decor.rootView || list.rootView !== decor.rootView ||
            anchor.header.parent !== list.parent?.parent || anchor.header.parent?.parent !== owner ||
            !anchor.header.hasOnClickListeners() || list.visibility != VISIBLE) return false
        geometry(next)
        preparing = !owner.isLaidOut
        return parent === owner
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // MIUIX derives the list's top from header visibility during layout,
        // after FrameLayout has measured both children. No guessed window size.
        if (preparing && valid() && list.isShown && measuredWidth > 2 * side &&
            measuredHeight == bar + 2 * pad && label.measuredWidth > 0 && label.measuredHeight > 0) {
            preparing = false
            if (anchor.header.visibility == VISIBLE) anchor.header.visibility = GONE
        }
    }

    private fun geometry(next: GlassConfig) {
        side = SettingsCardLayout.searchMargin(globalGlassBottomGapPx(decor))
        bar = SettingsCardLayout.searchHeight(d)
        inset = SettingsCardLayout.searchInset(glassHostHeightPx(d, next), bar)
        gap = scaleBottomBarMarginPx(side, next.bottomBarMarginPercent) + inset
        // Room for exterior light. The transparent area does not handle taps.
        pad = minOf(side, gap, (16*d).roundToInt())
        if (parent == null) {
            (mode?.host ?: decor).addView(this, LayoutParams(LayoutParams.MATCH_PARENT, bar + pad * 2, Gravity.BOTTOM)
                .apply { bottomMargin = gap - pad })
        }
        val lp = layoutParams as LayoutParams
        if (lp.height != bar + 2 * pad || lp.bottomMargin != gap - pad) {
            lp.height = bar + 2 * pad
            lp.bottomMargin = gap - pad
            requestLayout()
        }
        val child = label.layoutParams as LayoutParams
        if (child.leftMargin != side || child.topMargin != pad) {
            child.setMargins(side, pad, side, pad)
            label.requestLayout()
        }
        if (list.paddingBottom != appliedBottom) nativeBottom = list.paddingBottom
        appliedBottom = SettingsCardLayout.clearance(nativeBottom, gap, bar, (12*d).roundToInt())
        if (list.clipToPadding) list.clipToPadding = false
        if (list.paddingBottom != appliedBottom)
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, appliedBottom)
        val hint = anchor.input.hint?.takeIf { it.isNotBlank() } ?: anchor.input.text
        if (!TextUtils.equals(label.text, hint)) label.text = hint
    }

    fun sync(next: GlassConfig, layout: Boolean) {
        if (!valid()) return
        val home = list.isShown
        val editor = mode?.update(home, layout)
        editor?.finishMotion()
        val visible = (home && list.width > 0 && list.height > 0) || editor != null
        if (!visible) {
            if (visibility != GONE) visibility = GONE
            PostureGlass.track(this, false)
            return
        }
        if (visibility != VISIBLE) visibility = VISIBLE
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val changed = config != next || dark != night
        if (layout || changed || parent == null) geometry(next)
        val lp = layoutParams as LayoutParams
        if (changed) {
            dark = night
            config = next
            label.setTextColor(if (dark) 0xffededf2.toInt() else 0xff444449.toInt())
            label.textSize = 17f
            opticalFailure = false
            if (!next.glassmioEnabled || next.solidBarEnabled || !next.liquidGlassEnabled) releaseGlass()
            else {
                XhsGlassFace.commit(next.glasmioFace)
                XhsGlassFace.listen(context)
            }
            PostureGlass.track(this, next.postureEffectsEnabled && next.liquidGlassEnabled &&
                !next.solidBarEnabled && !next.glassmioEnabled)
        }
        // A late configuration or a replaced list may miss measure. Only a
        // standard FrameLayout with a known bottom-aligned match-parent child
        // can be primed safely. Do not hide the native field before handoff.
        if (!isLaidOut && isAttachedToWindow) {
            val owner = parent as? FrameLayout
            if (owner != null && owner.javaClass == FrameLayout::class.java && owner.isLaidOut &&
                !owner.isInLayout && lp.width == LayoutParams.MATCH_PARENT && lp.height > 0 &&
                lp.gravity == Gravity.BOTTOM && owner.foreground?.getPadding(Rect()) != true) {
                val left = owner.paddingLeft + lp.leftMargin
                val right = owner.width - owner.paddingRight - lp.rightMargin
                val bottom = owner.height - owner.paddingBottom - lp.bottomMargin
                if (right - left > 2 * side && bottom >= owner.paddingTop + lp.height) {
                    measure(MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY))
                    this.layout(left, bottom - lp.height, right, bottom)
                }
            }
        }
        if (width <= 2 * side || height <= 0) return
        preparing = false
        if (anchor.header.visibility != GONE) hideHeader(home)
        val active = editor != null && !home
        val now = android.os.SystemClock.uptimeMillis()
        val dt = ((now - lastTime).coerceIn(0L, 48L)) * .001f
        lastTime = now
        val animate = android.animation.ValueAnimator.areAnimatorsEnabled()
        val goal = if (active) 1f else 0f
        if (!animate) morph.snap(goal)
        // All toolbar channels are fully revealed by .8. Avoid recomposing
        // or sampling unchanged glass for the invisible tail of the spring.
        if (morph.step(goal, dt) && ((active && morph.value >= .8f) || (!active && morph.value <= .1f)))
            morph.snap(goal)
        val moving = morph.value != goal
        val progress = morph.value.coerceIn(0f, 1f)
        val useToolbar = active || progress > 0f
        val ime = if (useToolbar || lift.value > 0f) rootWindowInsets?.getInsets(imeType)?.bottom ?: 0 else 0
        val spacing = (8*d).roundToInt() + inset
        val target = if (active) SettingsCardLayout.keyboardLift(ime, gap, spacing).toFloat() else 0f
        val frame = imeFrame
        val lifting = when {
            !animate -> { lift.snap(target); false }
            frame != null && (active || lift.value > 0f) -> {
                lift.snap(SettingsCardLayout.keyboardLift(frame, gap, spacing).toFloat())
                false
            }
            else -> lift.step(target, dt, 28f)
        }
        if (moving || lifting) postInvalidateOnAnimation()
        translationY = -lift.value
        val oldToolbar = toolbar
        val wasEditing = editing
        toolbar = useToolbar
        editing = active
        val reveal = ((progress - .1f) / .35f).coerceIn(0f, 1f)
        label.alpha = 1f - reveal
        if (wasEditing != active) label.importantForAccessibility =
            if (active) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val backdrop = if (active) mode.results else list
        val input = if (next.solidBarEnabled) null else SurfaceSafeScene.retained(backdrop)
        backdrop.getLocationInWindow(there)
        getLocationInWindow(here)
        val x = there[0] - here[0] - backdrop.x
        val y = there[1] - here[1] - backdrop.y
        if (editor != null) {
            editor.position(here[0] + side, here[1] + pad, width - 2 * side, bar, progress,
                gap + target.roundToInt() + bar + (12*d).roundToInt(), layout)
        }
        val resize = box.left != side.toFloat() || box.right != (width - side).toFloat() ||
            box.top != pad.toFloat() || box.height() != bar.toFloat()
        if (resize) {
            homeShadow.setShadowLayer(5f * d, 0f, 1.5f * d, 0x1c000000)
            box.set(side.toFloat(), pad.toFloat(), (width - side).toFloat(), (pad + bar).toFloat())
            path.rewind()
            path.addRoundRect(box, bar / 2f, bar / 2f, Path.Direction.CW)
        }
        val currentFace = if (next.activeGlasmioFace != null) XhsGlassFace.face else null
        val sceneChanged = resize || changed || scene !== input || dx != x || dy != y || preview != currentFace
        if (sceneChanged || oldToolbar != toolbar || this.progress != progress) {
            preview = currentFace
            this.progress = progress
            scene = input
            dx = x
            dy = y
            if (sceneChanged) revision++
            invalidate()
        }
    }

    // A late provider reply can arrive after MIUIX's first onLayout. Reapply
    // its current scroll position only for that handoff, never reset a gesture.
    private fun hideHeader(home: Boolean) {
        val header = anchor.header
        val nested = header.parent as? ViewGroup
        val late = home && header.visibility == VISIBLE && header.height > 0 &&
            nested != null && nested.isLaidOut && !nested.isInLayout &&
            (list.parent as? View)?.top == header.bottom && !list.canScrollVertically(-1)
        header.visibility = GONE
        if (!late) return
        runCatching {
            val type = nested.javaClass
            val read = type.getMethod("getScrollingProgress")
            val apply = type.getMethod("updateScrollingProgressImmediately", Integer.TYPE)
            require(read.returnType == Integer.TYPE && apply.returnType == Void.TYPE &&
                type.getMethod("getHeaderViewVisible").invoke(nested) == false)
            apply.invoke(nested, read.invoke(nested))
        }.onFailure { Log.w("LiquidTabSettings", "Waiting for native header layout", it) }
    }

    private fun drawGlasmio(canvas: Canvas, cfg: GlassConfig, input: RenderNode): Boolean {
        if (cfg.activeGlasmioFace == null) return false
        if (!useFallback) {
            runCatching {
                val current = glass ?: SettingsSearchGlass(d).also { glass = it }
                current.draw(canvas, box, input, dx, dy, dark, progress, layoutDirection == LAYOUT_DIRECTION_RTL)
                return true
            }.onFailure {
                useFallback = true
                releaseGlass()
                Log.w("LiquidTabSettings", "Using composed search material", it)
            }
        }
        val renderer = fallback ?: Fallback().also { fallback = it }
        with(renderer.face) {
            left = side
            top = pad
            width = this@SettingsSearch.width - 2 * side
            height = bar
            progress = this@SettingsSearch.progress
        }
        return renderer.controls.draw(this, canvas, cfg, dark, input, dx, dy, width, height,
            signature = revision, liveSource = if (editing) renderer.results else renderer.source)
    }

    override fun toString(): String {
        val info = firstDraw
        return if (info == null) super.toString() else super.toString() + info
    }

    override fun onDraw(canvas: Canvas) {
        val cfg = config ?: return
        if (box.isEmpty) return
        // Keep the translucent lens clear and never bridge the editor's cancel slot.
        if (!dark && !toolbar) {
            val outer = canvas.save()
            canvas.clipOutPath(path)
            canvas.drawPath(path, homeShadow)
            canvas.restoreToCount(outer)
        }
        val save = canvas.save()
        var nativeToolbar = false
        try {
            // The preceding sibling records its first display list between
            // pre-draw and here. Consume that frame without an extra traversal.
            if (scene == null && !cfg.solidBarEnabled && canvas.isHardwareAccelerated) {
                val backdrop = if (editing) mode?.results else list
                if (backdrop != null && backdrop.isShown && backdrop.rootView === rootView)
                    scene = SurfaceSafeScene.retained(backdrop)
            }
            val input = scene
            if (!opticalFailure && canvas.isHardwareAccelerated && input != null && !cfg.solidBarEnabled) {
                nativeToolbar = drawGlasmio(canvas, cfg, input)
                if (!nativeToolbar) drawLens(canvas, cfg)
            } else flat(canvas, cfg)
        } catch (error: Throwable) {
            opticalFailure = true
            Log.w("LiquidTabSettings", "Settings search material unavailable", error)
            flat(canvas, cfg)
        } finally { canvas.restoreToCount(save) }
        if (io.github.offlineglass.BuildConfig.DEBUG && firstDraw == null)
            firstDraw = " firstHeader=${anchor.header.visibility} firstListTop=${(list.parent as? View)?.top}" +
                " firstGlass=${nativeToolbar && !useFallback} firstRows=${list.childCount}"
        if (nativeToolbar) return
        paint.style = Paint.Style.FILL
        if (label.isPressed) {
            paint.color = if (dark) 0x21ffffff else 0x14000000
            canvas.drawPath(path, paint)
        }
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) box.right - 26*d else box.left + 26*d
        val y = box.centerY()
        paint.color = label.currentTextColor
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 2f*d
        if (toolbar) {
            val center = if (layoutDirection == LAYOUT_DIRECTION_RTL) box.left + box.height()/2 else box.right - box.height()/2
            val offset = 7*d*SettingsCardLayout.cancelReveal(progress)
            if (offset > 0f) {
                canvas.drawLine(center - offset, y - offset, center + offset, y + offset, paint)
                canvas.drawLine(center - offset, y + offset, center + offset, y - offset, paint)
            }
        }
        canvas.drawCircle(x - d, y - d, 7f*d, paint)
        canvas.drawLine(x + 4*d, y + 4*d, x + 9*d, y + 9*d, paint)
        paint.style = Paint.Style.FILL
    }

    private fun flat(canvas: Canvas, cfg: GlassConfig) {
        FlatGlassSurface.draw(canvas, path, paint, if (dark) 0xff29292d.toInt() else Color.WHITE,
            dark, d, cfg.outlineEnabled)
    }

    private fun drawLens(canvas: Canvas, cfg: GlassConfig) {
        val input = scene ?: return flat(canvas, cfg)
        val radius = box.height() * .5f
        sample.setPosition(0, 0, width, height)
        val c = sample.beginRecording(width, height)
        try {
            c.drawColor(if (dark) 0xff17171a.toInt() else Color.WHITE)
            c.translate(dx, dy)
            c.drawRenderNode(input)
        } finally { sample.endRecording() }
        val blur = NativeBackdropBlur.effect(cfg.blurRadius * d)
        val effect = if (cfg.liquidGlassEnabled) {
            lens.setFloatUniform("size", box.width(), box.height())
            lens.setFloatUniform("offset", -box.left, -box.top)
            lens.setFloatUniform("cornerRadii", radius, radius, radius, radius)
            lens.setFloatUniform("refractionHeight", minOf(radius, 12*d))
            lens.setFloatUniform("refractionAmount", -24*d*cfg.refractionScale)
            lens.setFloatUniform("depthEffect", 0f)
            PostureGlass.sync(lens, this, cfg.postureEffectsEnabled, cfg.liquidViscosity,
                cfg.flowHorizontalStrength, cfg.flowVerticalStrength)
            RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"), blur)
        } else blur
        sample.setRenderEffect(effect)
        paint.color = if (dark) 0x18ffffff else 0x10000000
        paint.setShadowLayer(9*d, 0f, 2*d, if (dark) 0x38ffffff else 0x49000000)
        canvas.drawPath(path, paint)
        paint.clearShadowLayer()
        canvas.clipPath(path)
        canvas.drawRenderNode(sample)
        paint.color = cfg.surfaceTintColor(dark)
        canvas.drawPath(path, paint)
        if (cfg.outlineEnabled) FlatGlassSurface.outline(canvas, path, paint, dark, d)
    }

    fun close() {
        setWindowInsetsAnimationCallback(null)
        mode?.close()
        preparing = false
        if (anchor.header.visibility == GONE) anchor.header.visibility = oldVisibility
        if (list.paddingBottom == appliedBottom)
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, nativeBottom)
        list.clipToPadding = nativeClip
        PostureGlass.track(this, false)
        releaseGlass()
        sample.discardDisplayList()
        (parent as? ViewGroup)?.removeView(this)
    }
}

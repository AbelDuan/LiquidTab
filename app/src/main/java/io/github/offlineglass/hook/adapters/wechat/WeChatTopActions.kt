package io.github.offlineglass.hook.adapters.wechat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.topbar.TopBarMaterialPolicy
import io.github.offlineglass.hook.topbar.TopBarRole
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

/** One material under the original launcher actions. Native icons, badges and hit targets remain in place. */
internal class WeChatTopActions(container: FrameLayout, toolbar: ViewGroup, pager: View) {
    private val container = WeakReference(container)
    private val toolbar = WeakReference(toolbar)
    private val pager = WeakReference(pager)
    private val headerToGlobal = Matrix()
    private val globalToHeader = Matrix()
    private val iconToGlobal = Matrix()
    private val iconCenter = FloatArray(2)
    private var binding: Binding? = null
    private var layer = WeakReference<ActionLayer>(null)
    private var nextDiscovery = 0L
    private var returningFromProfile = false
    private var loggedUpdate = false
    private var diagnosticDumps = 0
    private var lastDiagnosticAt = 0L
    private var lastShowBackground: Boolean? = null
    private var lastToolbarWidth = -1
    private var lastToolbarHeight = -1
    private var lastHeaderWidth = -1
    private var lastHeaderHeight = -1

    fun update(config: GlassConfig?, launcherPage: Int?, showBackground: Boolean, headerColor: Int) {
        if (config == null || !config.enabled) {
            dispose()
            return
        }
        val header = container.get() ?: return
        val toolbar = toolbar.get() ?: return
        val pager = pager.get() ?: return
        if (!loggedUpdate) {
            loggedUpdate = true
            android.util.Log.i(TAG, "update page=$launcherPage background=$showBackground " +
                "toolbarShown=${toolbar.isShown} header=${header.javaClass.name} toolbar=${toolbar.javaClass.name}")
        }
        if (launcherPage == 3) returningFromProfile = true
        if (!toolbar.isShown || launcherPage !in 0..2) {
            layer.get()?.hide(immediately = launcherPage == 3)
            return
        }
        if (toolbar.width != lastToolbarWidth || toolbar.height != lastToolbarHeight ||
            header.width != lastHeaderWidth || header.height != lastHeaderHeight) {
            lastToolbarWidth = toolbar.width
            lastToolbarHeight = toolbar.height
            lastHeaderWidth = header.width
            lastHeaderHeight = header.height
            binding = null
            android.util.Log.i(TAG, "rebind header=${header.width}x${header.height} " +
                "toolbar=${toolbar.width}x${toolbar.height}")
        }

        val actions = binding?.takeIf { it.valid(toolbar) } ?: run {
            val now = android.os.SystemClock.uptimeMillis()
            if (now < nextDiscovery) return
            nextDiscovery = now + 200L
            findActions(toolbar).also { binding = it }
        }
        if (actions == null) {
            val now = android.os.SystemClock.uptimeMillis()
            if (diagnosticDumps < 2 && now >= lastDiagnosticAt) {
                diagnosticDumps++
                lastDiagnosticAt = now + 1_500L
                logTree("findActions=null", toolbar)
            }
            layer.get()?.hide()
            return
        }

        var firstX = Int.MAX_VALUE
        var lastX = Int.MIN_VALUE
        var centerY = 0
        var pressed = false
        var visibleCount = 0
        var nativeAlpha = 0f
        headerToGlobal.reset()
        header.transformMatrixToGlobal(headerToGlobal)
        if (!headerToGlobal.invert(globalToHeader)) return
        for (action in actions.items) {
            val target = action.target.get() ?: continue
            val icon = action.icon.get() ?: continue
            if (!target.isShown || target.alpha <= .01f || !icon.isShown || icon.alpha <= .01f || icon.width == 0) continue
            iconToGlobal.reset()
            icon.transformMatrixToGlobal(iconToGlobal)
            iconCenter[0] = icon.width / 2f
            iconCenter[1] = icon.height / 2f
            iconToGlobal.mapPoints(iconCenter)
            globalToHeader.mapPoints(iconCenter)
            val x = iconCenter[0].roundToInt()
            firstX = minOf(firstX, x)
            lastX = maxOf(lastX, x)
            centerY = iconCenter[1].roundToInt()
            nativeAlpha = maxOf(nativeAlpha, actionOpacity(icon, header))
            visibleCount++
            pressed = pressed || target.isPressed
        }
        if (lastX < firstX || header.width <= 0 || header.height <= 0) {
            layer.get()?.hide()
            return
        }

        val side = (MATERIAL.heightDp * header.resources.displayMetrics.density).roundToInt()
            .coerceAtMost(header.height)
        val box = Box(firstX - side / 2, centerY - side / 2, lastX - firstX + side, side, nativeAlpha)
        val showTint = showBackground && launcherPage != 2
        val current = layer.get()?.takeIf { it.parent === header } ?: ActionLayer(header, pager, config, showBackground, showTint).also {
            layer = WeakReference(it)
            header.addView(it, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        if (lastShowBackground != showBackground) {
            lastShowBackground = showBackground
            android.util.Log.i(TAG, "box page=$launcherPage count=$visibleCount background=$showBackground " +
                "x=${box.x} y=${box.y} w=${box.width} h=${box.height} alpha=$nativeAlpha")
        }
        current.update(
            config, box, visibleCount, pressed, showBackground, showTint, headerColor,
            immediately = returningFromProfile,
        )
        returningFromProfile = false
    }

    private fun logTree(label: String, root: View) {
        val lines = ArrayList<String>()
        fun walk(view: View, depth: Int) {
            if (lines.size >= 90) return
            val id = if (view.id == View.NO_ID) "" else runCatching {
                view.resources.getResourceEntryName(view.id)
            }.getOrDefault("#${view.id}")
            lines.add("  ".repeat(depth) + "${view.javaClass.name} id=$id ${view.width}x${view.height} " +
                "vis=${view.visibility} click=${view.isClickable} listeners=${view.hasOnClickListeners()} " +
                "kids=${(view as? ViewGroup)?.childCount ?: -1}")
            if (view is ViewGroup && depth < 6) {
                for (index in 0 until minOf(view.childCount, 24)) walk(view.getChildAt(index), depth + 1)
            }
        }
        walk(root, 0)
        lines.forEach { android.util.Log.i(TAG, "$label $it") }
    }

    // Resolve at tap time: page switches can replace the native listener or the whole action row.
    fun currentButton(shortcut: Int): View? {
        val owner = toolbar.get()?.takeIf { it.isAttachedToWindow && it.isShown } ?: return null
        val row = binding?.takeIf { it.valid(owner) } ?: findActions(owner)?.also { binding = it } ?: return null
        return row.items.mapNotNull { it.target.get() }.singleOrNull {
            it.isShown && it.alpha > 0f && it.isEnabled && it.hasOnClickListeners() &&
                WeChatLauncherActions.kind(it.contentDescription) == shortcut
        }
    }

    private fun actionOpacity(icon: View, header: View): Float {
        var node: View? = icon
        var alpha = 1f
        while (node != null && node !== header) {
            alpha *= node.alpha
            node = node.parent as? View
        }
        return alpha
    }

    fun dispose() {
        val old = layer.get() ?: return
        old.dispose()
        layer.clear()
    }

    private class Action(target: ViewGroup, icon: ImageView) {
        val target = WeakReference(target)
        val icon = WeakReference(icon)
    }

    private class Binding(val items: List<Action>) {
        fun valid(toolbar: ViewGroup): Boolean = items.all { action ->
            val target = action.target.get() ?: return@all false
            val icon = action.icon.get() ?: return@all false
            if (!target.isAttachedToWindow || !icon.isAttachedToWindow || icon.parent !== target) return@all false
            var node: View? = target
            while (node != null) {
                if (node === toolbar) return@all true
                node = node.parent as? View
            }
            false
        }
    }

    private fun findActions(toolbar: ViewGroup): Binding? {
        // 8.0.81 exposes the search and plus entries as MenuItem actionViews
        // inside the toolbar's ActionMenuView. Older launchers nested the same
        // roots inside the custom title RelativeLayout. Both are clickable
        // RelativeLayout roots with one direct WeImageView and at most one
        // badge ImageView, so discover them structurally instead of pinning a
        // specific container class.
        val toolbarLocation = IntArray(2)
        toolbar.getLocationInWindow(toolbarLocation)
        val found = ArrayList<Triple<ViewGroup, ImageView, Float>>()
        val queue = ArrayDeque<View>()
        queue.add(toolbar)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 640) {
            val view = queue.removeFirst()
            if (view is ViewGroup) for (index in 0 until view.childCount) queue.add(view.getChildAt(index))
            if (view === toolbar || view !is ViewGroup) continue
            if (!view.isShown || view.width <= 0 || view.height <= 0 || view.alpha <= .01f) continue
            if (!view.hasOnClickListeners() || view.childCount !in 1..2) continue
            var icon: ImageView? = null
            var iconCount = 0
            var other = false
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child is ImageView && child.javaClass.name == "com.tencent.mm.ui.widget.imageview.WeImageView") {
                    iconCount++
                    icon = child
                } else if (child !is ImageView) {
                    other = true
                }
            }
            if (other || iconCount != 1 || icon == null) continue
            val location = IntArray(2)
            view.getLocationInWindow(location)
            val centerX = location[0] - toolbarLocation[0] + view.width / 2f
            if (centerX <= toolbar.width / 2f) continue
            found.add(Triple(view, icon, centerX))
        }
        if (found.isEmpty()) return null
        if (found.size > 2) {
            android.util.Log.i(TAG, "candidates=${found.size} " +
                found.joinToString { (target, _, x) -> "${target.javaClass.simpleName}@$x" })
        }
        val items = found.sortedBy { it.third }.takeLast(2).map { Action(it.first, it.second) }
        return Binding(items)
    }

    private data class Box(val x: Int, val y: Int, val width: Int, val height: Int, val alpha: Float) {
        fun interpolate(to: Box, phase: Float): Box {
            fun mix(from: Int, end: Int) = (from + (end - from) * phase).roundToInt()
            return Box(mix(x, to.x), mix(y, to.y), mix(width, to.width), mix(height, to.height),
                alpha + (to.alpha - alpha) * phase)
        }
    }

    private class ActionLayer(
        private val header: FrameLayout, pager: View, initialConfig: GlassConfig, showBackground: Boolean, showTint: Boolean,
    ) : FrameLayout(header.context), AdapterOwnedOverlay {
        private val scene = WeakReference(pager)
        private val sceneResume = WeChatGlassSceneResume()
        private val originalClip = header.clipChildren
        private val originalClipToPadding = header.clipToPadding
        private var config = initialConfig
        private var current: Box? = null
        private var target: Box? = null
        private var origin: Box? = null
        private var actionCount = 0
        private var animator: ValueAnimator? = null
        private var pressed = false
        private var backgroundOpacity = if (showBackground) 1f else 0f
        private var backgroundTarget = backgroundOpacity
        private var backgroundStart = backgroundOpacity
        private val headerBacking = ColorDrawable(0)
        private var headerColor = 0
        private var headerBackingActive = false
        private var tintFraction = if (showTint) 1f else 0f
        private var tintTarget = tintFraction
        private var tintStart = tintFraction
        private var panelOpacity = 0
        private val state = object : AppNavigationState {
            override val allowsSoftwareBackdropCapture = false
            override fun resolveBackdropScene(host: View): View? = scene.get()
            override fun allowsHostTouch() = false
            override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?) = true
            override fun retainNavigationWithoutNativeSource(selectedIndex: Int) = true
            override fun pauseBackdropWork(host: View) = !host.isShown || !host.hasWindowFocus()
            override fun surfaceTintFraction() = tintFraction
        }
        private val adapter = object : TargetAdapter {
            override val key = "wechat-launcher-actions"
            override val ownsHostLayout = true
            override val ownsNavigationDrawing = true
            override val managesHostSiblingOrder = true
            override val skipNavigationSnapshot = true
            override val retainsExistingBackdropRenderNode = true
            override val allowsSystemBackgroundBlur = false
            override val contentAncestorMaxDepth = 1
            private val global = Matrix()
            override fun createNavigationState(context: Context) = state
            override fun normalizeConfig(config: GlassConfig) = panelConfig()
            override fun liveBackdropTransform(parent: View, host: View, out: Matrix): Boolean {
                out.reset()
                global.reset()
                parent.transformMatrixToGlobal(out)
                host.transformMatrixToGlobal(global)
                if (!global.invert(global)) return false
                out.setConcat(global, out)
                return true
            }
        }
        private val panel = GlassHostLayout(context, panelConfig(), 1,
            navigationSource = null, sliderEnabled = false, adapterOverride = adapter,
            managesWindowNavigationInsets = false).apply {
            isClickable = false
            visibility = View.INVISIBLE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        private val appearanceAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
            addUpdateListener { animation ->
                val phase = animation.animatedFraction
                backgroundOpacity = backgroundStart + (backgroundTarget - backgroundStart) * phase
                tintFraction = tintStart + (tintTarget - tintStart) * phase
                applyPanelOpacity()
                panel.invalidate()
            }
        }

        init {
            clipChildren = false
            clipToPadding = false
            header.clipChildren = false
            header.clipToPadding = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = headerBacking
            addView(panel, LayoutParams(0, 0))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            current?.let(::place)
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (panelOpacity == 0) return
            if (panelOpacity == 255) {
                super.dispatchDraw(canvas)
                return
            }
            // A partially transparent View can be composited in a layer the
            // size of the lens. Include the normal shadow mask's full extent.
            val inset = GlassHostLayout.PANEL_SHADOW_BLUR_DP * 3.5f * resources.displayMetrics.density
            val left = panel.x + panel.pivotX * (1f - panel.scaleX)
            val top = panel.y + panel.pivotY * (1f - panel.scaleY)
            val save = canvas.saveLayerAlpha(
                left - inset * panel.scaleX, top - inset * panel.scaleY,
                left + (panel.width + inset) * panel.scaleX, top + (panel.height + inset) * panel.scaleY,
                panelOpacity,
            )
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) sceneResume.wake(panel) else sceneResume.suspend()
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            if (isVisible) sceneResume.wake(panel) else sceneResume.suspend()
        }

        private fun panelConfig() = MATERIAL.apply(config).let {
            if (it.solidBarEnabled) it.copy(solidBarEnabled = false) else it
        }

        fun update(
            config: GlassConfig, box: Box, count: Int, pressed: Boolean, showBackground: Boolean, showTint: Boolean,
            headerColor: Int, immediately: Boolean,
        ) {
            if (this.config != config) {
                this.config = config
                panel.refreshAdapterDerivedConfig()
            }
            this.headerColor = headerColor
            headerBackingActive = true
            applyHeaderBacking()
            if (this.pressed != pressed) {
                this.pressed = pressed
                val scale = if (pressed) 1f + 4f / 48f else 1f
                animateScale(scale, if (pressed) 100L else 180L)
            }
            val background = if (showBackground) 1f else 0f
            val tint = if (showTint) 1f else 0f
            if (immediately) {
                animator?.cancel()
                animator = null
                origin = null
                target = box
                actionCount = count
                appearanceAnimator.cancel()
                backgroundTarget = background
                backgroundOpacity = background
                tintTarget = tint
                tintFraction = tint
                place(box)
                panel.invalidate()
            } else {
                transition(box, count)
                animateAppearance(background, tint)
            }
            sceneResume.update(panel, source = scene.get())
        }

        private fun animateAppearance(background: Float, tint: Float) {
            if (background == backgroundTarget && tint == tintTarget) return
            appearanceAnimator.cancel()
            backgroundStart = backgroundOpacity
            tintStart = tintFraction
            backgroundTarget = background
            tintTarget = tint
            val distance = maxOf(abs(background - backgroundStart), abs(tint - tintStart))
            appearanceAnimator.duration = (180f * distance).toLong().coerceAtLeast(1L)
            appearanceAnimator.start()
        }

        private fun applyPanelOpacity() {
            applyHeaderBacking()
            val opacity = ((current?.alpha ?: 0f) * backgroundOpacity * 255f).roundToInt()
            if (panelOpacity != opacity) {
                panelOpacity = opacity
                invalidate()
            }
            val visibility = if (panelOpacity > 0) View.VISIBLE else View.INVISIBLE
            if (panel.visibility == visibility) return
            panel.visibility = visibility
            if (visibility == View.INVISIBLE) sceneResume.suspend()
            else sceneResume.update(panel, source = scene.get())
        }

        /**
         * The header is transparent so content can run under it while scrolled.
         * At rest WeChat sometimes keeps a stale header from the previous
         * parallel-window pane behind this window; an opaque rest backing hides
         * it without affecting the glass capsule.
         */
        private fun applyHeaderBacking() {
            val alpha = if (headerBackingActive) {
                ((1f - backgroundOpacity) * 255f).roundToInt().coerceIn(0, 255)
            } else 0
            val color = (alpha shl 24) or (headerColor and 0x00FFFFFF)
            if (headerBacking.color != color) {
                headerBacking.color = color
                invalidate()
            }
        }

        private fun animateScale(scale: Float, duration: Long) {
            panel.animate().scaleX(scale).scaleY(scale).setDuration(duration).setUpdateListener {
                if (panelOpacity in 1..254) invalidate()
            }.start()
        }

        fun hide(immediately: Boolean = false) {
            headerBackingActive = false
            applyHeaderBacking()
            sceneResume.suspend()
            if (immediately) {
                if (current == null && target == null && panel.visibility == View.INVISIBLE) return
                animator?.cancel()
                animator = null
                appearanceAnimator.cancel()
                backgroundTarget = backgroundOpacity
                tintTarget = tintFraction
                panel.animate().cancel()
                panel.scaleX = 1f
                panel.scaleY = 1f
                pressed = false
                target = null
                current = null
                origin = null
                actionCount = 0
                applyPanelOpacity()
                return
            }
            val box = target ?: return
            if (pressed) {
                pressed = false
                animateScale(1f, 180L)
            }
            transition(box.copy(alpha = 0f), 0)
        }

        private fun transition(next: Box, count: Int) {
            val previous = target
            if (next == previous && count == actionCount) return
            target = next
            if (previous != null && count == actionCount) {
                // Native position changes during the pull. Move the running
                // morph with the icons instead of restarting it at every frame.
                val motion = animator
                if (motion?.isRunning == true) {
                    origin = origin?.let { from ->
                        from.copy(x = from.x + next.x - previous.x, y = from.y + next.y - previous.y)
                    }
                    drawTransition(motion.animatedFraction)
                } else place(next)
                return
            }
            actionCount = count
            origin = current ?: next.copy(alpha = 0f)
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
                addUpdateListener { animation -> drawTransition(animation.animatedFraction) }
                start()
            }
        }

        private fun drawTransition(phase: Float) {
            val from = origin ?: return
            val to = target ?: return
            place(from.interpolate(to, phase))
        }

        private fun place(box: Box) {
            current = box
            val sizeChanged = panel.measuredWidth != box.width || panel.measuredHeight != box.height
            if (sizeChanged) panel.measure(
                MeasureSpec.makeMeasureSpec(box.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(box.height, MeasureSpec.EXACTLY),
            )
            val moved = panel.left != box.x || panel.top != box.y || panel.width != box.width || panel.height != box.height
            if (moved) panel.layout(box.x, box.y, box.x + box.width, box.y + box.height)
            applyPanelOpacity()
            if (moved) {
                panel.invalidateProjectionCache()
                if (panelOpacity in 1..254) invalidate()
            }
        }

        fun dispose() {
            appearanceAnimator.cancel()
            animator?.cancel()
            panel.animate().cancel()
            if (parent === header) header.removeView(this)
            if (!header.clipChildren) header.clipChildren = originalClip
            if (!header.clipToPadding) header.clipToPadding = originalClipToPadding
        }

        override fun onDetachedFromWindow() {
            appearanceAnimator.cancel()
            backgroundTarget = backgroundOpacity
            tintTarget = tintFraction
            animator?.cancel()
            animator = null
            target = null
            panel.animate().cancel()
            super.onDetachedFromWindow()
        }
    }

    private companion object {
        const val TAG = "LiquidTabWeChatTop"
        val MATERIAL = TopBarMaterialPolicy(TopBarRole.ACTION, heightDp = 44f, iconOnly = true, selectedAccent = false)
    }
}

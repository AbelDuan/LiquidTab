package io.github.offlineglass.hook.adapters.wechat

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.addOutline
import io.github.offlineglass.hook.glasmio.GlasmioMenuMotion
import android.graphics.Path
import android.graphics.Rect
import kotlin.math.roundToInt
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.NinePatchDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.PanelPointer
import java.util.WeakHashMap

/** Style native chat, Moments and conversation action popups in their own windows. */
internal object WeChatMessageMenuGlass {
    private const val PACKAGE = "com.tencent.mm"
    private const val MESSAGE_LIST = "com.tencent.mm.ui.chatting.view.MMChattingListView"
    private const val CHAT_SCENE = "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"
    private const val CHAT_SCROLL = "com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout"
    private const val MOMENTS_FEED = "com.tencent.mm.plugin.sns.ui.improve.view.ImproveRecyclerView"
    private const val MOMENTS_SCROLL = "com.tencent.mm.plugin.sns.ui.improve.view.ImproveOverScrollView"
    private const val MOMENTS_ACTIVITY = "com.tencent.mm.plugin.sns.ui.improve.ImproveSnsTimelineUI"
    private const val MIUIX_SMOOTHING = 0.5f
    private const val SHADOW_SURFACE_ELEVATION_DP = 18f
    private val mainHandler = Handler(Looper.getMainLooper())
    private val messageHosts = WeakHashMap<Activity, MessageMenuHost>()

    // WeChat retains the launcher PopupWindow and its content across shows.
    // An interrupted exit can still own that content when the next show starts.
    private val launcherOwners = WeakHashMap<PopupWindow, java.lang.ref.WeakReference<PopupGlass>>()

    fun install() {
        val integer = Int::class.javaPrimitiveType
        val show = PopupWindow::class.java.getMethod("showAtLocation", View::class.java, integer, integer, integer)
        WeChatUiHooks.hookMethod(show, object : XC_MethodHook() {
            private val pending = mutableMapOf<MethodHookParam, PopupBinding>()

            override fun beforeHookedMethod(param: MethodHookParam) {
                val popup = param.thisObject as? PopupWindow ?: return
                if (popup.isShowing) return
                launcherOwners.remove(popup)?.get()?.release()
                val anchor = param.args[0] as? View ?: return
                val binding = bindMessage(popup, anchor) ?: bindConversation(popup, anchor, param.args[1] as? Int) ?: return
                if (binding.launcherTip != null) {
                    val root = anchor.rootView
                    val button = WeChatLauncherActions.bottomAnchor(root)
                    if (button != null && button.top > 0 && button.right <= root.width && popup.width <= root.width) {
                        val gap = (6f * root.resources.displayMetrics.density).roundToInt()
                        param.args[1] = android.view.Gravity.BOTTOM or android.view.Gravity.RIGHT
                        // Leave a flat segment for both sides of the pointer. Otherwise
                        // the rounded corner would clamp its axis to the left of the key.
                        val radius = WeChatChatConversationHeader.buttonSidePx(root.resources.displayMetrics.density, popup.width) / 2f
                        val tipInset = kotlin.math.ceil(radius * (1f + .2f * MIUIX_SMOOTHING) +
                            binding.launcherTip.width() / 2f).toInt()
                        val right = button.centerX() + maxOf(tipInset, button.width() / 2)
                        param.args[2] = (root.width - right).coerceIn(0, root.width - popup.width)
                        param.args[3] = (root.height - button.top + gap).coerceAtLeast(0)
                        val origin = IntArray(2)
                        root.getLocationOnScreen(origin)
                        binding.bottomAxis = origin[0] + button.centerX()
                    }
                }
                if (binding.launcherTip != null && GlasmioMenuMotion.enabled(binding.config)) {
                    binding.animationStyle = popup.animationStyle
                    binding.enterTransition = popup.enterTransition
                    popup.animationStyle = 0
                    popup.enterTransition = null
                }
                pending[param] = binding
                // PopupWindow converts elevation to drawing surface insets before
                // adding the window. The content frame and hit area keep their size.
                popup.elevation = maxOf(binding.popupElevation,
                    SHADOW_SURFACE_ELEVATION_DP * anchor.resources.displayMetrics.density)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val binding = pending.remove(param) ?: return
                val popup = param.thisObject as PopupWindow
                binding.animationStyle?.let {
                    popup.animationStyle = it
                    popup.enterTransition = binding.enterTransition
                }
                popup.elevation = binding.popupElevation
                binding.frame.elevation = binding.frameElevation
                if (param.hasThrowable() || !popup.isShowing || popup.contentView !== binding.frame) return
                val decor = binding.frame.parent as? FrameLayout ?: return
                if (decor.rootView !== decor) return
                val messageHost = binding.messageHost
                if (messageHost != null && !messageHost.canShow(binding.scene, Rect())) {
                    // Let WeChat's dismiss listener run, even for a late show
                    // made after the Activity stopped or the chat moved away.
                    decor.alpha = 0f
                    dismissMessageWindow(popup, binding.frame, decor)
                    return
                }
                val backgroundOwner = binding.windowBackground?.let { native ->
                    if (binding.frame.background !== native || binding.body.parent !== binding.frame) return
                    binding.frame
                }
                if (decor.childCount != 1) return
                PopupGlass(popup, decor, binding, backgroundOwner).attach()
            }
        })
    }

    private class PopupBinding(
        val frame: View,
        val body: ViewGroup,
        val pointer: ImageView?,
        val scene: View,
        val nativeColor: Int,
        val config: GlassConfig,
        val popupElevation: Float,
        val frameElevation: Float,
        val windowBackground: NinePatchDrawable? = null,
        val messageHost: MessageMenuHost? = null,
        val launcherTip: Rect? = null,
        var bottomAxis: Int? = null,
        var animationStyle: Int? = null,
        var enterTransition: android.transition.Transition? = null,
    )

    private fun bindMessage(popup: PopupWindow, anchor: View): PopupBinding? {
        if (popup.width != ViewGroup.LayoutParams.WRAP_CONTENT ||
            popup.height != ViewGroup.LayoutParams.WRAP_CONTENT) return null
        val frame = popup.contentView as? FrameLayout ?: return null
        if (frame.childCount != 1) return null
        val wrapper = frame.getChildAt(0) as? LinearLayout ?: return null
        if (wrapper.orientation != LinearLayout.VERTICAL || wrapper.childCount != 3) return null
        val topPointer = wrapper.getChildAt(0) as? ImageView ?: return null
        val body = wrapper.getChildAt(1) as? LinearLayout ?: return null
        val bottomPointer = wrapper.getChildAt(2) as? ImageView ?: return null
        if (topPointer.drawable == null || bottomPointer.drawable == null || !isActionGrid(body)) return null
        val pointer = listOf(topPointer, bottomPointer).singleOrNull { it.visibility == View.VISIBLE } ?: return null
        val scene = actionScene(anchor, popup, frame) ?: return null
        val fill = (body.background?.current as? GradientDrawable)?.color ?: return null
        val nativeColor = fill.getColorForState(body.drawableState, fill.defaultColor)
        if (Color.alpha(nativeColor) == 0) return null
        val config = HookConfigReader.cachedSnapshot(PACKAGE)?.takeIf { it.enabled } ?: return null
        val activity = WeChatChatInsets.activityOf(scene) ?: return null
        if (activity.window.peekDecorView() !== scene.rootView) return null
        val host = messageHosts.getOrPut(activity) {
            MessageMenuHost().also(activity::registerActivityLifecycleCallbacks)
        }
        return PopupBinding(frame, body, pointer, scene, nativeColor, config,
            popup.elevation, frame.elevation, messageHost = host)
    }

    private fun bindConversation(popup: PopupWindow, anchor: View, gravity: Int?): PopupBinding? {
        val frame = popup.contentView as? FrameLayout ?: return null
        if (frame.childCount != 1) return null
        val list = frame.getChildAt(0) as? ListView ?: return null
        val native = popup.background as? NinePatchDrawable ?: return null
        if (frame.background !== native) return null
        if (!popup.isFocusable || list.onItemClickListener == null || list.adapter?.count !in 1..12) return null
        if (WeChatChatInsets.activityOf(anchor)?.javaClass?.name != "com.tencent.mm.ui.LauncherUI") return null
        // The launcher submenu anchors to the decor's content branch. Its
        // pointer is part of the NinePatch, not a separate ImageView.
        if (gravity == (android.view.Gravity.TOP or android.view.Gravity.RIGHT) &&
            (anchor === anchor.rootView || anchor.parent === anchor.rootView) &&
            popup.inputMethodMode == PopupWindow.INPUT_METHOD_NOT_NEEDED && list.adapter.count >= 2) {
            val config = HookConfigReader.cachedSnapshot(PACKAGE)?.takeIf { it.enabled } ?: return null
            val tip = Rect()
            val color = launcherFill(native, list, popup.width, tip) ?: return null
            return PopupBinding(frame, list, null, anchor, color, config, popup.elevation,
                frame.elevation, native, launcherTip = tip)
        }
        val scene = generateSequence(anchor.parent as? View) { it.parent as? View }.take(24)
            .firstOrNull(WeChatLauncherPages::isConversationList) ?: return null
        val config = HookConfigReader.cachedSnapshot(PACKAGE)?.takeIf { it.enabled } ?: return null
        val color = popupFill(native, list) ?: return null
        return PopupBinding(frame, list, null, scene, color, config, popup.elevation, frame.elevation, native)
    }

    // Read one row through the tip and one through the flat fill. Reject
    // ordinary rectangular lists, centered pointers and ambiguous silhouettes.
    private fun launcherFill(native: NinePatchDrawable, list: ListView, width: Int, tip: Rect): Int? {
        val patch = native.constantState?.newDrawable(list.resources) ?: return null
        val padding = Rect()
        if (!patch.getPadding(padding) || padding.top !in 1..width / 6 ||
            padding.left != 0 || padding.right != 0 || padding.bottom != 0 ||
            width !in 1..minOf(4096, list.resources.displayMetrics.widthPixels)) return null
        val sample = Bitmap.createBitmap(width, 2, Bitmap.Config.ARGB_8888)
        return try {
            patch.setBounds(0, 0, width, maxOf(patch.intrinsicHeight, padding.top * 6))
            val canvas = Canvas(sample)
            canvas.clipRect(0, 0, width, 1)
            canvas.translate(0f, -(padding.top / 2).toFloat())
            patch.draw(canvas)
            val fill = Canvas(sample)
            fill.clipRect(0, 1, width, 2)
            fill.translate(0f, 1f - patch.bounds.exactCenterY())
            patch.draw(fill)
            val color = sample.getPixel(width / 2, 1)
            if (Color.alpha(color) != 255) return null
            var left = -1
            var right = -1
            for (x in 0 until width) {
                if (Color.alpha(sample.getPixel(x, 0)) < 128) continue
                if (left < 0) left = x else if (x != right) return null
                right = x + 1
            }
            if (left <= width / 2 || right >= width || right - left > padding.top * 3) return null
            val center = (left + right) / 2
            tip.set(center - padding.top, 0, center + padding.top, padding.top)
            color
        } finally {
            sample.recycle()
        }
    }

    private fun popupFill(native: NinePatchDrawable, list: ListView): Int? {
        val patch = native.constantState?.newDrawable(list.resources) ?: return null
        val padding = Rect()
        if (!patch.getPadding(padding) || minOf(padding.left, padding.top, padding.right, padding.bottom) <= 0) return null
        // The native nine-patch bakes the shadow into its outer slices. Read
        // just the flat, opaque center from a clone and let glass draw the shadow.
        val side = maxOf(padding.left + padding.right, padding.top + padding.bottom, 48) * 3
        patch.setBounds(0, 0, side, side)
        val sample = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888)
        return try {
            val start = -(side / 2 - 1).toFloat()
            val canvas = Canvas(sample)
            canvas.translate(start, start)
            patch.draw(canvas)
            val color = sample.getPixel(1, 1)
            color.takeIf { Color.alpha(it) == 255 && (0..2).all { y -> (0..2).all { x -> sample.getPixel(x, y) == it } } }
        } finally {
            sample.recycle()
        }
    }

    private fun actionScene(anchor: View, popup: PopupWindow, frame: FrameLayout): View? {
        var insideMessages = false
        val background = popup.background
        for (view in generateSequence(anchor) { it.parent as? View }.take(24)) {
            // Moments uses the same action grid and pointers as chat, but puts
            // a transparent drawable on the native popup's outer frame.
            if (WeChatChatInsets.hasType(view, MOMENTS_FEED)) {
                val scroll = view.parent as? ViewGroup ?: return null
                val activity = WeChatChatInsets.activityOf(view) ?: return null
                if (!WeChatChatInsets.hasType(scroll, MOMENTS_SCROLL) ||
                    !WeChatChatInsets.hasType(activity, MOMENTS_ACTIVITY)) return null
                if (background != null && (background !== frame.background ||
                        background !is ColorDrawable || background.alpha != 0)) return null
                return view
            }
            if (view.javaClass.name == MESSAGE_LIST) insideMessages = true
            if (background == null && insideMessages && view.javaClass.name == CHAT_SCENE &&
                view.parent?.javaClass?.name == CHAT_SCROLL) return view
        }
        return null
    }

    private fun isActionGrid(body: LinearLayout): Boolean {
        if (body.orientation != LinearLayout.VERTICAL || body.childCount != 5) return false
        val rows = listOf(0, 2, 4).map { body.getChildAt(it) as? LinearLayout ?: return false }
        if (rows.any { it.orientation != LinearLayout.HORIZONTAL } ||
            body.getChildAt(1).javaClass != View::class.java || body.getChildAt(3).javaClass != View::class.java) return false
        return rows.filter { it.visibility == View.VISIBLE }.let { visible ->
            visible.isNotEmpty() && visible.all { row ->
                row.childCount in 1..5 && (0 until row.childCount).all { row.getChildAt(it).hasOnClickListeners() }
            }
        }
    }

    private class MessageMenuHost : Application.ActivityLifecycleCallbacks {
        var activeMenu: PopupGlass? = null
        private var started = true

        fun canShow(scene: View, viewport: Rect): Boolean =
            started && scene.isAttachedToWindow && scene.windowVisibility == View.VISIBLE &&
                scene.isShown && (!scene.isLaidOut || scene.getGlobalVisibleRect(viewport))

        override fun onActivityPreStarted(activity: Activity) {
            started = true
        }

        override fun onActivityPreStopped(activity: Activity) {
            // A non-focusable popup can survive Activity stop and redraw when
            // the task resumes. Stop its native window while we still own it.
            started = false
            activeMenu?.closeMessageMenu()
        }

        override fun onActivityPreDestroyed(activity: Activity) = onActivityPreStopped(activity)

        override fun onActivityDestroyed(activity: Activity) {
            activity.unregisterActivityLifecycleCallbacks(this)
            if (messageHosts[activity] === this) messageHosts.remove(activity)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    private fun dismissMessageWindow(popup: PopupWindow, frame: View, decor: View) {
        mainHandler.post {
            // A native popup can reuse its content in a different window.
            if (!popup.isShowing || popup.contentView !== frame || frame.parent !== decor) return@post
            runCatching { popup.dismiss() }.onFailure {
                XposedBridge.log("[OfflineGlass][WeChat] stale message menu dismiss failed: $it")
            }
            if (popup.isShowing && frame.parent === decor) {
                XposedBridge.log("[OfflineGlass][WeChat] stale message menu is still showing after dismiss")
            }
        }
    }

    private class PopupGlass(
        private val popup: PopupWindow,
        private val decor: FrameLayout,
        binding: PopupBinding,
        private val backgroundOwner: View? = null,
    ) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private val frame = binding.frame
        private val body = binding.body
        private val pointer = binding.pointer
        private val scene = binding.scene
        private val messageHost = binding.messageHost
        private var config = appearance(binding.config)
        private var checkedAt = SystemClock.uptimeMillis()
        private val glass = WeChatConversationGlassPanel(decor.context, scene, config, 44f, 50f,
            nativeSurfaceColor = binding.nativeColor, fixedBlurDp = WeChatMenuMaterial.BLUR_DP, darkHighlightColor = WeChatMenuMaterial.DARK_HIGHLIGHT)
        private var observer: ViewTreeObserver? = null
        private var sourceObserver: ViewTreeObserver? = null
        private val sourceBounds = Rect()
        private var released = false
        private val sourcePreDraw = ViewTreeObserver.OnPreDrawListener {
            if (messageHost?.canShow(scene, sourceBounds) == false) closeMessageMenu()
            true
        }
        private val bounds = Rect()
        private val pointerBounds = Rect()
        private val outlineBounds = RectF()
        private val outline = Path()
        private val materialContour = Path()
        private val pointerContour = Path()
        private val launcherTip = binding.launcherTip
        private val hasTip = pointer != null || launcherTip != null
        private val bottomAxis = binding.bottomAxis
        private val nativePadding = if (bottomAxis != null) Rect(frame.paddingLeft, frame.paddingTop,
            frame.paddingRight, frame.paddingBottom) else null
        // View reads padding from a newly installed background. Give both layout
        // and the transparent NinePatch wrapper the same bottom-facing tip, so
        // the list cannot move independently of the glass during the spring.
        private val bottomPadding = if (nativePadding != null && launcherTip != null)
            Rect(nativePadding.left, 0, nativePadding.right, launcherTip.height()) else null
        private val screenOrigin = IntArray(2)
        private val pointsUp = (launcherTip != null && bottomAxis == null) || (pointer?.parent as? ViewGroup)?.indexOfChild(pointer) == 0
        private val nativeOutline = body.outlineProvider
        private val nativeClip = body.clipToOutline
        private val pointerAlpha = pointer?.alpha
        private val nativeWindowOutline = backgroundOwner?.outlineProvider
        private val decorClipsChildren = decor.clipChildren
        private val decorClipsPadding = decor.clipToPadding
        private val roundedBody = object : ViewOutlineProvider() {
            override fun getOutline(view: View, result: Outline) = result.setPath(outline)
        }
        private var radius = 0f
        private var tipX = Float.NaN
        private var tipDepth = 0
        private var pointerWidth = 0
        private var styled = false
        private val ink = WeChatMenuInk(body)
        private var continuous = false
        private val launcherMorph = binding.animationStyle != null
        private val originalExit = popup.exitTransition
        private var exiting = false
        private val rules = mutableListOf<Pair<View, Float>>()

        // WeChat supplies its own thin image below each text column. The
        // ListView itself has no divider. Leave icons and row feedback intact.
        private fun hideRules() {
            if (launcherTip == null || body !is ListView) return
            for (i in 0 until body.childCount.coerceAtMost(12)) {
                val row = body.getChildAt(i) as? LinearLayout ?: continue
                if (row.childCount != 2 || row.getChildAt(0) !is ImageView) continue
                val column = row.getChildAt(1) as? LinearLayout ?: continue
                if (column.childCount != 2 || column.getChildAt(0) !is ViewGroup) continue
                val rule = column.getChildAt(1) as? ImageView ?: continue
                if (rule.drawable != null || rule.background == null || rule.isClickable ||
                    rule.width < column.width / 2 || rule.height !in 1..kotlin.math.ceil(rule.resources.displayMetrics.density).toInt()) continue
                if (rule.alpha != 0f) {
                    if (rules.none { it.first === rule }) rules.add(rule to rule.alpha)
                    rule.alpha = 0f
                }
            }
        }

        // Let PopupWindow own dismissal, focus, and native action callbacks.
        // Both direct children stay in place until the reverse spring completes.
        private inner class LauncherExit : android.transition.Visibility() {
            private var startFraction = 1f
            override fun onDisappear(root: ViewGroup, view: View,
                start: android.transition.TransitionValues?, end: android.transition.TransitionValues?
            ): android.animation.Animator? {
                if (root !== decor || (view !== glass && view !== frame) || released || !styled) return null
                if (!exiting) {
                    exiting = true
                    startFraction = entrance?.let {
                        (it.currentPlayTime.toFloat() / it.duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
                    } ?: 1f
                    finishEntrance()
                }
                view.pivotX = pointerBounds.exactCenterX() - view.left
                view.pivotY = (if (pointsUp) pointerBounds.top else pointerBounds.bottom).toFloat() - view.top
                fun applyAt(time: Float) {
                    if (released || view.parent !== decor) return
                    val value = GlasmioMenuMotion.getInterpolation(time)
                    view.scaleX = .08f + .92f * value
                    view.scaleY = view.scaleX
                    view.alpha = value.coerceIn(0f, 1f)
                }
                applyAt(startFraction)
                return android.animation.ValueAnimator.ofFloat(startFraction, 0f).apply {
                    duration = (GlasmioMenuMotion.durationMs * startFraction).toLong()
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { applyAt(it.animatedValue as Float) }
                }
            }
        }

        private var entrance: android.animation.ValueAnimator? = null
        private var restoreTransform: (() -> Unit)? = null

        // Animate the popup content and the separate glass sibling in one coordinate
        // space. Keep native layout and dismissal ownership in PopupWindow.
        private fun enterMenu() {
            val sx = decor.scaleX
            val sy = decor.scaleY
            val opacity = decor.alpha
            val explicit = decor.isPivotSet
            val px = decor.pivotX
            val py = decor.pivotY
            decor.pivotX = if (hasTip) pointerBounds.exactCenterX() else bounds.exactCenterX()
            decor.pivotY = if (!hasTip) bounds.exactCenterY()
                else if (pointsUp) pointerBounds.top.toFloat() else pointerBounds.bottom.toFloat()
            restoreTransform = {
                decor.scaleX = sx; decor.scaleY = sy
                if (explicit) { decor.pivotX = px; decor.pivotY = py } else decor.resetPivot()
                if (!released || decor.alpha != 0f) decor.alpha = opacity
            }
            fun progress(t: Float) {
                decor.scaleX = sx * (.08f + .92f * t)
                decor.scaleY = sy * (.08f + .92f * t)
                decor.alpha = opacity * t.coerceIn(0f, 1f)
                if (!launcherMorph) glass.invalidate()
            }
            progress(0f)
            entrance = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = GlasmioMenuMotion.durationMs
                interpolator = GlasmioMenuMotion
                addUpdateListener { progress(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) = finishEntrance()
                })
                start()
            }
        }

        private fun finishEntrance() {
            entrance?.run { removeAllListeners(); removeAllUpdateListeners(); cancel() }
            entrance = null
            restoreTransform?.invoke()
            restoreTransform = null
        }

        fun attach() {
            if (launcherMorph) {
                launcherOwners[popup] = java.lang.ref.WeakReference(this)
                // PopupWindow finishes the previous transition inside showAtLocation.
                // Visibility may have written INVISIBLE after our detach callback.
                restoreLauncherFrame()
                popup.exitTransition = LauncherExit()
            }
            bottomPadding?.let { frame.setPadding(it.left, it.top, it.right, it.bottom) }
            decor.clipChildren = false
            decor.clipToPadding = false
            decor.addView(glass, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            decor.addOnAttachStateChangeListener(this)
            if (decor.isAttachedToWindow) onViewAttachedToWindow(decor)
            messageHost?.let { host ->
                scene.addOnAttachStateChangeListener(this)
                sourceObserver = scene.viewTreeObserver.also { it.addOnPreDrawListener(sourcePreDraw) }
                val previous = host.activeMenu
                host.activeMenu = this
                previous?.closeMessageMenu()
            }
        }

        override fun onPreDraw(): Boolean {
            if (released) return true
            // The popup can draw without scheduling another source-window frame.
            if (messageHost?.canShow(scene, sourceBounds) == false) {
                closeMessageMenu()
                return true
            }
            // A transformed window reports the transformed origin. Sampling it
            // again feeds the spring back into tip geometry and rebuilds the lens.
            if (exiting || (launcherMorph && (!popup.isShowing || entrance != null))) return true
            val now = SystemClock.uptimeMillis()
            if (now - checkedAt >= 1_000L) {
                checkedAt = now
                HookConfigReader.cachedSnapshot(PACKAGE)?.let { config = appearance(it) }
            }
            if (!config.enabled || !scene.isAttachedToWindow || !body.isShown || body.width <= 0 || body.height <= 0) {
                restoreNative()
                glass.visibility = View.INVISIBLE
                return true
            }
            if (!styled || body.isLayoutRequested || rules.isEmpty()) hideRules()
            bounds.set(0, 0, body.width, body.height)
            decor.offsetDescendantRectToMyCoords(body, bounds)
            if (pointer != null) {
                pointerBounds.set(0, 0, pointer.width, pointer.height)
                decor.offsetDescendantRectToMyCoords(pointer, pointerBounds)
            } else if (launcherTip != null) {
                if (bottomAxis != null) {
                    decor.getLocationOnScreen(screenOrigin)
                    val center = bottomAxis - screenOrigin[0]
                    val half = launcherTip.width() / 2
                    pointerBounds.set(center - half, bounds.bottom, center + half, bounds.bottom + launcherTip.height())
                } else {
                    pointerBounds.set(launcherTip)
                    decor.offsetDescendantRectToMyCoords(frame, pointerBounds)
                }
            }
            val shortSide = minOf(bounds.width(), bounds.height())
            val nextRadius = WeChatChatConversationHeader.buttonSidePx(body.resources.displayMetrics.density, shortSide) / 2f
            val nextTipX = pointerBounds.exactCenterX() - bounds.left
            val depth = if (pointsUp) bounds.top - pointerBounds.top else pointerBounds.bottom - bounds.bottom
            val nextDepth = if (!hasTip) 0 else depth.coerceIn(0, pointerBounds.height())
            val morph = GlasmioMenuMotion.enabled(config)
            if (continuous != morph || outlineBounds.width() != body.width.toFloat() || outlineBounds.height() != body.height.toFloat() ||
                radius != nextRadius || tipX != nextTipX || tipDepth != nextDepth || pointerWidth != pointerBounds.width()) {
                radius = nextRadius
                tipX = nextTipX
                tipDepth = nextDepth
                pointerWidth = pointerBounds.width()
                outlineBounds.set(0f, 0f, body.width.toFloat(), body.height.toFloat())
                continuous = morph
                if (continuous) {
                    val density = androidx.compose.ui.unit.Density(body.resources.displayMetrics.density)
                    val shape = com.kyant.capsule.ContinuousRoundedRectangle(with(density) { radius.toDp() })
                    val result = shape.createOutline(
                        androidx.compose.ui.geometry.Size(outlineBounds.width(), outlineBounds.height()),
                        androidx.compose.ui.unit.LayoutDirection.Ltr, density)
                    val path = androidx.compose.ui.graphics.Path().apply { addOutline(result) }
                    outline.set(path.asAndroidPath())
                } else outline.setBottomBarSquircle(outlineBounds, radius, MIUIX_SMOOTHING)
                body.invalidateOutline()
                updateMaterialContour()
            }
            if (!styled) {
                WeChatChatComposerGlass.maskBackground(backgroundOwner ?: body, bottomPadding)
                backgroundOwner?.outlineProvider = null
                body.outlineProvider = roundedBody
                body.clipToOutline = true
                pointer?.alpha = 0f
                styled = true
                if (morph) enterMenu()
            }
            glass.visibility = View.VISIBLE
            val height = bounds.height() + tipDepth
            val top = bounds.top - if (pointsUp) tipDepth else 0
            glass.update(config, bounds.left, top, bounds.width(), height, 100f * radius / minOf(bounds.width(), height))
            ink.update(if (morph) glass.isDarkGlass() else null)
            return true
        }

        private fun updateMaterialContour() {
            if (!hasTip) {
                glass.setPanelContour(outline, null, WeChatMenuMaterial.REFRACTION_DEPTH)
                return
            }
            val width = outlineBounds.width()
            val bodyTop = if (pointsUp) tipDepth.toFloat() else 0f
            materialContour.set(outline)
            materialContour.offset(0f, bodyTop)
            val flatStart = minOf(radius * (1f + 0.2f * MIUIX_SMOOTHING), width / 2f)
            val halfBase = minOf(pointerWidth / 2f, width / 2f - flatStart)
            val center = tipX.coerceIn(flatStart + halfBase, maxOf(flatStart + halfBase, width - flatStart - halfBase))
            val geometry = PanelPointer(center - halfBase, center, center + halfBase,
                if (pointsUp) -tipDepth.toFloat() else tipDepth.toFloat())
            geometry.appendTo(materialContour, pointerContour, if (pointsUp) bodyTop else outlineBounds.height())
            glass.setPanelContour(materialContour, geometry, WeChatMenuMaterial.REFRACTION_DEPTH)
        }

        private fun restoreNative() {
            if (!styled) return
            ink.update(null)
            finishEntrance()
            WeChatChatComposerGlass.restoreBackground(backgroundOwner ?: body)
            if (backgroundOwner?.outlineProvider == null) backgroundOwner?.outlineProvider = nativeWindowOutline
            if (body.outlineProvider === roundedBody) body.outlineProvider = nativeOutline
            body.clipToOutline = nativeClip
            if (pointer != null && pointer.alpha == 0f && pointerAlpha != null) pointer.alpha = pointerAlpha
            styled = false
        }

        override fun onViewAttachedToWindow(v: View) {
            if (v !== decor) return
            observer = v.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (v === scene) closeMessageMenu() else release()
        }

        fun closeMessageMenu() {
            if (released) return
            // Suppress the whole stale window, including its native icons and
            // any exit animation, before the source window draws another page.
            decor.alpha = 0f
            release()
            dismissMessageWindow(popup, frame, decor)
        }

        private fun restoreLauncherFrame() {
            if (frame.visibility == View.INVISIBLE) frame.visibility = View.VISIBLE
            frame.scaleX = 1f
            frame.scaleY = 1f
            frame.alpha = 1f
            frame.resetPivot()
        }

        fun release() {
            if (released) return
            released = true
            if (launcherMorph) {
                launcherOwners.remove(popup)
                popup.exitTransition = originalExit
                restoreLauncherFrame()
            }
            rules.forEach { (rule, alpha) -> if (rule.alpha == 0f) rule.alpha = alpha }
            rules.clear()
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
            sourceObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(sourcePreDraw)
            sourceObserver = null
            messageHost?.let { host ->
                scene.removeOnAttachStateChangeListener(this)
                if (host.activeMenu === this) host.activeMenu = null
            }
            decor.removeOnAttachStateChangeListener(this)
            restoreNative()
            nativePadding?.let { frame.setPadding(it.left, it.top, it.right, it.bottom) }
            // A native dismiss may currently be dispatching this decor's detach.
            mainHandler.post {
                decor.removeView(glass)
                decor.clipChildren = decorClipsChildren
                decor.clipToPadding = decorClipsPadding
            }
        }

        private fun appearance(settings: GlassConfig): GlassConfig =
            WeChatMenuMaterial.apply(settings).copy(cornerSmoothing = MIUIX_SMOOTHING)
    }
}

internal class WeChatMenuInk(private val body: View) {
    private var inkDarkSurface: Boolean? = null
    private var originalLayer = View.LAYER_TYPE_NONE

    // The glass is a sibling. Tint only the transparent action grid/list, including
    // custom-drawn glyphs and recycled rows, without modifying native drawables.
    fun update(darkSurface: Boolean?) {
        if (inkDarkSurface == darkSurface) return
        if (darkSurface == null) {
            body.setLayerType(originalLayer, null)
            if (originalLayer == View.LAYER_TYPE_HARDWARE) body.setLayerPaint(null)
        } else {
            if (inkDarkSurface == null) originalLayer = body.layerType
            val paint = android.graphics.Paint().apply {
                colorFilter = android.graphics.PorterDuffColorFilter(
                    if (darkSurface) 0xfffafafa.toInt() else 0xff171717.toInt(),
                    android.graphics.PorterDuff.Mode.SRC_IN
                )
            }
            if (body.layerType == View.LAYER_TYPE_HARDWARE) body.setLayerPaint(paint)
            else body.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        }
        inkDarkSurface = darkSurface
    }
}

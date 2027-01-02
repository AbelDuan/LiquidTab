package io.github.offlineglass.hook.adapters.reddit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderNode
import android.view.View
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.topbar.TopBarMaterialPolicy
import io.github.offlineglass.hook.topbar.TopBarRole
import io.github.offlineglass.rendering.NativeGlassEdge
import java.lang.reflect.Modifier

/** Keep Reddit's shared-element transform, editor, border, selection and IME.
 * Only replace the fill inside the expanded field's existing draw scope. */
internal class RedditSearch(private val onReturn: () -> Unit) {
    private var field: Any? = null
    private var ownerLink: java.lang.reflect.Field? = null
    private var homeField: Any? = null
    private var homeFill: Any? = null
    private var modifiers: RedditModifiers? = null
    var sharedHomeDrawn = false
        private set
    private var panel: Material? = null
    private var hook: XC_MethodHook.Unhook? = null
    private var invalidate: (() -> Unit)? = null
    var status = "off"; private set
    val active get() = hook != null
    val homeReveal get() = panel?.homeReveal ?: 0f
    // Compose clears the LayoutNode owner on detach, even if there was no
    // intermediate draw (e.g. disabled animations or an interrupted gesture).
    fun detached(): Boolean {
        val link = ownerLink ?: return false
        if (runCatching { link.get(field) === panel?.scene }.getOrDefault(false)) return false
        ownerLink = null // Do not poll a detached or unreadable node every frame.
        return true
    }

    // Both ends of search_bar_shared_element can draw in the transition
    // overlay, outside the normal LayoutNode mask. Bind only the verified
    // search control's own fill. Leave the shared content in Compose.
    fun bindHome(layout: Any) {
        val chain = modifiers ?: return
        if (homeField === layout) return
        homeField = layout
        sharedHomeDrawn = false
        homeFill = runCatching { chain.background(chain.nodes(layout)) }.getOrNull()
    }

    fun clear() {
        if (field == null) return
        hook?.unhook()
        hook = null
        panel?.close()
        panel = null
        field = null
        ownerLink = null
        homeField = null
        homeFill = null
        modifiers = null
        sharedHomeDrawn = false
        invalidate?.let { runCatching(it) }
        invalidate = null
        status = "off"
    }

    fun bind(layout: Any?, owner: View?, drawer: RedditDrawer?, config: GlassConfig) {
        if (layout === field) {
            panel?.configure(config)
            return
        }
        clear()
        if (layout == null || owner == null || drawer == null) return
        field = layout
        runCatching {
            val root = owner.javaClass.getMethod("getRoot").invoke(owner) ?: error("root")
            ownerLink = RedditReflection.ownerLink(layout, owner)
            val redraw = owner.javaClass.declaredMethods.single { Modifier.isStatic(it.modifiers) &&
                it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(root.javaClass))
            }.apply { isAccessible = true }
            val refresh = { redraw.invoke(null, root); owner.invalidate() }
            val modifiers = RedditModifiers(root.javaClass).also { this.modifiers = it }
            // The editable root wraps its decoration in a short chain. Stop
            // before the editor actions, which have their own button fills.
            var branch = listOf(layout)
            var background: Any? = null
            var count = 0
            for (depth in 0..5) {
                count += branch.size
                check(count <= 18) { "decoration budget" }
                val found = branch.mapNotNull { modifiers.background(modifiers.nodes(it)) }
                if (found.isNotEmpty()) {
                    background = found.singleOrNull() ?: error("ambiguous backgrounds")
                    break
                }
                branch = branch.flatMap { RedditLayoutBranch.children(it) }
            }
            val decoration = background ?: error("no fill in $count layouts")
            val scope = owner.javaClass.getMethod("getSharedDrawScope").invoke(owner) ?: error("scope")
            val draw = RedditReflection.method(decoration.javaClass) {
                it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(scope.javaClass))
            } ?: error("draw")
            val content = scope.javaClass.declaredMethods.single {
                it.parameterCount == 0 && it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers)
            }.apply { isAccessible = true }
            val params = scope.javaClass.fields.filterNot { Modifier.isStatic(it.modifiers) }.flatMap { outer ->
                val value = outer.get(scope) ?: return@flatMap emptyList()
                value.javaClass.fields.filter { f -> !Modifier.isStatic(f.modifiers) &&
                    f.type.fields.any { it.type.name == "androidx.compose.ui.unit.LayoutDirection" } &&
                    f.type.fields.count { it.type == java.lang.Long.TYPE } == 1
                }.mapNotNull { it.get(value) }
            }.singleOrNull() ?: error("draw parameters")
            val size = RedditReflection.field(params.javaClass) { it.type == java.lang.Long.TYPE } ?: error("size")
            val canvasRef = RedditReflection.field(params.javaClass) { f ->
                f.type.isInterface && f.type.methods.any { it.parameterTypes.contentEquals(arrayOf(FloatArray::class.java)) }
            } ?: error("canvas")
            val material = Material(owner, config, refresh)
            panel = material
            drawer.content.addView(material, FrameLayout.LayoutParams(1, 1))
            var backing: java.lang.reflect.Field? = null
            hook = XposedBridge.hookMethod(draw, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val home = param.thisObject === homeFill
                    if ((!home && param.thisObject !== decoration) || param.args[0] !== scope) return
                    runCatching {
                        val wrapper = canvasRef.get(params) ?: return
                        val native = backing?.takeIf { it.declaringClass.isInstance(wrapper) }
                            ?: RedditReflection.field(wrapper.javaClass) { it.type == Canvas::class.java }?.also { backing = it } ?: return
                        val canvas = native.get(wrapper) as? Canvas ?: return
                        val packed = size.getLong(params)
                        val width = Float.fromBits((packed ushr 32).toInt())
                        val height = Float.fromBits(packed.toInt())
                        if (!canvas.isHardwareAccelerated || width !in owner.width * .38f..owner.width.toFloat() ||
                            height !in 24f * material.density..owner.height * .55f) return
                        if (home) material.transitionFill(canvas, width, height, 1f)
                        else material.render(canvas, width, height)
                        content.invoke(scope)
                        param.result = null
                        if (home) sharedHomeDrawn = true
                    }.onFailure { status = "draw failed: ${it.cause ?: it}" }
                }
            })
            invalidate = refresh
            status = "bound"
            refresh()
        }.onFailure {
            clear()
            field = layout
            status = "unavailable: ${it.cause ?: it}"
        }
    }

    // Record only the glass material into a retained GPU node. It is consumed
    // inside Reddit's own shared layer, never painted a second time as an overlay.
    private inner class Material(val scene: View, private var config: GlassConfig, val refresh: () -> Unit) :
        FrameLayout(scene.context) {
        val density = resources.displayMetrics.density
        private val plate = RenderNode("reddit-expanded-search").apply { setClipToBounds(false) }
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = NativeGlassEdge()
        private var policy = TopBarMaterialPolicy(TopBarRole.SEARCH)
        private var targetWidth = 0
        private var targetHeight = 0
        private var maxHeight = 0
        private var notified = false
        var homeReveal = 0f
            private set
        private var closed = false
        // The typeahead page has an opaque canvas. Sampling its composed root
        // would recursively include our own glass and the keyboard cursor.
        private val backdrop = View(context)
        private val state = object : AppNavigationState {
            override fun resolveBackdropScene(host: View) = backdrop
            override fun backdropSceneViews(content: android.view.ViewGroup, hostIndex: Int) = listOf(backdrop)
            override fun allowsHostTouch() = false
            override fun pageAllowsNavigation(root: View?) = true
            override val allowsSoftwareBackdropCapture = false
        }
        private val adapter = object : TargetAdapter {
            override val key = "reddit-expanded-search"
            override val ownsHostLayout = true
            override val ownsNavigationDrawing = true
            override val skipNavigationSnapshot = true
            override val managesHostSiblingOrder = true
            override val allowsSystemBackgroundBlur = false
            override val skipBackdropStableDelay = true
            override fun createNavigationState(context: Context) = state
            override fun normalizeConfig(config: GlassConfig) = policy.apply(config)
            override fun pushedConfig() = policy.apply(config)
        }
        private val glass = GlassHostLayout(context, config, 1, navigationSource = null,
            sliderEnabled = false, adapterOverride = adapter)
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            clipChildren = false
            addView(backdrop, LayoutParams(-1, -1))
            addView(glass, LayoutParams(-1, -1))
        }
        override fun dispatchTouchEvent(event: android.view.MotionEvent) = false
        private val resize = Runnable {
            if (!closed && targetHeight > 0 && (width != targetWidth || height != targetHeight)) {
                policy = TopBarMaterialPolicy(TopBarRole.SEARCH, targetHeight / density,
                    (2000f * density / targetHeight).coerceAtMost(50f))
                backdrop.setBackgroundColor(if (glass.isDarkGlass()) 0xff101214.toInt() else 0xffffffff.toInt())
                glass.refreshAdapterDerivedConfig()
                layoutParams = layoutParams.apply { width = targetWidth; height = targetHeight }
            }
        }
        fun configure(next: GlassConfig) {
            if (config != next) {
                config = next
                glass.refreshAdapterDerivedConfig()
            }
        }
        override fun dispatchDraw(canvas: Canvas) {
            if (closed || width < 2 || height < 2 || !canvas.isHardwareAccelerated) return
            val initial = !plate.hasDisplayList() || width != plate.width || height != plate.height
            plate.setPosition(0, 0, width, height)
            val recording = plate.beginRecording(width, height)
            try { drawChild(recording, glass, drawingTime) } finally { plate.endRecording() }
            if (initial) post { if (!closed) refresh() }
        }
        fun render(canvas: Canvas, w: Float, h: Float) {
            val newWidth = kotlin.math.round(w).toInt()
            val newHeight = kotlin.math.round(h).toInt()
            if (newWidth != targetWidth || newHeight != targetHeight) {
                targetWidth = newWidth
                targetHeight = newHeight
                maxHeight = maxOf(maxHeight, newHeight)
                if (maxHeight - newHeight > 3 * density) {
                    homeReveal = ((78f - h / density) / 30f).coerceIn(0f, 1f)
                    if (!notified) {
                        notified = true
                        onReturn()
                    }
                } else {
                    homeReveal = 0f
                    notified = false
                }
                removeCallbacks(resize)
                // During the native shared transition the size changes every frame.
                // Resize the optical host once at rest. A mismatched display list
                // would stretch its corners and expose the old rectangular backdrop.
                postDelayed(resize, 64L)
                status = "drawing ${newWidth}x$newHeight"
            }
            if (plate.hasDisplayList() && plate.width == newWidth && plate.height == newHeight) {
                canvas.drawRenderNode(plate)
            } else {
                transitionFill(canvas, w, h, homeReveal)
            }
        }
        fun transitionFill(canvas: Canvas, w: Float, h: Float, reveal: Float) {
            val dark = glass.isDarkGlass()
            path.rewind()
            val radius = minOf(h * .5f, (20f + 4f * reveal) * density)
            path.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)
            // Glasmio has independent transparency. The ordinary surface tint
            // can be fully clear even when the optical glass is visible.
            val face = config.activeGlasmioFace
            paint.color = if (face != null) {
                val opacity = (1f - face.transparency / 100f).coerceIn(0f, 1f)
                if (dark) android.graphics.Color.argb((opacity * 175f).toInt(), 240, 245, 255)
                else android.graphics.Color.argb((opacity * 255f).toInt(), 255, 255, 255)
            } else config.surfaceTintColor(dark)
            canvas.drawPath(path, paint)
            if (config.outlineEnabled || face != null) edge.draw(canvas, path, density, dark, .45f)
        }
        fun close() {
            closed = true
            removeCallbacks(resize)
            (parent as? FrameLayout)?.removeView(this)
            plate.discardDisplayList()
        }
    }
}

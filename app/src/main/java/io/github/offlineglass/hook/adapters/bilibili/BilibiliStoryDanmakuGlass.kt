package io.github.offlineglass.hook.adapters.bilibili

import io.github.offlineglass.rendering.setFloatUniformExact

import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.Choreographer
import android.app.Activity
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.rendering.PostureGlass
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene

/** Story bottom actions sample the player and recycled posters, never the controller. */
internal class BilibiliStoryDanmakuGlass(private val activity: Activity, private val root: ViewGroup) {
    private val skins = LinkedHashMap<View, Material>()
    private val ids = BilibiliStoryActionRow.Ids(root)
    private val controllerId = root.resources.getIdentifier("video_controller", "id", activity.packageName)
    private var sourcesChanged = false
    private var surface: SurfaceView? = null
    private var texture: TextureView? = null
    private var videoLayer: View? = null
    private val posterLayers = ArrayList<View>()
    private val visible = Rect()
    private var framePosted = false
    private var active = false
    private var playerField: java.lang.reflect.Field? = null
    private var playerBindingAttempted = false
    private var playerState: java.lang.reflect.Method? = null
    private var lastPlayerState = -1
    private fun playing(): Boolean {
        val host = activity
        return runCatching {
            if (!playerBindingAttempted) {
                playerBindingAttempted = true
                playerField = generateSequence(host.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }.singleOrNull {
                    it.type.name == "com.bilibili.video.story.player.StoryPlayer" &&
                        it.type.methods.any { method -> method.name == "getState" &&
                            method.parameterTypes.isEmpty() && method.returnType == Int::class.javaPrimitiveType }
                }?.apply { isAccessible = true }
            }
            val player = playerField?.get(host) ?: return false
            val state = playerState ?: player.javaClass.getMethod("getState").also { playerState = it }
            lastPlayerState = (state.invoke(player) as? Number)?.toInt() ?: -1
            lastPlayerState == 4
        }.getOrDefault(false)
    }
    private fun visibleMaterial(): Material? = skins.values.firstOrNull {
        !it.usingRow && it.owner.isShown && it.owner.getGlobalVisibleRect(visible)
    }
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            framePosted = false
            if (!active || !root.isAttachedToWindow || !config.enabled || config.solidBarEnabled) return
            val material = visibleMaterial() ?: return
            if (texture != null) {
                // Both outgoing and incoming controls can be visible during a
                // swipe. Each needs the current composite, not a retained frame.
                skins.values.forEach {
                    if (!it.usingRow && it.owner.isShown && it.owner.getGlobalVisibleRect(visible)) it.sample()
                }
            } else material.sample()
            if (playing()) scheduleFrame()
        }
    }
    private fun scheduleFrame() {
        if (framePosted || !active) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frame)
    }
    private val shadow = object : Drawable() {
        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            skins.values.forEach { if (!it.usingRow) it.exclude(canvas) }
            skins.values.forEach { if (!it.usingRow) it.shadow(canvas) }
            canvas.restoreToCount(saved)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    private var overlayAdded = false
    private var shadowGeometry = Long.MIN_VALUE
    private val shadowPosition = IntArray(2)
    fun scan(page: View, player: View?) {
        fun findTexture(view: View): TextureView? {
            if (view is TextureView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) findTexture(view.getChildAt(i))?.let { return it }
            return null
        }
        fun findSurface(view: View): SurfaceView? {
            if (view is SurfaceView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) findSurface(view.getChildAt(i))?.let { return it }
            return null
        }
        sourcesChanged = true
        surface = player?.let(::findSurface)
        texture = player?.let(::findTexture)
        videoLayer = player
        posterLayers.clear()
        val seen = HashSet<View>()
        fun visit(view: View) {
            if (view === player) return
            if (view.javaClass.name == "com.bilibili.video.story.view.StoryVideoFrameLayout") {
                val parent = view.parent as? ViewGroup
                if (controllerId > 0 && view.id == View.NO_ID && parent != null && (0 until parent.childCount).any {
                        parent.getChildAt(it).id == controllerId
                    }) posterLayers.add(view)
                return
            }
            if (ids.danmaku > 0 && view.id == ids.danmaku) {
                seen.add(view)
                skins.getOrPut(view) { Material(view, view.background) }.bindRow()
                return
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(page)
        skins.keys.toList().filter { it !in seen || !it.isAttachedToWindow }.forEach { skins.remove(it)?.release() }
        if (!overlayAdded) { root.overlay.add(shadow); overlayAdded = true }
    }
    val tallVideoFill: Boolean get() = config.enabled && config.tallVideoFill
    fun currentVideoFill(): Boolean {
        HookConfigReader.cachedSnapshot("tv.danmaku.bili")?.let { config = it }
        return tallVideoFill
    }

    fun update() {
        refreshConfig(root)
        if (!config.enabled) { restore(); return }
        shadow.setBounds(0, 0, root.width, root.height)
        active = true
        val dirty = sourcesChanged || texture?.isDirty == true || videoLayer?.isDirty == true ||
            posterLayers.any { it.isDirty && it.isShown }
        sourcesChanged = false
        var nextShadowGeometry = root.width.toLong() * 31 + root.height
        for ((view, material) in skins) {
            nextShadowGeometry = nextShadowGeometry * 31 + System.identityHashCode(view)
            nextShadowGeometry = nextShadowGeometry * 31 + if (view.isShown) 1 else 0
            material.updateRow(dirty)
            nextShadowGeometry = nextShadowGeometry * 31 + if (material.usingRow) 1 else 0
            if (!view.isShown || material.usingRow) continue
            view.getLocationInWindow(shadowPosition)
            nextShadowGeometry = nextShadowGeometry * 31 + shadowPosition[0]
            nextShadowGeometry = nextShadowGeometry * 31 + shadowPosition[1]
            nextShadowGeometry = nextShadowGeometry * 31 + view.width
            nextShadowGeometry = nextShadowGeometry * 31 + view.height
            if (view.background !== material) view.background = material
        }
        // The overlay has its own cached display list. Moving native children
        // does not invalidate it, even while their glass is redrawn correctly.
        if (nextShadowGeometry != shadowGeometry) {
            shadowGeometry = nextShadowGeometry
            shadow.invalidateSelf()
        }
        val material = visibleMaterial()
        if (!config.solidBarEnabled && material != null && (playing() || material.needsSample())) scheduleFrame()
    }
    fun restore() {
        active = false
        if (framePosted) Choreographer.getInstance().removeFrameCallback(frame)
        framePosted = false
        shadowGeometry = Long.MIN_VALUE
        skins.values.forEach { it.release() }; skins.clear()
        if (overlayAdded) root.overlay.remove(shadow)
        overlayAdded = false; surface = null; texture = null; videoLayer = null; posterLayers.clear()
    }
    private inner class Material(val owner: View, val original: Drawable?) : Drawable() {
        private var row: BilibiliStoryActionRow? = null
        var usingRow = false
            private set

        fun bindRow() {
            val next = BilibiliStoryActionRow.bind(owner, ids, row, ::paintStory)
            if (row !== next) {
                row?.release()
                row = next
                usingRow = false
            }
        }

        fun updateRow(dirty: Boolean) {
            val next = row?.sync(config, dirty) == true
            if (next || config.activeGlasmioFace == null) {
                singleControl?.release()
                singleControl = null
            }
            if (next && !usingRow) {
                PostureGlass.track(owner, false)
                node.discardDisplayList()
                shade.discardDisplayList()
                geometry = ""
                sampledTexture = null
            } else if (!next && usingRow) row?.release()
            usingRow = next
        }
        private val path = Path()
        private val glassEdge = io.github.offlineglass.rendering.NativeGlassEdge()
        private val rect = RectF()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var singleControl: io.github.offlineglass.hook.glasmio.GlasmioControls? = null
        private val node = RenderNode("Bilibili-story-danmaku-glass")
        private val shade = RenderNode("Bilibili-story-danmaku-shadow")
        private val lens by lazy { PostureGlass.shader(GlassHostLayout.ROUNDED_RECT_REFRACTION_SHADER) }
        private var released = false
        private val position = IntArray(2)
        private val sourcePosition = IntArray(2)
        private var pad = 0
        private var geometry = ""
        private val sourceToWindow = Matrix()
        private val ownerToWindow = Matrix()
        private val windowToOwner = Matrix()
        private val localSourceClip = Rect()
        private var rim: Shader? = null
        private var sampledTexture: TextureView? = null
        private var sampledX = Int.MIN_VALUE
        private var sampledY = Int.MIN_VALUE
        private fun paintStory(canvas: Canvas, target: View) {
            paintLayers(canvas, target, 0, true)
        }

        // The player and poster branches exclude all controls. Reuse their HWUI
        // nodes for both buttons and retain the native clipping during a swipe.
        private fun paintLayers(canvas: Canvas, target: View, inset: Int, retained: Boolean) {
            ownerToWindow.reset()
            target.transformMatrixToGlobal(ownerToWindow)
            if (!ownerToWindow.invert(windowToOwner)) return
            fun drawSource(source: View) {
                if (!source.isShown || source.alpha <= 0f || !source.getLocalVisibleRect(localSourceClip)) return
                val display = if (retained && source.matrix.isIdentity) SurfaceSafeScene.retained(source) else null
                var opacity = if (display == null) source.alpha else 1f
                var ancestor = source.parent as? View
                while (ancestor != null && ancestor !== root) {
                    opacity *= ancestor.alpha
                    ancestor = ancestor.parent as? View
                }
                if (opacity <= 0f) return
                sourceToWindow.reset()
                source.transformMatrixToGlobal(sourceToWindow)
                sourceToWindow.postConcat(windowToOwner)
                sourceToWindow.postTranslate(inset.toFloat(), inset.toFloat())
                val saved = canvas.save()
                try {
                    canvas.concat(sourceToWindow)
                    if (!canvas.clipRect(localSourceClip)) return
                    if (opacity < .999f) canvas.saveLayerAlpha(0f, 0f, source.width.toFloat(),
                        source.height.toFloat(), (opacity * 255).toInt())
                    if (display == null) source.draw(canvas) else {
                        canvas.translate(-source.left.toFloat(), -source.top.toFloat())
                        canvas.drawRenderNode(display)
                    }
                } finally { canvas.restoreToCount(saved) }
            }
            if (!retained || surface == null) videoLayer?.let(::drawSource)
            posterLayers.forEach(::drawSource)
        }
        fun needsSample(): Boolean {
            owner.getLocationInWindow(position)
            return texture != null && (sampledTexture !== texture ||
                position[0] != sampledX || position[1] != sampledY)
        }
        private fun shape() {
            rect.set(0f, 0f, owner.width.toFloat(), owner.height.toFloat())
            path.setBottomBarSquircle(rect, owner.height / 2f, -1f)
        }
        fun sample() {
            if (released) return
            texture?.takeIf { it.isAvailable }?.let {
                sampledTexture = it
                owner.getLocationInWindow(position)
                sampledX = position[0]; sampledY = position[1]
                invalidateSelf()
                return
            }
        }
        override fun draw(canvas: Canvas) {
            if (!canvas.isHardwareAccelerated || owner.width <= 0 || owner.height <= 0) return
            // The full action row may be unavailable on the first story frame.
            // Use the selected optics even when only the input is bound.
            if (config.activeGlasmioFace != null) {
                if (usingRow) return
                val control = singleControl ?: io.github.offlineglass.hook.glasmio.GlasmioControls().also {
                    singleControl = it
                    PostureGlass.track(owner, false)
                    shade.discardDisplayList()
                    shadow.invalidateSelf()
                    node.setRenderEffect(null)
                    geometry = ""
                }
                node.setPosition(0, 0, owner.width, owner.height)
                val frame = node.beginRecording()
                try {
                    frame.drawColor(Color.BLACK)
                    paintLayers(frame, owner, 0, false)
                } finally { node.endRecording() }
                control.draw(owner, canvas, config, true, node, 0f, 0f, owner.width, owner.height)
                return
            }
            shape()
            val dp = owner.resources.displayMetrics.density
            pad = NativeBackdropBlur.padding(minOf(config.blurRadius, 6f) * dp, 24f * dp * config.refractionPaddingScale).toInt()
            val width = owner.width; val height = owner.height
            val w = width + pad * 2; val h = height + pad * 2
            val liquid = config.liquidGlassEnabled && !config.solidBarEnabled
            if (liquid) PostureGlass.sync(lens, owner, config.postureEffectsEnabled,
                config.liquidViscosity, config.flowHorizontalStrength, config.flowVerticalStrength)
            val key = "$w:$h:$pad:${config.hashCode()}"
            // Uses the shared optical shader and continuous native glass outline.
            if (geometry != key || (liquid && PostureGlass.effectChanged(lens))) {
                geometry = key
                rim = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), intArrayOf(0x90FFFFFF.toInt(), 0x12FFFFFF, 0x48FFFFFF), null, Shader.TileMode.CLAMP)
                if (liquid) {
                    lens.setFloatUniform("size", width.toFloat(), height.toFloat())
                    lens.setFloatUniform("offset", -pad.toFloat(), -pad.toFloat())
                    lens.setFloatUniform("cornerRadii", height / 2f, height / 2f, height / 2f, height / 2f)
                    lens.setFloatUniform("safeSampleBounds", .5f, .5f, w - .5f, h - .5f)
                    lens.setFloatUniform("refractionHeight", 12f * dp)
                    lens.setFloatUniform("refractionAmount", -24f * dp * config.refractionScale)
                    lens.setFloatUniform("depthEffect", 0f)
                    lens.setFloatUniform("detachedGeometry", 0f, 0f, 0f)
                    lens.setFloatUniformExact("flowingLiquidEnabled", 1f)
                    lens.setFloatUniformExact("unifiedDropletPilot", 0f)
                    lens.setFloatUniformExact("directionalRimPilot", 0f)
                    lens.setFloatUniformExact("monotoneFlowPilot", 0f)
                    lens.setFloatUniformExact("flowMotionEnabled", 1f)
                    lens.setFloatUniform("continuousShape", 0f)
                }
                val blur = NativeBackdropBlur.effect(minOf(config.blurRadius, 6f) * dp)
                node.setRenderEffect(if (config.liquidGlassEnabled && !config.solidBarEnabled)
                    RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"), blur) else blur)
                shade.setPosition(0, 0, width + 160, height + 160)
                shade.setRenderEffect(RenderEffect.createBlurEffect(7f * dp, 7f * dp, Shader.TileMode.DECAL))
                val sc = shade.beginRecording(); sc.translate(80f, 80f)
                paint.color = 0x60000000; paint.style = Paint.Style.FILL; sc.drawPath(path, paint); shade.endRecording()
                shadow.invalidateSelf()
            }
            val liveTexture = texture?.takeIf { it.isAvailable && !config.solidBarEnabled }
            val liveLayer = videoLayer?.takeIf { liveTexture != null }
            if (liveLayer != null) {
                node.setPosition(0, 0, w, h)
                val recording = node.beginRecording()
                try {
                    recording.drawColor(Color.BLACK)
                    paintLayers(recording, owner, pad, false)
                } finally { node.endRecording() }
                val saved = canvas.save(); canvas.clipPath(path); canvas.translate(-pad.toFloat(), -pad.toFloat())
                canvas.drawRenderNode(node); canvas.restoreToCount(saved)
            }
            paint.style = Paint.Style.FILL; paint.color = if (config.solidBarEnabled) 0xFF1C1C20.toInt() else 0x251C1C20; canvas.drawPath(path, paint)
            if (config.outlineEnabled) glassEdge.draw(canvas, path, dp, true, .84f * config.darkBarHighlightStrength)
        }
        fun exclude(canvas: Canvas) {
            if (!owner.isShown) return
            shape(); owner.getLocationInWindow(position); root.getLocationInWindow(sourcePosition)
            val clip = Path(path); clip.offset((position[0] - sourcePosition[0]).toFloat(), (position[1] - sourcePosition[1]).toFloat())
            canvas.clipOutPath(clip)
        }
        fun shadow(canvas: Canvas) {
            if (!owner.isShown || !shade.hasDisplayList()) return
            owner.getLocationInWindow(position); root.getLocationInWindow(sourcePosition)
            val saved = canvas.save(); canvas.translate((position[0] - sourcePosition[0] - 80).toFloat(), (position[1] - sourcePosition[1] - 80).toFloat())
            canvas.drawRenderNode(shade); canvas.restoreToCount(saved)
        }
        fun release() {
            released = true
            singleControl?.release()
            singleControl = null
            row?.release()
            row = null
            PostureGlass.track(owner, false)
            if (owner.background === this || (usingRow && owner.background == null)) owner.background = original
            node.discardDisplayList(); shade.discardDisplayList()
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    companion object {
        @Volatile private var config = HookConfigReader.cachedSnapshot("tv.danmaku.bili")
            ?: HookConfigReader.startupSnapshot("tv.danmaku.bili") ?: GlassConfig()
        private var readAt = 0L
        private val reading = java.util.concurrent.atomic.AtomicBoolean(false)
        private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "LiquidTab-BiliStoryConfig").apply { isDaemon = true }
        }
        private fun refreshConfig(root: View) {
            val now = SystemClock.uptimeMillis()
            if (now - readAt < 1000L || !reading.compareAndSet(false, true)) return
            readAt = now
            val context = root.context.applicationContext
            worker.execute {
                try {
                    val next = HookConfigReader.read(context, "tv.danmaku.bili").normalized()
                    if (next != config) {
                        config = next
                        root.postInvalidateOnAnimation()
                    }
                }
                finally { reading.set(false) }
            }
        }
    }
}

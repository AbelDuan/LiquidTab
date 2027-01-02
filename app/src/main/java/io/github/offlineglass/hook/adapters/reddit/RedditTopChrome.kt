package io.github.offlineglass.hook.adapters.reddit

import io.github.offlineglass.rendering.snapshotRenderNode
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.glasmio.TopGradientView
import io.github.offlineglass.hook.adapters.home_glass.HomeEdgeColorGradient
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.hook.topbar.TopBarMaterialPolicy
import io.github.offlineglass.hook.topbar.TopBarRole
import java.lang.reflect.Method

/** Glass lives in the original DrawerLayout content layer. Native Compose owns input. */
internal class RedditTopChrome {
    private var overlay: FrameLayout? = null
    private var controls = emptyList<Control>()
    private var channels = emptyList<Control>()
    private var channelRow: Any? = null
    private var gradient: TopGradientView? = null
    private val tint = HomeEdgeColorGradient(top = true, topAlpha = 160)
    private var hasStrip = false
    val awaitingStrip get() = channels.isNotEmpty() && !hasStrip
    var channelStatus = "waiting"; private set
    private var owner: View? = null
    private var measuredWidth = 0
    private var config: GlassConfig? = null
    private var rejected = emptyList<Any>()
    private val ownerPosition = IntArray(2)
    private val overlayPosition = IntArray(2)
    var status = "waiting for home controls"; private set
    val ownsVisuals get() = controls.size == 2
    fun matches(native: List<RedditSemantics.TopControl>) = ownsVisuals && native.size == 2 &&
        controls.indices.all { controls[it].layout === native[it].entry.layout }

    fun bind(
        native: List<RedditSemantics.TopControl>, renderer: RedditSemantics.Binding?,
        drawer: RedditDrawer?, config: GlassConfig, strip: RedditSemantics.Channels?,
    ) {
        if (this.config != config) {
            this.config = config
            controls.forEach { it.host.refreshAdapterDerivedConfig() }
            channels.forEach { it.host.refreshAdapterDerivedConfig() }
        }
        if (native.size != 2 || renderer == null || drawer == null || drawer.showing) return
        val layouts = native.map { it.entry.layout }
        // Home is frequently recomposed underneath a departing shared search
        // element. Accessibility bounds are clipped or missing at this point.
        // Transfer native ownership to the new nodes before the first draw and
        // reuse the already measured hosts and foreground at this window size.
        if (ownsVisuals && owner === renderer.owner && layouts != rejected && !matches(native) &&
            measuredWidth == renderer.owner.width && controls.all { it.host.isAttachedToWindow }) {
            runCatching {
                layouts.forEach { check(RedditNativeLayer.bind(it, renderer.root.javaClass, renderer.draw.parameterTypes)) }
                controls.forEachIndexed { i, control ->
                    if (control.layout !== layouts[i]) {
                        RedditNativeLayer.retire(control.layout)
                        control.layout = layouts[i]
                        control.revision = null
                    }
                }
                renderer.invalidateLayers.invoke(null, renderer.root)
                renderer.owner.invalidate()
            }.onFailure {
                layouts.filter { layout -> controls.none { it.layout === layout } }.forEach(RedditNativeLayer::clear)
            }
        }
        if (matches(native) && measuredWidth == renderer.owner.width) {
            bindChannels(strip, renderer)
            controls.zip(native).forEach { (control, item) ->
                if (control.revision != item.revision && control.host.visibility == View.VISIBLE) {
                    runCatching { control.capture(renderer, item.revision) }
                }
            }
            return
        }
        if (layouts == rejected) return
        val bounds = native.map { it.bounds ?: return }
        if (bounds.any { it.width() < it.height() - 2 || it.top < 0 }) return
        val next = mutableListOf<Control>()
        runCatching {
            val scene = renderer.owner
            val manager = scene.javaClass.getMethod("getRectManager").invoke(scene)
                ?: error("home control position manager unavailable")
            val position = RedditReflection.method(manager.javaClass) {
                it.returnType == Long::class.javaPrimitiveType &&
                    it.parameterTypes.contentEquals(arrayOf(renderer.root.javaClass))
            } ?: error("home control placement contract unavailable")
            scene.getLocationOnScreen(ownerPosition)
            native.forEachIndexed { index, item ->
                val rect = bounds[index]
                val packed = position.invoke(manager, item.entry.layout) as Long
                val dx = rect.left - x(packed) - ownerPosition[0]
                val dy = rect.top - y(packed) - ownerPosition[1]
                val tolerance = (12 * scene.resources.displayMetrics.density).toInt()
                check(packed != UNPLACED && kotlin.math.abs(dx) <= tolerance && kotlin.math.abs(dy) <= tolerance) {
                    "home control placement ${x(packed)},${y(packed)} differs from ${rect.toShortString()}"
                }
                val control = Control(item.entry.layout, rect, scene, manager, position, dx, dy, index == 0)
                next += control
                control.capture(renderer, item.revision)
            }
            val container = overlay ?: object : FrameLayout(drawer.content.context) {
                override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean = false
            }.apply {
                clipChildren = false
                clipToPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                drawer.content.addView(this, FrameLayout.LayoutParams(-1, -1))
                this@RedditTopChrome.overlay = this
            }
            next.forEach { control ->
                check(RedditNativeLayer.bind(control.layout, renderer.root.javaClass, renderer.draw.parameterTypes)) {
                    "home control layer contract unavailable"
                }
                container.addView(control.host, FrameLayout.LayoutParams(control.width, control.height))
            }
            controls.forEach { old ->
                if (old.layout !in layouts) RedditNativeLayer.retire(old.layout)
                old.close()
            }
            controls = next
            owner = scene
            measuredWidth = scene.width
            status = "glass search and drawer button bound"
            bindChannels(strip, renderer)
            renderer.invalidateLayers.invoke(null, renderer.root)
            renderer.owner.invalidate()
        }.onFailure { error ->
            next.forEach {
                if (controls.none { old -> old.layout === it.layout }) RedditNativeLayer.clear(it.layout)
                it.close()
            }
            rejected = layouts
            status = "top controls unavailable: ${error.cause ?: error}"
        }
    }

    private fun bindChannels(strip: RedditSemantics.Channels?, renderer: RedditSemantics.Binding) {
        val container = overlay ?: return
        val basis = controls.firstOrNull() ?: return
        if (owner !== renderer.owner) return
        hasStrip = strip != null
        if (strip == null) {
            channelStatus = "absent"
            return
        }
        if (channelRow === strip.row && channels.size == strip.tabs.size &&
            channels.indices.all { channels[it].layout === strip.tabs[it].entry.layout }) {
            channels.forEachIndexed { i, control -> control.updateChannel(strip.tabs[i]) }
            channelStatus = "bound"
            return
        }
        val next = mutableListOf<Control>()
        val scene = renderer.owner
        val density = scene.resources.displayMetrics.density
        val gap = kotlin.math.round(3f * density).toInt()
        scene.getLocationOnScreen(ownerPosition)
        runCatching {
            if (channels.size == strip.tabs.size && channels.indices.all { i ->
                    channels[i].width == strip.tabs[i].bounds.width() - 2 * gap && channels[i].host.isAttachedToWindow
                }) {
                check(RedditNativeLayer.bind(strip.row, renderer.root.javaClass, renderer.draw.parameterTypes))
                channelRow?.takeUnless { it === strip.row }?.let(RedditNativeLayer::retire)
                channelRow = strip.row
                channels.forEachIndexed { i, control ->
                    control.layout = strip.tabs[i].entry.layout
                    control.updateChannel(strip.tabs[i])
                }
                renderer.invalidateLayers.invoke(null, renderer.root)
                scene.invalidate()
                channelStatus = "bound"
                return
            }
            for (tab in strip.tabs) {
                val rect = Rect(tab.bounds)
                if (rect.height() < 28 * density || rect.width() <= gap * 2) return
                val packed = basis.position.invoke(basis.manager, tab.entry.layout) as Long
                if (packed == UNPLACED) return
                val dx = rect.left - x(packed) - ownerPosition[0]
                val dy = rect.top - y(packed) - ownerPosition[1]
                if (kotlin.math.abs(dx) > 12 * density || kotlin.math.abs(dy) > 12 * density) return
                // Compose expands the accessibility target to 48dp. Inset only
                // the glass face, keeping the native hit area and its centre.
                val insetY = ((rect.height() - kotlin.math.round(32f * density).toInt()) / 2)
                    .coerceAtLeast(0)
                rect.inset(gap, insetY)
                next += Control(tab.entry.layout, rect, scene, basis.manager, basis.position,
                    dx + gap, dy + insetY, false, tab)
            }
            // The strip owns the native underline as well as both titles. Keep its
            // original pointer handlers and semantics, including the sort menu.
            check(RedditNativeLayer.bind(strip.row, renderer.root.javaClass, renderer.draw.parameterTypes))
            next.forEach { container.addView(it.host, FrameLayout.LayoutParams(it.width, it.height)) }
            channelRow?.takeUnless { it === strip.row }?.let(RedditNativeLayer::retire)
            channels.forEach { it.close() }
            channels = next
            channelRow = strip.row
            channelStatus = "bound"
            renderer.invalidateLayers.invoke(null, renderer.root)
            scene.invalidate()
        }.onFailure { failure ->
            if (channels !== next) {
                next.forEach { it.close() }
                if (channelRow !== strip.row) RedditNativeLayer.clear(strip.row)
            }
            channelStatus = "unavailable: ${failure.javaClass.simpleName}"
        }
    }

    private fun updateGradient(container: FrameLayout, scene: View, height: Int, visible: Boolean) {
        if (!visible || height <= 0) {
            gradient?.let { it.visibility = View.INVISIBLE; it.updateBlur(false, null) }
            return
        }
        val layer = gradient ?: TopGradientView(scene.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = tint
            container.addView(this, 0, FrameLayout.LayoutParams(-1, height))
            gradient = this
        }
        val params = layer.layoutParams
        if (params.height != height) {
            params.height = height
            layer.layoutParams = params
        }
        layer.visibility = View.VISIBLE
        val blur = config?.topGradientBlurEnabled == true
        if (!blur) tint.setDark(controls.first().host.isDarkGlass())
        layer.updateBlur(blur, scene)
    }

    fun frame(drawer: RedditDrawer?, homeVisible: Boolean, revealFraction: Float, sharedSearch: Boolean) {
        val container = overlay ?: return
        val scene = owner ?: return
        val drawerAlpha = drawer?.chromeFraction ?: 1f
        val top = scene.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
        val visible = homeVisible && scene.isAttachedToWindow && scene.isShown && drawerAlpha > 0f
        if (visible) {
            scene.getLocationOnScreen(ownerPosition)
            container.getLocationOnScreen(overlayPosition)
        }
        val rowTop = top - overlayPosition[1]
        updateGradient(container, scene, rowTop, visible && scene.hasWindowFocus())
        val search = controls.lastOrNull()
        val searchPosition = if (visible && search != null) search.position() else UNPLACED
        val scrollAlpha = if (search == null || searchPosition == UNPLACED) 0f else {
            val y = y(searchPosition) + ownerPosition[1] - overlayPosition[1] + search.offsetY
            search.restingTop = maxOf(search.restingTop, y)
            val travel = (search.restingTop + search.height - rowTop).coerceAtLeast(1)
            (1f - (search.restingTop - y).coerceAtLeast(0).toFloat() / travel).coerceIn(0f, 1f)
        }
        val alpha = scrollAlpha * drawerAlpha * revealFraction
        channels.forEach { control ->
            val packed = if (alpha > 0f && hasStrip) control.position() else UNPLACED
            val host = control.host
            if (packed == UNPLACED) {
                host.visibility = View.INVISIBLE
            } else {
                val base = y(packed) + ownerPosition[1] - overlayPosition[1] + control.offsetY
                val searchBottom = y(searchPosition) + ownerPosition[1] - overlayPosition[1] +
                    (search?.offsetY ?: 0) + (search?.height ?: 0)
                val reveal = ((base + control.height - searchBottom) / control.height.toFloat()).coerceIn(0f, 1f)
                host.visibility = if (reveal > 0f) View.VISIBLE else View.INVISIBLE
                host.translationX = (x(packed) + ownerPosition[0] - overlayPosition[0] + control.offsetX).toFloat()
                host.translationY = maxOf(base, searchBottom, rowTop).toFloat()
                host.alpha = alpha * reveal
            }
        }
        controls.forEach { control ->
            val packed = if (alpha <= 0f) UNPLACED else if (control === search) searchPosition else control.position()
            val left = x(packed) + ownerPosition[0] - overlayPosition[0] + control.offsetX + control.centerInset
            val base = y(packed) + ownerPosition[1] - overlayPosition[1] + control.offsetY
            val shifted = (base - (control.height * .18f) * (1f - drawerAlpha)).coerceAtLeast(rowTop.toFloat())
            val show = packed != UNPLACED && !(control === search && sharedSearch)
            val host = control.host
            if (host.visibility != if (show) View.VISIBLE else View.INVISIBLE) {
                host.visibility = if (show) View.VISIBLE else View.INVISIBLE
            }
            if (!show) return@forEach
            if (host.translationX != left.toFloat()) host.translationX = left.toFloat()
            if (host.translationY != shifted) host.translationY = shifted
            if (host.alpha != alpha) host.alpha = alpha
        }
    }

    fun clear() {
        channelRow?.let(RedditNativeLayer::clear)
        channelRow = null
        channels.forEach { it.close() }
        channels = emptyList()
        gradient?.updateBlur(false, null)
        gradient = null
        channelStatus = "waiting"
        controls.forEach {
            RedditNativeLayer.clear(it.layout)
            it.close()
        }
        controls = emptyList()
        overlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlay = null
        owner = null
        rejected = emptyList()
        status = "waiting for home controls"
    }

    private inner class Control(
        var layout: Any, bounds: Rect, scene: View, val manager: Any, val position: Method,
        val offsetX: Int, val offsetY: Int, menu: Boolean,
        channel: RedditSemantics.Channel? = null,
    ) {
        private var title = channel?.title
        private var selected = channel?.selected == true
        private val titlePaint = if (channel != null)
            io.github.offlineglass.hook.navigation.TextNavigationStyle.labelPaint() else null
        val height = bounds.height()
        val width = if (menu) height else bounds.width()
        val centerInset = (bounds.width() - width) / 2
        // The native search Box applies 8.dp of padding outside its children.
        // Direct child recording starts inside that padding.
        private val artworkInset = if (menu) 0f else
            kotlin.math.round(8f * scene.resources.displayMetrics.density)
        var restingTop = bounds.top
        fun position(): Long = runCatching { position.invoke(manager, layout) as Long }.getOrDefault(UNPLACED)
        var revision: Int? = null
        private var artwork: Bitmap? = null
        private val pending = RenderNode("reddit-top-control-pending")
        private val material = TopBarMaterialPolicy(
            if (channel != null) TopBarRole.CHANNELS else if (menu) TopBarRole.MENU else TopBarRole.SEARCH,
            heightDp = height / scene.resources.displayMetrics.density,
            cornerRadiusPercent = 50f, iconOnly = menu, selectedAccent = channel != null,
        )
        private val state = object : AppNavigationState {
            override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
                if (!canvas.isHardwareAccelerated) return
                val text = title
                val paint = titlePaint
                if (text != null && paint != null) {
                    val accent = config?.takeIf { it.customAccentEnabled }?.customAccentColor
                        ?: if (frame.darkGlass) 0xffff895b.toInt() else 0xffc53800.toInt()
                    if (selected) {
                        paint.color = accent
                        paint.alpha = if (frame.darkGlass) 38 else 28
                        val radius = height * .5f
                        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
                    }
                    paint.color = if (selected) accent else if (frame.darkGlass) 0xffeeeeee.toInt() else 0xff272727.toInt()
                    paint.alpha = 255
                    paint.textSize = minOf(14f * frame.scaledDensity, height * .55f)
                    val available = (width - 12f * frame.density).coerceAtLeast(1f)
                    val measured = paint.measureText(text)
                    if (measured > available) paint.textSize *= available / measured
                    canvas.drawText(text, width * .5f, (height - paint.ascent() - paint.descent()) * .5f, paint)
                    return
                }
                artwork?.let { canvas.drawBitmap(it, -centerInset.toFloat(), 0f, null) }
            }
            override fun resolveBackdropScene(host: View): View = scene
            override fun backdropSceneViews(content: ViewGroup, hostIndex: Int) = listOf(scene)
            override val allowsSoftwareBackdropCapture get() = false
            override fun pauseBackdropWork(host: View) = !host.isShown || !host.hasWindowFocus()
            override fun pageAllowsNavigation(root: View?) = true
        }
        private val adapter = object : TargetAdapter {
            override val key = if (channel != null) "reddit-channel" else if (menu) "reddit-menu" else "reddit-search"
            override val ownsHostLayout = true
            override val ownsNavigationDrawing = true
            override val skipNavigationSnapshot = true
            override val managesHostSiblingOrder = true
            override val allowsSystemBackgroundBlur = false
            override val retainsExistingBackdropRenderNode = true
            override fun createNavigationState(context: Context) = state
            override fun normalizeConfig(config: GlassConfig) = material.apply(config)
            override fun pushedConfig() = this@RedditTopChrome.config?.let(material::apply)
        }
        val host = GlassHostLayout(scene.context, config!!, 1, navigationSource = null,
            sliderEnabled = false, adapterOverride = adapter).apply {
            visibility = View.INVISIBLE
            clipChildren = false
            clipToPadding = false
        }

        fun updateChannel(tab: RedditSemantics.Channel) {
            if (title == tab.title && selected == tab.selected) return
            title = tab.title
            selected = tab.selected
            host.invalidate()
        }

        fun capture(renderer: RedditSemantics.Binding, revision: Int) {
            // Drawing the direct children preserves the label, icon and badge while
            // excluding the native border, fill and ripple on the control itself.
            val children = RedditLayoutBranch.children(layout)
            check(children.isNotEmpty()) { "native control foreground is unavailable" }
            pending.setPosition(0, 0, width + 2 * centerInset, height)
            val wrapper = renderer.canvasType.getConstructor().newInstance()
            val canvas = pending.beginRecording(width + 2 * centerInset, height)
            try {
                canvas.translate(artworkInset, artworkInset)
                renderer.canvasField.set(wrapper, canvas)
                children.forEach { renderer.draw.invoke(it, wrapper, null) }
            } finally {
                renderer.canvasField.set(wrapper, Canvas())
                pending.endRecording()
            }
            // A retained child display list can be discarded by Compose when the
            // drawer takes focus. Keep immutable foreground pixels across that change.
            artwork = try {
                snapshotRenderNode(pending, width + 2 * centerInset, height) ?: return
            } finally {
                pending.discardDisplayList()
            }
            this.revision = revision
            host.invalidate()
        }

        fun close() {
            (host.parent as? ViewGroup)?.removeView(host)
            artwork = null
            pending.discardDisplayList()
        }
    }

    companion object {
        private const val UNPLACED = 9223372034707292159L
        private fun x(position: Long) = (position shr 32).toInt()
        private fun y(position: Long) = position.toInt()
    }
}

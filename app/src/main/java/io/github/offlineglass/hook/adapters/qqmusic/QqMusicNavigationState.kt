package io.github.offlineglass.hook.adapters.qqmusic

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-renderer state. Selection is resolved by item identity (the semantic
 * getItem/getSelectedItem accessors return the same instance for the selected
 * cell) and artwork is read from each cell's own view tree — never from the
 * obfuscated holder accessors that QQMusic renames between builds.
 */
internal class QqMusicNavigationState(private val host: GlassHostLayout) : AppNavigationState {
    /**
     * A host that already owns the native navigation row is the bar, never the
     * player panel. Falling back to the host's own subtree before the row is
     * bound matched the minibar nested in the shell, so prepare() returned
     * early for the real bar and its artwork stayed empty.
     */
    private val isPlayer get() = host.adapterNavigationSource == null &&
        QqMusicBinding.isPlayerRoot(host)
    private val idleLabel = intArrayOf(android.R.attr.state_enabled, -android.R.attr.state_selected)
    private val selectedLabel = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_selected)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val labelBounds = Rect()
    private val holders = HashMap<View, QqMusicBinding.Artwork>()
    private val nativeIcons = HashMap<View, QqMusicBinding.NativeIconPair>()
    private var artworkStamp = 0
    private var lastCells: List<View> = emptyList()
    private var boundKeys = IntArray(0)
    private var observedCells: List<View> = emptyList()
    private fun currentCells(source: ViewGroup): List<View> {
        if (!QqMusicBinding.isNavigation(source)) return emptyList()
        var count = 0
        for (i in 0 until source.childCount) {
            val cell = source.getChildAt(i)
            if (cell.tag !is Int || cell.visibility != View.VISIBLE) continue
            if (observedCells.getOrNull(count++) !== cell) return cells(source).also { observedCells = it }
        }
        if (count != observedCells.size) observedCells = cells(source)
        return observedCells
    }
    private val contentInsets = QqMusicContentInsets()
    private val sceneLocation = IntArray(2)
    private val hostLocation = IntArray(2)
    private var recordedScene: java.lang.ref.WeakReference<View>? = null
    private var recordedGeometry = Long.MIN_VALUE
    private var recordedPage = -1
    private var samplingScene: View? = null
    private var samplingSources: QqMusicBackdropSources.Sources? = null
    private val hostVisibleBounds = Rect()
    private val independentBounds = Rect()
    private var independentCoversHost = false
    private var videoScrollHideActive = false

    private fun sceneGeometry(scene: View): Long {
        scene.getLocationInWindow(sceneLocation)
        host.getLocationInWindow(hostLocation)
        var stamp = 17L
        stamp = stamp * 31 + scene.width
        stamp = stamp * 31 + scene.height
        stamp = stamp * 31 + host.width
        stamp = stamp * 31 + host.height
        stamp = stamp * 31 + (sceneLocation[0] - hostLocation[0])
        stamp = stamp * 31 + (sceneLocation[1] - hostLocation[1])
        return stamp
    }

    // Retain the GPU scene reference, never a bitmap. Android updates its child
    // display lists normally; scrolling pixels stay live without a second sweep.
    override fun canReuseLiveBackdrop(selectedIndex: Int): Boolean {
        val scene = samplingScene ?: return false
        if (samplingSources?.descendants != null) return false
        return recordedPage == selectedIndex && recordedScene?.get() === scene &&
            recordedGeometry == sceneGeometry(scene)
    }

    override fun retainHomeBackdrop(selectedIndex: Int): Boolean {
        val scene = resolveBackdropScene(host) ?: return false
        return recordedPage == selectedIndex && recordedScene?.get() === scene &&
            recordedGeometry == sceneGeometry(scene)
    }

    override fun skipLiveBackdrop(selectedIndex: Int): Boolean {
        val scene = resolveBackdropScene(host)
        val sources = scene?.let(QqMusicBackdropSources::forScene)
        val covered = sources?.independent?.let { independent ->
            independent.isNotEmpty() && host.getGlobalVisibleRect(hostVisibleBounds) && independent.any {
                it.isShown && it.alpha > 0.001f && it.getGlobalVisibleRect(independentBounds) &&
                    independentBounds.contains(hostVisibleBounds)
            }
        } == true
        if (scene !== samplingScene || sources !== samplingSources || covered != independentCoversHost) {
            samplingScene = scene
            samplingSources = sources
            independentCoversHost = covered
            host.invalidateOpticalSceneForAdapter()
        }
        // Under a full-coverage compositor view, native siblings behind that
        // view are not the visible backdrop. Let the real page show through.
        return covered || scene == null || sources?.descendants?.isEmpty() == true
    }

    override val backdropSceneViewsAreDescendants = true

    // The scene recorder consumes the list synchronously before the next host pass.
    private val visibleLayers = ArrayList<View>()
    override fun backdropSceneViews(content: ViewGroup, hostIndex: Int): List<View>? {
        visibleLayers.clear()
        return samplingSources?.descendants?.filterTo(visibleLayers) { candidate ->
            if (candidate.width <= 0 || candidate.height <= 0) return@filterTo false
            var current: View? = candidate
            while (current != null && current !== content) {
                if (current.visibility != View.VISIBLE || current.alpha <= 0.001f) return@filterTo false
                current = current.parent as? View
            }
            current === content
        }
    }

    override fun backdropSceneBaseColor(scene: View, fallback: Int): Int =
        // Excluded compositor content is still drawn beneath us by QQMusic. A
        // backing colour here would cover it with an opaque white/black strip.
        if (samplingSources?.descendants != null) android.graphics.Color.TRANSPARENT
        else (scene.background as? android.graphics.drawable.ColorDrawable)?.color ?: fallback

    override fun onLiveBackdropRecorded(selectedIndex: Int) {
        val scene = resolveBackdropScene(host) ?: return
        recordedScene = java.lang.ref.WeakReference(scene)
        recordedGeometry = sceneGeometry(scene)
        recordedPage = selectedIndex
    }

    override fun allowsHostTouch() = !isPlayer
    override val allowsSoftwareBackdropCapture = false
    override fun drawsNavigationContent() = !isPlayer
    override fun suppressRedrawnSource() = !isPlayer
    // Keep the blurred backdrop layer that gives the moving pill its glass optics,
    // while excluding the hidden native row that caused blue icon ghosts.
    override fun drawHiddenTabsInIndicatorScene(hybridBackdrop: Boolean) = !isPlayer
    override fun includeNavigationInIndicatorScene(surfaceActive: Boolean) = !isPlayer
    private var foregroundIdle = false

    override fun drawForeground(canvas: Canvas, frame: AdapterNavigationFrame,
        selectionPath: android.graphics.Path, drawSource: () -> Unit): Boolean {
        if (isPlayer) return false
        val save = canvas.save()
        // This bar draws its own icons for every slot, including the active one
        // the selection pill sits under. Clipping the pill out painted the row
        // and then erased the active slot, which is what "no icon on the
        // selected tab" looked like; the artwork is sized to sit inside it.
        foregroundIdle = true
        try { draw(canvas, frame) } finally {
            foregroundIdle = false
            canvas.restoreToCount(save)
        }
        return true
    }

    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int? {
        if (isPlayer) return 0
        source ?: return null
        return QqMusicSelection.index(source, currentCells(source)) { it.tag as? Int }
            ?.takeIf { it in 0 until slotCount }
    }

    /**
     * Fills the per-cell artwork the bar draws from.
     *
     * draw() runs from two places: the shared bar renderer, which calls
     * prepare() first, and the adapter's own foreground pass, which does not.
     * QQMusic takes the second path, so this ran only from prepare and the bar
     * stayed empty with five cells and no icons. Both entry points now share
     * one fill, and draw() can rely on it.
     */
    private fun ensureArtwork(source: ViewGroup) {
        val current = cells(source)
        val stamp = holders.values.fold(host.resources.configuration.hashCode()) { hash, art ->
            art.icons.fold(hash) { value, icon -> 31 * value + System.identityHashCode(icon.drawable) }
        }
        if (current == lastCells && stamp == artworkStamp &&
            current.indices.all { current[it].tag == boundKeys[it] }) return
        holders.clear()
        lastCells = current
        boundKeys = IntArray(current.size) { current[it].tag as Int }
        nativeIcons.clear()
        for (cell in current) {
            holders[cell] = runCatching { QqMusicBinding.extractArtwork(cell) }
                .onFailure {
                    io.github.offlineglass.hook.compat.XposedBridge.log(
                        "[OfflineGlass][QqMusic] artwork failed for " +
                            cell.javaClass.simpleName + ": " + it)
                }
                .getOrNull() ?: QqMusicBinding.Artwork(emptyList(), null, emptyList())
            runCatching { QqMusicBinding.nativeIconPair(source, cell) }
                .getOrNull()?.let { nativeIcons[cell] = it }
        }
        artworkStamp = holders.values.fold(host.resources.configuration.hashCode()) { hash, art ->
            art.icons.fold(hash) { value, icon -> 31 * value + System.identityHashCode(icon.drawable) }
        }
        if (barDiag < 3) {
            barDiag++
            io.github.offlineglass.hook.compat.XposedBridge.log(
                "[OfflineGlass][QqMusic] artwork cells=" + current.size +
                    " icons=" + current.map { holders[it]?.icons?.count { icon -> icon.drawable != null } })
        }
    }

    private var barDiag = 0

    override fun prepare(source: ViewGroup?, schedule: (Long, () -> Unit) -> Unit) {
        if (source == null) return
        ensureArtwork(source)
    }

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int,
        surfaceColor: () -> Int,
    ) {
        if (!enabled) {
            if (videoScrollHideActive) {
                videoScrollHideActive = false
                this.host.adapterCancelScrollStopHide()
            }
            contentInsets.restore()
            return
        }
        if (isPlayer) {
            QqMusicPlayerGlass.updateGeometry(this.host)
            return
        }
        source ?: return
        val shell = source.parent as? ViewGroup ?: return
        QqMusicNativeChrome.clear(shell, this.host.config)
        QqMusicPlayerGlass.attach(shell)
        // Hidden native cells remain controller endpoints, but must not receive real
        // touches outside the floating glass panel. performClick still invokes listeners.
        if (source.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            source.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (source.isClickable) source.isClickable = false
        val cells = currentCells(source)
        cells.forEach { if (it.isClickable) it.isClickable = false }
        val count = cells.size
        val nativeSelection = QqMusicSelection.index(source, cells) { it.tag as? Int }
        val pageVisible = QqMusicNativeChrome.navigationPageVisible(source)
        val videoPage = pageVisible && nativeSelection == 1
        if (videoPage != videoScrollHideActive) {
            videoScrollHideActive = videoPage
            if (videoPage) this.host.adapterOnScrollStopHidePageEntered(1_500L)
            else this.host.adapterCancelScrollStopHide()
        }
        contentInsets.update(source, (nativeSelection ?: selected()).takeIf {
            pageVisible && it in 0..4
        })
        if (count in 2..7) this.host.updateAdapterSlotCount(count, resolveSelectedIndex(source, count) ?: 0)
    }

    override fun onHostFrame(host: View) {
        if (this.host.config.enabled && isPlayer) QqMusicPlayerGlass.updateGeometry(this.host)
    }

    override fun setNativeBarTouchable(view: View?, touchable: Boolean) = true

    override fun dispatchNativeNavigationTap(
        host: GlassHostLayout, source: ViewGroup?, index: Int, slotCount: Int,
    ): Boolean {
        if (isPlayer || source == null) return false
        return currentCells(source).getOrNull(index)?.performClick() == true
    }

    override fun resolveBackdropScene(host: View) = this.host.adapterNavigationSource?.let(QqMusicNativeChrome::scene)

    // A missing app-specific backdrop must never suppress the whole glass panel.
    // Live sampling can fall back to the host's actual parent scene independently.
    override fun beforeHostDraw(host: View, source: ViewGroup?) =
        nativeContentAllowsNavigation()

    override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?): Boolean {
        return nativeContentAllowsNavigation() && (isPlayer || !videoScrollHideActive || !host.msgScrolledToStop)
    }

    private fun nativeContentAllowsNavigation(): Boolean {
        val source = host.adapterNavigationSource ?: return false
        return source.isAttachedToWindow && source.isShown && source.width > 0 && source.height > 0 &&
            (if (isPlayer) source.alpha > 0.001f && QqMusicPlayerGlass.hasVisibleNativeContent(source)
            else currentCells(source).size >= 2 && QqMusicNativeChrome.navigationPageVisible(source))
    }

    override fun handleSystemBack(host: View): Boolean {
        if (isPlayer || !videoScrollHideActive || !nativeContentAllowsNavigation()) return false
        this.host.adapterOnScrollStopHidePageEntered(1_500L)
        this.host.postInvalidateOnAnimation()
        return true
    }

    override fun forceNavigationBarImmersed(host: GlassHostLayout): Boolean {
        // Both renderer listeners use one page decision, so a hidden navigation
        // panel cannot restore an inset while a sub-page still displays its player.
        val source = host.adapterNavigationSource ?: return false
        var shell: View? = source
        while (shell != null && shell.javaClass.name != QqMusicNativeChrome.SHELL_CLASS) shell = shell.parent as? View
        val group = shell as? ViewGroup ?: return false
        val nav = QqMusicNativeChrome.navigation(group)
        val player = QqMusicNativeChrome.player(group)
        return host.config.enabled && ((nav?.isShown == true && QqMusicNativeChrome.navigationPageVisible(nav)) ||
            (player?.isShown == true && player.alpha > 0.001f && player.height > 0 &&
                QqMusicPlayerGlass.hasVisibleNativeContent(player)))
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        if (isPlayer) return
        val source = host.adapterNavigationSource ?: return
        ensureArtwork(source)
        val current = cells(source)
        val iconSize = if (frame.glasmio) frame.glasmioIconPx else min(28f * frame.density * frame.iconScale, frame.height * 0.52f) * 1.32f
        val textSize = frame.textSize * frame.scaledDensity
        val hasLabel = !frame.iconOnly
        val labelGap = 2f * frame.density
        val totalHeight = iconSize + if (hasLabel) labelGap + textSize else 0f
        val iconTop = (frame.height - totalHeight) / 2f - if (hasLabel) 2f * frame.density else 0f
        for ((visual, index) in frame.enabledIndices.withIndex()) {
            val cell = current.getOrNull(index) ?: continue
            val art = holders[cell] ?: continue
            val center = 4f * frame.density + (visual + 0.5f) * frame.slotWidth
            // The shared helper moves the active slot into the collapsed circle
            // and fades the others out; drawing every slot here kept the whole
            // row inside the compact shape.
            val save = frame.beginFeedArtwork(canvas, visual, index, center)
            if (save < 0) continue
            canvas.scale(frame.extraScale, frame.extraScale, center, frame.height / 2f)
            val image = art.primary ?: art.icons.firstOrNull { it.visibility == View.VISIBLE && it.drawable != null }
                ?: art.icons.firstOrNull { it.drawable != null }
            val pair = nativeIcons[cell]
            // The selected drawable can be empty on this app (measured 0x0), and
            // drawing it left the active slot blank; use the normal artwork then.
            fun sized(d: android.graphics.drawable.Drawable?) =
                d?.takeIf { it.intrinsicWidth > 0 && it.intrinsicHeight > 0 }
            val paired = pair?.let { binding ->
                val preferred = if (foregroundIdle) binding.normal else binding.selected
                sized(preferred) ?: sized(binding.normal)
            }
            (paired ?: sized(image?.drawable))?.let { drawable ->
                val oldState = drawable.state.clone()
                val oldFilter = drawable.colorFilter
                val oldAlpha = drawable.alpha
                // QQMusic applies night/skin colours on the ImageView, after
                // loading the resource. Reuse that native presentation as well.
                drawable.colorFilter = image?.colorFilter
                // The active cell's native view is often faded out (alpha 0)
                // because QQMusic highlights it elsewhere; copying that alpha
                // drew the icon fully transparent. Keep the artwork visible and
                // let the colour filter carry the selected tint.
                drawable.alpha = image?.imageAlpha?.takeIf { it > 0 } ?: 255
                image?.drawableState?.let { drawable.state = it }
                val oldBounds = Rect(drawable.bounds)
                val ratio = if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0)
                    drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight else 1f
                val w = if (ratio > 1f) iconSize else iconSize * ratio
                val h = if (ratio > 1f) iconSize / ratio else iconSize
                val artworkTop = if (hasLabel) iconTop else (frame.height - h) / 2f
                drawable.setBounds((center - w / 2).roundToInt(), artworkTop.roundToInt(),
                    (center + w / 2).roundToInt(), (artworkTop + h).roundToInt())
                try { drawable.draw(canvas) } finally {
                    drawable.bounds = oldBounds
                    drawable.state = oldState
                    drawable.colorFilter = oldFilter
                    drawable.alpha = oldAlpha
                }
            }
            if (hasLabel) art.label?.let { label ->
                labelPaint.color = label.textColors.getColorForState(if (foregroundIdle) idleLabel else selectedLabel,
                    label.currentTextColor)
                labelPaint.typeface = label.typeface
                labelPaint.textSize = textSize
                // The font ascent includes blank space above the visible glyphs.
                // Anchor their actual top 1dp below the icon, without moving iconTop.
                val text = frame.localizeNavigationLabel(label.text.toString())
                labelPaint.getTextBounds(text, 0, text.length, labelBounds)
                val baseline = iconTop + iconSize + frame.density - labelBounds.top
                canvas.drawText(text, center, baseline, labelPaint)
            }
            for (badge in art.badges) {
                if (badge.visibility != View.VISIBLE || badge.alpha <= 0.001f || badge.width <= 0 || badge.height <= 0) continue
                val badgeSave = canvas.save()
                canvas.translate(center + iconSize * 0.25f, iconTop - 2f * frame.density)
                val scale = min(1f, (24f * frame.density) / badge.width)
                canvas.scale(scale, scale)
                badge.draw(canvas)
                canvas.restoreToCount(badgeSave)
            }
            canvas.restoreToCount(save)
        }
    }

    override fun dispose() {
        samplingScene = null
        samplingSources = null
        visibleLayers.clear()
        host.adapterCancelScrollStopHide()
        videoScrollHideActive = false
        recordedScene = null
        recordedGeometry = Long.MIN_VALUE
        contentInsets.restore()
        holders.clear()
        nativeIcons.clear()
        lastCells = emptyList()
        boundKeys = IntArray(0)
        observedCells = emptyList()
    }

    companion object {
        fun cells(source: ViewGroup): List<View> {
            if (!QqMusicNativeChrome.isNavigation(source)) return emptyList()
            // natively generated item roots are tagged with controller keys, in display order.
            val result = ArrayList<View>(source.childCount.coerceAtMost(7))
            for (index in 0 until source.childCount) {
                val cell = source.getChildAt(index)
                if (cell.tag is Int && cell.visibility == View.VISIBLE) result.add(cell)
            }
            return result
        }
    }
}

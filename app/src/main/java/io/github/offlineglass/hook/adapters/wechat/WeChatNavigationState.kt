package io.github.offlineglass.hook.adapters.wechat

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.AdapterBarLayout
import kotlin.math.roundToInt

/** Mutable WeChat resources belong to one host, not the process-wide adapter. */
internal class WeChatNavigationState : AppNavigationState {
    override val persistentRestingIndicatorFill = true
    override val retainHiddenSourceFillWhileExpanded = false
    private val tabsRenderer = WeChatTabsRenderer()
    private var badgeOverlay = java.lang.ref.WeakReference<WeChatBadgeOverlay>(null)
    private var badgeOwner = java.lang.ref.WeakReference<View>(null)
    private var pendingBadges: List<WeChatBadgeOverlay.Badge> = emptyList()
    private var stateDrawLogs = 0
    private var nativeDrawLogs = 0
    private var lastBadgeSignature: String? = null
    private val nativeBadges = arrayOfNulls<WeChatBadgeOverlay.Badge>(4)
    private var nativeBadgeLogs = 0
    private val sceneResume = WeChatGlassSceneResume()
    private var managerEnglishLabels = false
    private var selectedArtwork = false
    private var artworkDark = false
    private var artworkHost = java.lang.ref.WeakReference<io.github.offlineglass.hook.GlassHostLayout>(null)

    override fun includeNavigationInIndicatorScene(surfaceActive: Boolean): Boolean = true

    override fun drawForeground(canvas: Canvas, frame: io.github.offlineglass.hook.adapters.AdapterNavigationFrame,
        selectionPath: android.graphics.Path, drawSource: () -> Unit): Boolean {
        artworkDark = frame.darkGlass
        selectedArtwork = false
        if (selectionPath.isEmpty) { drawSource(); return true }
        val host = artworkHost.get()
        val opticalMix = if (canvas.isHardwareAccelerated && host?.hasUsableBackdrop() == true &&
            host.config.backdropCapture && !host.config.solidBarEnabled) frame.navigationOpticalMix else 0f
        val outside = canvas.save()
        try {
            canvas.clipOutPath(selectionPath)
            drawSource()
        } finally { canvas.restoreToCount(outside) }
        // The selected row is already inside the refracting RenderNode. Only
        // draw a direct fallback when the optical pass is unavailable/fading.
        if (opticalMix < 1f) {
            val inside = canvas.save()
            try {
                selectedArtwork = true
                canvas.clipPath(selectionPath)
                if (opticalMix > 0f) canvas.saveLayerAlpha(0f, 0f, frame.width.toFloat(), frame.height.toFloat(),
                    ((1f - opticalMix) * 255f).toInt())
                drawSource()
            } finally {
                selectedArtwork = false
                canvas.restoreToCount(inside)
            }
        }
        return true
    }
    private val frostController = WeChatNativeFrostController()
    private val miniProgramDetector = WeChatMiniProgramDetector()
    private val foldController = WeChatFoldController()

    override fun animatedBarLayout(base: AdapterBarLayout?, width: Int, height: Int): AdapterBarLayout? =
        foldController.layout(width, height) ?: base
    private val contentTargetProbe = WeChatContentTargetProbe()
    private val veilController = WeChatVeilController()
    private val visualOrchestrator = WeChatVisualOrchestrator()
    private val contactsEndLayout = WeChatContactsEndLayout()
    private val recentDrawerDetector = WeChatRecentDrawerDetector()
    private var currentNavigationSource: ViewGroup? = null
    private var recentBackdropHeld = false
    private var recordedIndicatorDark: Boolean? = null
    private var recentVisible = false
    private var recentVisibleFraction = 0f
    private var recentGeometryMoving = false
    private var refreshBackdropUntil = 0L
    private var usePanelBackdrop = false

    override fun beforeHostDraw(host: View, source: ViewGroup?): Boolean {
        if (artworkHost.get() !== host) artworkHost = java.lang.ref.WeakReference(host as? io.github.offlineglass.hook.GlassHostLayout)
        currentNavigationSource = source
        // The taskbar header retains a visible sliver at list top. Its 2%
        // theme guard must not replace the resting lens's material input.
        // Only an expanded drawer or an actual bar transition needs the
        // panel-composed optical scene; ordinary scroll keeps the tinted row.
        usePanelBackdrop = recentVisible ||
            (host as? io.github.offlineglass.hook.GlassHostLayout)?.barVisibilityAnimating == true
        return true
    }

    override fun indicatorUsesPanelBackdrop(): Boolean = usePanelBackdrop

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int,
        enabled: Boolean, density: Float,
        barHeightPx: Int,
        surfaceColor: () -> Int,
    ) {
        // WeChat draws its tab labels through drawNativeNavigation(), bypassing
        // the regular adapter draw(frame) callback. Refresh the language here
        // on the shared host's live pre-draw path so the switch takes effect
        // without restarting WeChat.
        val glass = host as? io.github.offlineglass.hook.GlassHostLayout
        val config = glass?.config
        glass?.let { sceneResume.update(it, enabled, source?.parent as? View) }
        managerEnglishLabels = config?.localizeNavigationLabels ?: managerEnglishLabels
        currentNavigationSource = source
        if (enabled && tabsRenderer.discoveryDotChanged(source)) glass?.invalidateNavigationSnapshot()
        val page = selected()
        contactsEndLayout.update(host, source, enabled, density)
        // Hold theme classification before the 25% threshold starts the exit.
        // Native taskbar colours change as soon as the pull-down begins.
        val visibleFraction = recentDrawerDetector.visibleHeightFraction(host.rootView as? ViewGroup)
        recentBackdropHeld = visibleFraction >= 0.02f
        val open = visibleFraction >= 0.25f
        recentGeometryMoving = visibleFraction != recentVisibleFraction
        recentVisibleFraction = visibleFraction
        val now = android.os.SystemClock.uptimeMillis()
        if (open != recentVisible) {
            recentVisible = open
            refreshBackdropUntil = now + 800L
        }
        if (now < refreshBackdropUntil && host.isShown) host.postInvalidateOnAnimation()
        glass?.let { foldController.adjust(it, page, density, recentVisible) }
        glass?.let { if (it.parent != null) ensureBadgeOverlay(it).badgeEnabled = enabled }
        visualOrchestrator.update(
            host, source, selected, enabled, density,
            foldController, contentTargetProbe, veilController, surfaceColor,
        )
    }

    override fun drawAppBadgeOverlay(canvas: Canvas, host: View, contentScale: Float) {
        if (host is io.github.offlineglass.hook.GlassHostLayout) foldController.drawAction(canvas, host)
    }

    override fun interceptNavigationTouch(host: View, event: android.view.MotionEvent): Boolean? =
        (host as? io.github.offlineglass.hook.GlassHostLayout)?.let { foldController.touchAction(it, event) }

    override fun syncVisibilityCompanion(host: View, selectedIndex: Int): Boolean {
        if (host is io.github.offlineglass.hook.GlassHostLayout) foldController.syncHost(host)
        return false // Keep the shared optical surfaces in sync as well.
    }

    override fun onHostFocusLost() {
        foldController.restoreAllWeChatFoldBarTranslations()
        foldController.weChatFoldBarTarget = null
        foldController.weChatFoldBarTouchProxy?.hideWithHost()
    }

    override fun onHostWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) artworkHost.get()?.let(sceneResume::wake) else sceneResume.suspend()
    }

    override fun onHostDetached() {
        sceneResume.suspend()
        contactsEndLayout.clear()
        foldController.dispose()
        contentTargetProbe.clear()
        veilController.clearContacts()
        veilController.clearChatList()
        veilController.clearNavigationBlend()
        badgeOverlay?.get()?.let { overlay ->
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        badgeOverlay = java.lang.ref.WeakReference<WeChatBadgeOverlay>(null)
        badgeOwner = java.lang.ref.WeakReference<View>(null)
        pendingBadges = emptyList()
        nativeBadges.fill(null)
    }

    override fun transientPageAllowsNavigation(activity: android.app.Activity?): Boolean =
        !recentDrawerDetector.isVisible(activity) && !miniProgramDetector.isVisible(activity)

    // Freeze theme classification only. Retaining a RenderNode does not freeze
    // its children, and keeping its old origin clips the incoming bar's bottom.
    override fun deferThemeDetection(now: Long): Boolean = recentBackdropHeld
    override fun forceDarkMode(selectedIndex: Int): Boolean? =
        if (recentBackdropHeld) recordedIndicatorDark else null

    override fun forceLiveBackdropFrame(selectedIndex: Int): Boolean =
        recentGeometryMoving || android.os.SystemClock.uptimeMillis() < refreshBackdropUntil


    // Record both optical scenes from the same live backdrop throughout entry
    // and exit, including final resting coordinates on otherwise static lists.
    override fun reuseCombinedIndicatorScene(surfaceActive: Boolean): Boolean = true
    override fun combinedIndicatorSceneNeedsRecord(
        backdrop: android.graphics.Bitmap?, navigation: android.graphics.Bitmap?, signature: Long,
        width: Int, height: Int, dark: Boolean, hasDisplayList: Boolean,
    ): Boolean = true

    override fun onCombinedIndicatorSceneRecorded(
        backdrop: android.graphics.Bitmap?, navigation: android.graphics.Bitmap?, signature: Long,
        width: Int, height: Int, dark: Boolean,
    ) {
        if (!recentBackdropHeld) recordedIndicatorDark = dark
    }
    override fun suppressHostNativeChrome(source: ViewGroup?, root: View, selected: Int) {
        frostController.suppress(source, root, selected)
    }

    override fun drawNativeNavigation(canvas: Canvas, source: ViewGroup, density: Float): Boolean {
        return drawNativeNavigation(canvas, source, density, false)
    }

    override fun drawNativeNavigation(canvas: Canvas, source: ViewGroup, density: Float, forOptics: Boolean): Boolean {
        val collected = ArrayList<WeChatTabsRenderer.BadgeSpec>(4)
        if (nativeDrawLogs < 8) {
            nativeDrawLogs++
            android.util.Log.i("LiquidTabWeChatTop", "nativeDraw optics=$forOptics source=${source.width}x${source.height} " +
                "matrix=${canvas.matrix.toShortString()}")
        }
        tabsRenderer.draw(canvas, source, density, selectedArtwork = forOptics || selectedArtwork, dark = artworkDark,
            managerEnglishLabels = managerEnglishLabels,
            iconOnly = artworkHost.get()?.config?.let { it.bottomBarIconOnly || it.iconOnly } == true,
            badges = if (forOptics) null else collected)
        if (!forOptics) publishNativeBadges(canvas, source, collected)
        return true
    }

    private fun publishNativeBadges(
        canvas: Canvas,
        source: ViewGroup,
        raw: List<WeChatTabsRenderer.BadgeSpec>,
    ) {
        if (source.width <= 0 || source.height <= 0) return
        val clip = android.graphics.Rect()
        if (!canvas.getClipBounds(clip)) return
        val slotWidth = source.width / 4f
        val tabIndex = (clip.exactCenterX() / slotWidth).toInt().coerceIn(0, 3)
        val matrix = android.graphics.Matrix()
        canvas.getMatrix(matrix)
        val scale = matrix.mapRadius(1f)
        val badge = raw.asSequence().filter {
            (it.centerX / slotWidth).toInt().coerceIn(0, 3) == tabIndex
        }.map {
            val point = floatArrayOf(it.centerX, it.centerY)
            matrix.mapPoints(point)
            WeChatBadgeOverlay.Badge(
                centerX = point[0],
                centerY = point[1],
                radius = it.radius * scale,
                text = it.text,
                textSize = it.textSize * scale,
            )
        }.firstOrNull()
        nativeBadges[tabIndex] = badge
        pendingBadges = nativeBadges.filterNotNull()
        badgeOverlay?.get()?.setBadges(pendingBadges)
        if (nativeBadgeLogs < 12) {
            nativeBadgeLogs++
            android.util.Log.i("LiquidTabWeChatTop", "nativeBadge tab=$tabIndex clip=$clip " +
                "matrix=${matrix.toShortString()} raw=${raw.size} badge=$badge")
        }
    }

    // The shared host routes adapters that own their artwork through draw(),
    // so this renderer must also be connected to that path. The native source
    // row remains attached for selection and badge state but is hidden beneath
    // the LiquidTab surface.
    override fun draw(canvas: Canvas, frame: io.github.offlineglass.hook.adapters.AdapterNavigationFrame) {
        managerEnglishLabels = frame.managerEnglishLabels
        val source = currentNavigationSource
        if (stateDrawLogs < 4) {
            stateDrawLogs++
            android.util.Log.i("LiquidTabWeChatTop", "state.draw source=${source?.javaClass?.name} " +
                "frame=${frame.width}x${frame.height} scale=${frame.extraScale}")
        }
        if (source == null) {
            pendingBadges = emptyList()
            badgeOverlay?.get()?.setBadges(emptyList())
            return
        }
        val badges = ArrayList<WeChatTabsRenderer.BadgeSpec>(4)
        canvas.save()
        val mainWidth = frame.barLayout?.mainWidth ?: frame.width.toFloat()
        val inset = if (frame.glasmio) 4f * frame.density else 0f
        canvas.translate((frame.barLayout?.mainLeft ?: 0f) + inset, 0f)
        canvas.scale(frame.extraScale, frame.extraScale, mainWidth / 2f, frame.height / 2f)
        tabsRenderer.draw(canvas, source, frame.density, frame.iconScale * 1.15f,
            frame.hideSelectedForOptics || selectedArtwork, frame.darkGlass, frame.managerEnglishLabels,
            iconOnly = frame.iconOnly, hostHeight = frame.height.toFloat(), hostWidth = (mainWidth - 2f * inset).roundToInt(),
            iconPixels = if (frame.glasmio) frame.glasmioIconPx else null, badges = badges)
        canvas.restore()
        publishBadges(badges, frame, mainWidth, inset)
    }

    private fun ensureBadgeOverlay(host: View): WeChatBadgeOverlay {
        val parent = host.parent as? ViewGroup
        val existing = badgeOverlay?.get()
        if (existing != null && parent != null && existing.parent === parent && badgeOwner?.get() === host) {
            return existing
        }
        existing?.let { (it.parent as? ViewGroup)?.removeView(it) }
        val overlay = WeChatBadgeOverlay(host.context, host)
        if (parent != null) parent.addView(overlay, WeChatBadgeOverlay.layoutParams(parent))
        android.util.Log.i("LiquidTabWeChatTop", "badge overlay create parent=${parent?.javaClass?.name} " +
            "host=${host.javaClass.name} ${parent?.width}x${parent?.height}")
        overlay.setBadges(pendingBadges)
        badgeOverlay = java.lang.ref.WeakReference(overlay)
        badgeOwner = java.lang.ref.WeakReference(host)
        return overlay
    }

    private fun publishBadges(
        raw: List<WeChatTabsRenderer.BadgeSpec>,
        frame: io.github.offlineglass.hook.adapters.AdapterNavigationFrame,
        mainWidth: Float,
        inset: Float,
    ) {
        val pivotX = mainWidth / 2f
        val pivotY = frame.height / 2f
        val scale = frame.extraScale
        val translateX = (frame.barLayout?.mainLeft ?: 0f) + inset
        val mapped = raw.map { spec ->
            WeChatBadgeOverlay.Badge(
                centerX = translateX + pivotX + (spec.centerX - pivotX) * scale,
                centerY = pivotY + (spec.centerY - pivotY) * scale,
                radius = spec.radius * scale,
                text = spec.text,
                textSize = spec.textSize * scale,
            )
        }
        val signature = "raw=${raw.size} mapped=$mapped overlay=${badgeOverlay?.get() != null}"
        if (signature != lastBadgeSignature) {
            lastBadgeSignature = signature
            android.util.Log.i("LiquidTabWeChatTop", "badges $signature")
        }
        if (mapped != pendingBadges) {
            pendingBadges = mapped
            badgeOverlay?.get()?.setBadges(mapped)
        }
    }
}

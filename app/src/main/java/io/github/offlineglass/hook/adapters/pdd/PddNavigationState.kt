package io.github.offlineglass.hook.adapters.pdd

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.os.SystemClock
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import kotlin.math.roundToInt

/** Pinduoduo's five-slot artwork, badge separation and native shell ownership. */
internal class PddNavigationState : AppNavigationState {
    private val artwork = PddTabArtwork()
    private var activeHost: GlassHostLayout? = null
    private var selectedIndex = 0
    private var tabs: PddTabs? = null
    private var retryTabsAt = 0L
    private var lastTabsSource: ViewGroup? = null
    private val selection = PddSelection()
    private val recheckSelection = Runnable { activeHost?.postInvalidateOnAnimation() }
    private var shell: NativeShell? = null
    private var lastShellProbe = 0L
    private var lastShellSource: ViewGroup? = null
    private var reportedShellMismatch = false
    private var mainContent: View? = null
    private var originalMainBottomMargin: Int? = null
    private var originalMainHeight: Int? = null
    private val promotionBackdrop = PddPromotionBackdrop()
    private val transitionOptics = PddTransitionOptics()
    private var promotionHandoffUntil = 0L
    private var leavingPromotion = false
    private val topActionBaseTranslations = java.util.WeakHashMap<View, Float>()
    private var topActionTarget: View? = null
    private var lastTopActionProbe = 0L
    private val actionLocation = IntArray(2)
    private val topActionNames = android.util.SparseArray<Boolean>()

    private fun boundTabs(source: ViewGroup?): PddTabs? {
        tabs?.takeIf { it.matches(source) }?.let { return it }
        val now = SystemClock.uptimeMillis()
        if (tabs == null && source === lastTabsSource && now < retryTabsAt) return null
        lastTabsSource = source
        clearSelectionRequest()
        val bound = PddTabs.bind(source)
        tabs = bound
        if (bound == null) {
            if (retryTabsAt == 0L) android.util.Log.w("LiquidTabPdd", "Missing or ambiguous native tab groups/index tags")
            retryTabsAt = now + SHELL_PROBE_MS
        } else {
            retryTabsAt = 0L
        }
        return bound
    }

    override fun confirmCommittedSelection(source: ViewGroup?, slotCount: Int): Int? {
        if (slotCount != 5) return null
        val row = boundTabs(source) ?: return null
        return selection.resolve(row.selected(), SystemClock.uptimeMillis())
    }

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        clearSelectionRequest()
        val glass = host as? GlassHostLayout ?: return false
        if (slotCount != 5 || source !== glass.adapterNavigationSource || !glass.hasWindowFocus()) return false
        val row = boundTabs(source) ?: return false
        val before = row.selected()
        if (!row.click(index)) return false
        // A native click can synchronously replace the row or open a different window.
        if (glass.hasWindowFocus() && row.matches(glass.adapterNavigationSource)) {
            activeHost = glass
            selection.dispatched(before, index, SystemClock.uptimeMillis())
            glass.postDelayed(recheckSelection, PddSelection.ACK_MS)
        }
        glass.postInvalidateOnAnimation()
        return true
    }

    private fun clearSelectionRequest() {
        activeHost?.removeCallbacks(recheckSelection)
        selection.clear()
    }

    override fun onHostWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) clearSelectionRequest()
    }

    override fun onHostFrame(host: View) {
        val glassHost = host as? GlassHostLayout ?: return
        activeHost = glassHost
        val next = glassHost.adapterResolvedSelection() ?: selectedIndex
        if (next != selectedIndex && next != PDD_PROMOTION_INDEX) transitionOptics.clear()
        if (next != selectedIndex && (next == PDD_PROMOTION_INDEX || selectedIndex == PDD_PROMOTION_INDEX)) {
            leavingPromotion = next != PDD_PROMOTION_INDEX
            // Never replay the old content container after it can contain Meco.
            if (!leavingPromotion && transitionOptics.backdrop(glassHost) == null) {
                glassHost.invalidateOpticalSceneForAdapter()
            }
            val handoffMillis = if (leavingPromotion) PROMOTION_HANDOFF_MS else PROMOTION_ENTRY_MS
            val deadline = SystemClock.uptimeMillis() + handoffMillis
            promotionHandoffUntil = deadline
            glassHost.postDelayed({
                if (promotionHandoffUntil == deadline && glassHost.isAttachedToWindow) {
                    glassHost.postInvalidateOnAnimation()
                }
            }, handoffMillis)
        }
        selectedIndex = next
        suppressNativeChrome(glassHost.adapterNavigationSource)
        if (selectedIndex == PDD_PROMOTION_INDEX) {
            promotionBackdrop.update(glassHost, mainContent)
            if (promotionBackdrop.scene() != null) transitionOptics.clear()
        } else if (leavingPromotion && !promotionBackdrop.isSourceVisible() &&
            SystemClock.uptimeMillis() >= promotionHandoffUntil
        ) {
            leavingPromotion = false
            promotionBackdrop.release()
        }
        if (selectedIndex != PDD_PROMOTION_INDEX && !leavingPromotion) {
            transitionOptics.prepare(glassHost) { selectedIndex == next && !leavingPromotion }
        }
    }

    override val allowsSoftwareBackdropCapture: Boolean
        get() = selectedIndex != PDD_PROMOTION_INDEX && !leavingPromotion

    override fun retainBackdropDuringTransition(now: Long): Boolean =
        now < promotionHandoffUntil && when {
            selectedIndex == PDD_PROMOTION_INDEX ->
                promotionBackdrop.scene() == null && transitionStrip() == null
            leavingPromotion -> promotionBackdrop.isSourceVisible()
            else -> false
        }

    override val suppliesRetainedNavigationBackdrop: Boolean
        get() = selectedIndex == PDD_PROMOTION_INDEX ||
            (leavingPromotion && promotionBackdrop.isSourceVisible())

    override fun retainedNavigationBackdrop() = promotionBackdrop.retainedScene() ?: transitionStrip()

    private fun transitionStrip() = activeHost?.takeIf {
        selectedIndex == PDD_PROMOTION_INDEX && SystemClock.uptimeMillis() < promotionHandoffUntil
    }?.let(transitionOptics::backdrop)

    override fun onLiveBackdropRecorded(selectedIndex: Int) {
        if (!leavingPromotion || selectedIndex == PDD_PROMOTION_INDEX ||
            promotionBackdrop.isSourceVisible()) return
        // The host has replaced its scene with the destination. Only now
        // release the old WebView layer without clearing the destination.
        leavingPromotion = false
        promotionHandoffUntil = 0L
        promotionBackdrop.release(sceneReplaced = true)
    }

    override fun onHostDetached() {
        clearSelectionRequest()
        tabs = null
        retryTabsAt = 0L
        lastTabsSource = null
        lastShellSource = null
        lastShellProbe = 0L
        restoreTopAction()
        transitionOptics.clear()
        leavingPromotion = false
        promotionHandoffUntil = 0L
        promotionBackdrop.release()
        restoreContentInset()
    }

    override fun retainNavigationWhenNativeRowHidden(selectedIndex: Int): Boolean =
        selectedIndex == HOME_INDEX

    override fun suppressNativeChrome(source: ViewGroup?) {
        val host = activeHost ?: return
        if (source !== host.adapterNavigationSource) return
        val existing = shell
        val binding = if (existing != null && existing.matches(source)) existing else {
            val now = SystemClock.uptimeMillis()
            if (existing == null && lastShellSource === source && now - lastShellProbe < SHELL_PROBE_MS) return
            lastShellSource = source
            lastShellProbe = now
            restoreContentInset()
            bindNativeShell(source).also {
                shell = it
                mainContent = it?.content
                if (existing?.content !== it?.content) host.invalidateOpticalBackdropForAdapter()
                if (it == null && !reportedShellMismatch && selectedIndex == PDD_PROMOTION_INDEX) {
                    reportedShellMismatch = true
                    val frame = source?.parent as? ViewGroup
                    android.util.Log.w("LiquidTabPdd", "Promotion shell did not match: tabs=${source?.childCount}" +
                        " frame=${frame?.javaClass?.simpleName} children=" +
                        (0 until (frame?.childCount ?: 0)).joinToString { index ->
                            val child = frame?.getChildAt(index)
                            val params = child?.layoutParams as? RelativeLayout.LayoutParams
                            "${child?.javaClass?.simpleName}(w=${params?.width},h=${params?.height}," +
                                "margin=${params?.bottomMargin},rules=${params?.rules?.contentToString()})"
                        })
                }
            }
        } ?: return
        if (binding.tabs.alpha != 0f) binding.tabs.alpha = 0f
        if (binding.tabs.backgroundTintList != null) binding.tabs.backgroundTintList = null
        if (binding.tabs.background != null) binding.tabs.background = null
        if (binding.tabs.foreground != null) binding.tabs.foreground = null
        binding.divider?.let { if (it.alpha != 0f) it.alpha = 0f }

        // The native tab row is hidden for the entire lifetime of this binding.
        // Its reserved space would expose the frame background under the floating bar.
        val params = binding.content.layoutParams as? RelativeLayout.LayoutParams ?: return
        val needsHeight = params.height != ViewGroup.LayoutParams.MATCH_PARENT
        if (params.bottomMargin > 0 || needsHeight) {
            if (params.bottomMargin > 0) {
                originalMainBottomMargin = params.bottomMargin
                params.bottomMargin = 0
            }
            if (needsHeight) {
                originalMainHeight = params.height
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.content.layoutParams = params
        }
    }

    private fun restoreContentInset() {
        val margin = originalMainBottomMargin
        val height = originalMainHeight
        if (margin == null && height == null) return
        originalMainBottomMargin = null
        originalMainHeight = null
        val content = mainContent ?: return
        val params = content.layoutParams as? RelativeLayout.LayoutParams ?: return
        val restoreMargin = margin != null && params.bottomMargin == 0
        val restoreHeight = height != null && params.height == ViewGroup.LayoutParams.MATCH_PARENT
        if (!restoreMargin && !restoreHeight) return
        if (restoreMargin && margin != null) params.bottomMargin = margin
        if (restoreHeight && height != null) params.height = height
        content.layoutParams = params
    }

    private data class NativeShell(
        val frame: RelativeLayout,
        val tabs: ViewGroup,
        val content: FrameLayout,
        val divider: View?,
        val childCount: Int,
    ) {
        fun matches(source: ViewGroup?): Boolean =
            source === tabs && tabs.parent === frame && frame.childCount == childCount &&
                content.parent === frame && (divider == null || divider.parent === frame)
    }

    private fun bindNativeShell(source: ViewGroup?): NativeShell? {
        val tabs = source as? LinearLayout ?: return null
        val frame = tabs.parent as? RelativeLayout ?: return null
        val tabParams = tabs.layoutParams as? RelativeLayout.LayoutParams ?: return null
        if (tabs.orientation != LinearLayout.HORIZONTAL || tabs.childCount != 5 ||
            tabParams.width != ViewGroup.LayoutParams.MATCH_PARENT || tabParams.height <= 0 ||
            tabParams.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0
        ) return null

        var divider: View? = null
        var content: FrameLayout? = null
        for (index in 0 until frame.childCount) {
            val child = frame.getChildAt(index)
            val params = child.layoutParams as? RelativeLayout.LayoutParams ?: continue
            if (params.width != ViewGroup.LayoutParams.MATCH_PARENT) continue
            if (child.javaClass == View::class.java && params.height == 1 &&
                params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0 &&
                params.bottomMargin in 1..tabParams.height
            ) {
                if (divider != null) return null
                divider = child
            }
            if (child is FrameLayout &&
                (params.height == ViewGroup.LayoutParams.MATCH_PARENT || child.height >= frame.height * .70f) &&
                params.getRule(RelativeLayout.ALIGN_PARENT_TOP) != 0
            ) {
                if (content != null) return null
                content = child
            }
        }
        val scene = content ?: return null
        return NativeShell(frame, tabs, scene, divider, frame.childCount)
    }

    override fun resolveBackdropScene(host: View): View? =
        if (selectedIndex == PDD_PROMOTION_INDEX) promotionBackdrop.scene() else mainContent

    override fun enforceContentClipping() {
        val content = mainContent as? ViewGroup ?: return
        if (!content.clipChildren) content.clipChildren = true
        if (!content.clipToPadding) content.clipToPadding = true
    }

    private fun hasTopActionName(view: View): Boolean {
        val id = view.id
        if (id <= 0) return false
        topActionNames[id]?.let { return it }
        val name = runCatching { view.resources.getResourceEntryName(id) }.getOrDefault("").lowercase()
        val matches = name.contains("back_top") || name.contains("backtop") || name.contains("to_top")
        if (topActionNames.size() >= 512) topActionNames.clear()
        topActionNames.put(id, matches)
        return matches
    }

    override fun adjustFloatingActions(host: View, source: ViewGroup?) {
        val glassHost = host as? GlassHostLayout ?: return
        if (!glassHost.isAttachedToWindow || glassHost.width <= 0 || glassHost.height <= 0) return
        val root = glassHost.rootView as? ViewGroup ?: return
        val density = glassHost.resources.displayMetrics.density
        glassHost.getLocationOnScreen(actionLocation)
        val hostTop = actionLocation[1]
        if (hostTop <= 0) return
        val bottomGap = ((glassHost.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
            .coerceAtLeast((10f * density).roundToInt())
        val desiredBottom = hostTop - bottomGap
        val now = SystemClock.uptimeMillis()
        var target = topActionTarget?.takeIf { it.isAttachedToWindow && it.rootView === root && it.isShown }
        if (target == null && now - lastTopActionProbe >= TOP_ACTION_PROBE_MS) {
            lastTopActionProbe = now
            val minSize = (34f * density).roundToInt(); val maxSize = (112f * density).roundToInt()
            var labelled: View? = null
            var fallback: View? = null
            var multipleLabels = false
            var multipleFallbacks = false
            var remaining = 2048
            fun visit(view: View, depth: Int) {
                if (--remaining < 0 || view === glassHost || view === source ||
                    !view.isShown || view.alpha <= .02f) return
                val label = if (view is TextView) view.text else view.contentDescription
                if (label?.contains("顶部") == true || hasTopActionName(view)) {
                    var current: View? = view
                    var best = view
                    var clickable: View? = null
                    for (step in 0 until 7) {
                        val candidate = current ?: break
                        if (candidate.width in minSize..maxSize && candidate.height in minSize..maxSize) {
                            best = candidate
                            if (candidate.isClickable) clickable = candidate
                        }
                        current = candidate.parent as? View
                    }
                    val match = clickable ?: best
                    if (labelled != null && labelled !== match) multipleLabels = true
                    labelled = match
                }
                if (labelled == null && view.width in minSize..maxSize &&
                    view.height in minSize..maxSize && view.isClickable) {
                    view.getLocationOnScreen(actionLocation)
                    val bottom = actionLocation[1] + view.height
                    if (actionLocation[0] + view.width * .5f >= root.width * .72f &&
                        bottom > desiredBottom && actionLocation[1] < hostTop + glassHost.height) {
                        if (fallback != null) multipleFallbacks = true
                        fallback = view
                    }
                }
                if (view is ViewGroup && depth < 16) for (index in 0 until view.childCount) {
                    if (remaining < 0 || multipleLabels) return
                    visit(view.getChildAt(index), depth + 1)
                }
            }
            visit(root, 0)
            target = when {
                remaining < 0 || multipleLabels -> null
                labelled != null -> labelled
                multipleFallbacks -> null
                else -> fallback
            }
            if (topActionTarget !== target) {
                topActionTarget?.let { old -> topActionBaseTranslations[old]?.let { old.translationY = it } }
                topActionTarget = target
            }
        }
        target?.let { action ->
            val base = topActionBaseTranslations.getOrPut(action) { action.translationY }
            action.getLocationOnScreen(actionLocation)
            val currentBottom = actionLocation[1] + action.height
            val adjusted = topActionTranslation(base, action.translationY, currentBottom, desiredBottom)
            if (action.translationY != adjusted) action.translationY = adjusted
        }
    }

    override fun captureNavigation(source: ViewGroup, target: Bitmap): Boolean {
        val row = boundTabs(source) ?: return false
        artwork.capture(row)
        Canvas(target).drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
        return true
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) = artwork.draw(canvas, frame)

    override fun dispose() {
        clearSelectionRequest()
        tabs = null
        transitionOptics.clear()
        artwork.clear()
        promotionBackdrop.release()
        activeHost = null
        restoreContentInset()
        shell = null
        lastTabsSource = null
        lastShellSource = null
        topActionNames.clear()
        restoreTopAction()
        mainContent = null
    }

    private fun restoreTopAction() {
        topActionBaseTranslations.forEach { (view, base) -> view.translationY = base }
        topActionBaseTranslations.clear()
        topActionTarget = null
        lastTopActionProbe = 0L
    }


    private companion object {
        const val HOME_INDEX = 0
        const val TOP_ACTION_PROBE_MS = 120L
        const val SHELL_PROBE_MS = 160L
        const val PROMOTION_HANDOFF_MS = 420L
        const val PROMOTION_ENTRY_MS = 1_200L
    }
}

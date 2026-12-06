package io.github.offlineglass.hook.adapters.meituan_main

import android.view.View
import android.view.ViewGroup
import android.content.Context
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.AppNativeChromeController
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec
import io.github.offlineglass.hook.adapters.meituan_main.MeituanMainTabContract.SLOT_COUNT
import io.github.offlineglass.hook.adapters.meituan_main.MeituanMainTabContract.VIDEO

/** The real Meituan tab row is nested under TabBlockV2. */
internal object MeituanMainAdapter : TargetAdapter {
    override val key = "meituan_main"
    override val concentricIndicatorExpansion = true
    override val concentricIndicatorExpansionGain = 1.6f
    override val activeIndicatorDispersion = 0.40f
    override val forceLightMode = true
    override val hasPerFrameScene = true
    override val updatesSceneDuringTapTransition = true
    override val nativeSelectionReliable = true
    override val ownsNavigationDrawing = true
    override val skipNavigationSnapshot = true
    override val foregroundNavigationOverSelection = true
    override val usesNavigationOpticalMix = true
    override val persistentNavigationOpticalMix = true
    override val foregroundMaskInsetDp = 0f
    override val ownsNavigationTap = true
    override val managesNativeTabVisibility = true
    override val commitSelectionAfterTap = true
    override val accentColor: Int? = 0xFFFFC300.toInt()
    override val reuseOpticalBlur = true
    // Native routing is immediate; optical input follows the committed native page.
    override val keepsBackdropDuringTapTransition = true
    override val skipBackdropStableDelay = true
    override val captureDuringLiveBackdrop = false
    override val hideRedrawnNavigationSource = true
    override val projectedNavigationScale = 1f
    override val sourceCenterActionIndex = 2
    override val suppressPlatformElevation = true
    override val continuousIndicatorMask = true
    override fun normalizeConfig(config: io.github.offlineglass.config.GlassConfig) =
        config.copy(themeMode = io.github.offlineglass.config.GlassConfig.THEME_LIGHT, hiddenMask = config.hiddenMask or (1 shl VIDEO), detachedPublish = config.meituanDetachedXiaotuan)

    /**
     * 美团主 App 里的「外卖」是另一个 Activity（TakeoutActivity），页面是独立的四格栏，
     * 结构和主 App 的五格完全不同 —— 交给它自己的页面适配器，别套主 App 的规则
     * （强制浅色、藏掉「视频」格在这里会把「神券」藏掉）。
     */
    private fun onTakeoutActivity(activity: android.app.Activity?): Boolean =
        activity?.javaClass?.name?.contains("TakeoutActivity") == true

    override fun adapterForActivity(activity: android.app.Activity): TargetAdapter? =
        if (onTakeoutActivity(activity)) MeituanTakeoutPageAdapter else null

    override fun normalizeConfig(config: io.github.offlineglass.config.GlassConfig,
        activity: android.app.Activity?): io.github.offlineglass.config.GlassConfig {
        if (onTakeoutActivity(activity)) return config
        return normalizeConfig(config)
    }

    override fun barLayout(config: io.github.offlineglass.config.GlassConfig, width: Int,
        height: Int, density: Float, slots: Int): io.github.offlineglass.hook.adapters.AdapterBarLayout? {
        if (!config.detachedPublish || slots != SLOT_COUNT || config.hiddenMask and 4 != 0 ||
            height <= 0 || width <= height + 12f * density) return null
        val navigation = listOf(0, 3, 4).filter { config.hiddenMask and (1 shl it) == 0 }
        if (navigation.isEmpty()) return null
        val actionLeft = width - height.toFloat()
        return io.github.offlineglass.hook.adapters.AdapterBarLayout(
            mainWidth = actionLeft - 12f * density, actionLeft = actionLeft,
            actionSize = height.toFloat(), actionIndex = 2, navigationIndices = navigation,
        )
    }
    override val sourceDefaultTranslationDp = -6f
    override val sourceCenterTranslationDp = -2f
    override val sourceCenterClipRatio = 0.7f
    override val preserveNativeColorIndices = setOf(2)
    override val selectionSettleMs = 220L
    override fun scrollStopHideTab(selectedIndex: Int): Boolean = false
    override fun createNavigationState(context: Context): AppNavigationState = MeituanMainNavigationState()
    override fun createNavigationState(context: Context, host: GlassHostLayout): AppNavigationState =
        MeituanMainNavigationState(host)
    override fun resetScrollStopHideOnOtherTabs(): Boolean = true
    override fun scrollStopHideDelayMs(selectedIndex: Int): Long = when (selectedIndex) {
        3 -> 800L
        4 -> 1_500L
        else -> 1_000L
    }
    override fun createNativeChromeController(): AppNativeChromeController = MeituanMainNativeChrome()
    // 外卖页（TakeoutActivity）的行归页面适配器，主 App 这一套必须让开，
    // 否则同一个 row 会被装两次（5 格 + 4 格），叠成两条栏。
    override fun acceptsNavigationSource(navigation: ViewGroup): Boolean =
        !isTakeoutPageArea(navigation) && MeituanMainNativeTabs.isNavigationRow(navigation)
    // 候选的格数仍由这里给出（发现器只问 spec 适配器），外卖页要按「有文字的格子」数，
    // 否则 5 个子的容器会被当成五格栏。
    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int? = when {
        isTakeoutPageRow(group) -> takeoutPageSlots(group)
        isTakeoutPageArea(group) -> null
        MeituanMainNativeTabs.isNavigationRow(group) -> SLOT_COUNT
        else -> null
    }
    override fun adjustNavigationScore(view: ViewGroup, idName: String?, score: Int): Int {
        if (isTakeoutPageRow(view)) return score + 60
        if (isTakeoutPageArea(view)) return 0
        if (idName == "bottom_tab_block" || MeituanMainNativeTabs.isNavigationRow(view)) return score
        probeTakeoutRow(view, idName, score)
        return 0
    }

    /** Diagnostic: what the embedded 外卖 page offers as a candidate row. */
    private var probeWrites = 0
    private fun probeTakeoutRow(view: ViewGroup, idName: String?, score: Int) {
        if (probeWrites >= 8) return
        var context: android.content.Context? = view.context
        var activity = ""
        while (context is android.content.ContextWrapper) {
            if (context is android.app.Activity) {
                activity = context.javaClass.name
                break
            }
            context = context.baseContext
        }
        if (!activity.contains("TakeoutActivity")) return
        probeWrites++
        val texts = ArrayList<String>()
        val stack = ArrayDeque<android.view.View>()
        for (i in 0 until view.childCount) stack += view.getChildAt(i)
        var visited = 0
        while (stack.isNotEmpty() && visited++ < 40) {
            val child = stack.removeLast()
            if (child is android.widget.TextView) {
                val text = child.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) texts += text
            }
            if (child is ViewGroup) for (i in 0 until child.childCount) stack += child.getChildAt(i)
        }
        val children = (0 until view.childCount).joinToString("; ") { index ->
            val cell = view.getChildAt(index)
            val label = (cell as? ViewGroup)?.let { group ->
                val found = ArrayList<String>()
                val stack2 = ArrayDeque<android.view.View>()
                for (i in 0 until group.childCount) stack2 += group.getChildAt(i)
                var looked = 0
                while (stack2.isNotEmpty() && looked++ < 20) {
                    val node = stack2.removeLast()
                    if (node is android.widget.TextView) {
                        val t = node.text?.toString()?.trim().orEmpty()
                        if (t.isNotEmpty()) found += t
                    }
                    if (node is ViewGroup) for (i in 0 until node.childCount) stack2 += node.getChildAt(i)
                }
                found.take(3).joinToString("/")
            } ?: ""
            index.toString() + ":" + cell.javaClass.simpleName + "#" +
                (runCatching { cell.resources.getResourceEntryName(cell.id) }.getOrNull() ?: "-") +
                "(" + cell.width + "x" + cell.height + ")[" + label + "]"
        }
        android.util.Log.e("[OfflineGlass][MtRow]",
            "cls=" + view.javaClass.name + " id=" + idName + " score=" + score +
                " size=" + view.width + "x" + view.height + " kids=" + view.childCount +
                " texts=" + texts.take(6).joinToString("|") + " children=" + children)
    }
    override fun resolveNestedNavigation(navigation: ViewGroup): Pair<ViewGroup, Int>? {
        val row = MeituanMainNativeTabs.row(navigation) ?: return null
        return row to SLOT_COUNT
    }
}


package io.github.offlineglass.hook.adapters.meituan_main

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec

/**
 * 美团主 App 里的「外卖」页。
 *
 * 点「外卖」进的是 `com.sankuai.waimai.business.page.homepage.TakeoutActivity` —— 美团外卖那套
 * 页面被嵌进美团里，底部是它自己的四格栏（外卖 / 神券 / 订单 / 我的）。
 *
 * 画法与主 App 一致（同一套液态玻璃 + 原生图标投影），但配置按这一页来：
 * 不套主 App 的「藏掉视频格」，也不套它那套五格布局。行本身按结构识别，不看类名，
 * 因为这一行的 id 与类名每次发版都在变。
 */
internal object MeituanTakeoutPageAdapter : TargetAdapter {
    override val key = "meituan"

    /** 白底页面：强制浅色，否则系统深色会给它画一块黑玻璃。 */
    override fun normalizeConfig(config: io.github.offlineglass.config.GlassConfig) =
        config.copy(themeMode = io.github.offlineglass.config.GlassConfig.THEME_LIGHT)

    override fun normalizeConfig(config: io.github.offlineglass.config.GlassConfig,
        activity: android.app.Activity?): io.github.offlineglass.config.GlassConfig = normalizeConfig(config)

    /**
     * 图标与文字都由应用自己画，模块只在它们后面铺玻璃 —— 这样图标就是原生尺寸，
     * 不会出现「投影放大/缩小」那类失真。原生栏自己的底色容器单独隐藏掉，
     * 否会看到两条栏叠在一起。
     */
    override val nativeSelectionReliable = false
    override val drawsNavigationInOptics = true
    override val keepNavigationSourceVisible = true

    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int? =
        takeoutPageSlots(group)

    override fun acceptsNavigationSource(navigation: ViewGroup): Boolean = isTakeoutPageRow(navigation)

    override fun adjustNavigationScore(view: ViewGroup, idName: String?, score: Int): Int =
        if (isTakeoutPageRow(view)) score + 60 else 0

    override fun suppressNativeBottomChrome(navigation: ViewGroup) = hideBarBackdrop(navigation)

    override fun suppressNativeBottomChromeOnRebind(navigation: ViewGroup) = hideBarBackdrop(navigation)
}

/**
 * 把这一行所在的容器里、除这一行之外的「栏底色」藏掉。
 *
 * 实机结构：`bottom_view` 下有两个子 View —— `indicator_bg_container`（栏底色）和 `pq_`（真正
 * 的行）。只认「兄弟里那个不是行的」，不点名 id 或类名。
 */
private fun hideBarBackdrop(navigation: ViewGroup) {
    val container = navigation.parent as? ViewGroup ?: return
    for (index in 0 until container.childCount) {
        val sibling = container.getChildAt(index)
        if (sibling === navigation) continue
        if (sibling.visibility != View.GONE) sibling.visibility = View.INVISIBLE
        sibling.background = null
    }
}

/**
 * 这一行的格数：数「有文字」的格子，而不是子 View 数。
 *
 * 实机结构（美团 12 月版）：`bottom_view` 里放 `indicator_bg_container`（栏底色）和
 * `pq_`（行本身），`pq_` 有五个子格 —— 外卖 / 神券 / 一个 0×0 的占位 / 订单 / 我的，
 * 真正显示的是四个。所以按文字数格，空占位不占位次。
 */
internal fun takeoutPageSlots(view: ViewGroup): Int? {
    if (!isTakeoutPageRow(view)) return null
    var labelled = 0
    for (index in 0 until view.childCount) {
        val cell = view.getChildAt(index) as? ViewGroup ?: continue
        if (firstText(cell) != null) labelled++
    }
    return labelled.takeIf { it in 2..6 }
}

/**
 * 四格左右、贴底、横向铺满、每格都带文字的容器。
 *
 * 只描述结构：美团外卖这一行的类名和 id 每个版本都在变，标签文字是唯一稳定的东西，
 * 所以这里不锁死文案，只要求「多数格子有文字」，换文案/换图不会失效。
 */
internal fun isTakeoutPageRow(view: ViewGroup): Boolean {
    if (view.childCount !in 3..6) return false
    if (view.width <= 0 || view.height <= 0) return false
    val density = view.resources.displayMetrics.density
    if (view.height / density !in 42f..140f) return false
    val root = view.rootView ?: return false
    if (root.width <= 0 || root.height <= 0) return false
    if (view.width.toFloat() / root.width < 0.9f) return false
    val location = IntArray(2)
    view.getLocationInWindow(location)
    if ((location[1] + view.height).toFloat() / root.height < 0.86f) return false
    var labelled = 0
    for (index in 0 until view.childCount) {
        val cell = view.getChildAt(index) as? ViewGroup ?: continue
        if (firstText(cell) != null) labelled++
    }
    return labelled >= view.childCount - 1 && labelled >= 3
}

private fun firstText(view: View): String? {
    if (view is TextView) {
        val text = view.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
    }
    if (view is ViewGroup) {
        for (index in 0 until view.childCount) {
            firstText(view.getChildAt(index))?.let { return it }
        }
    }
    return null
}

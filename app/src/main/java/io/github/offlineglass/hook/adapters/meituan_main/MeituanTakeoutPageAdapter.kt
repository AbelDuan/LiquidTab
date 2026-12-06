package io.github.offlineglass.hook.adapters.meituan_main

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec

/**
 * 美团主 App 里的「外卖」页。
 *
 * 点「外卖」进的是 `com.sankuai.waimai.business.page.homepage.TakeoutActivity` —— 它就是美团外卖
 * 那套页面被嵌进了美团里，底部是它自己的四格栏（外卖 / 神券 / 订单 / 我的）。这一页不能套主 App
 * 的适配器：主 App 那套是「自己画五格、强制浅色、藏掉视频格」，放到这里是错的。
 *
 * 因此这里只做一件事：让共享渲染器把玻璃面板画到这一行**后面**，原生四个图标与文字原样保留。
 * 行本身按结构识别，不看类名（见 [isTakeoutPageRow]），版本改名不影响。
 */
internal object MeituanTakeoutPageAdapter : TargetAdapter {
    override val key = "meituan"

    /** 原生栏保持可见：图标、文字都由应用自己画，模块只负责玻璃与折射。 */
    override val nativeSelectionReliable = false
    override val drawsNavigationInOptics = true
    override val keepNavigationSourceVisible = true

    /** 外卖页和主 App 一样是白底界面：强制浅色，别让系统的深色把它画成黑玻璃。 */
    override fun normalizeConfig(config: io.github.offlineglass.config.GlassConfig) =
        config.copy(themeMode = io.github.offlineglass.config.GlassConfig.THEME_LIGHT)

    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int? =
        takeoutPageSlots(group)

    override fun acceptsNavigationSource(navigation: ViewGroup): Boolean = isTakeoutPageRow(navigation)

    override fun adjustNavigationScore(view: ViewGroup, idName: String?, score: Int): Int =
        if (isTakeoutPageRow(view)) score + 60 else 0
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

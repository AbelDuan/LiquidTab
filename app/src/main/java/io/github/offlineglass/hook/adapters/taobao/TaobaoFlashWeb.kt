package io.github.offlineglass.hook.adapters.taobao

import android.view.View
import android.webkit.ValueCallback
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.glassHostBottomMarginPx
import io.github.offlineglass.hook.glassHostHeightPx
import java.lang.reflect.Method

/** WindVane and platform WebView expose the same public stylesheet injection path.
 * Touch, scrolling, coupon state and navigation remain native. */
internal class TaobaoFlashWeb {
    private var owner: View? = null
    private var url: Method? = null
    private var evaluate: Method? = null
    private var applied = 0
    private var retries = 0
    private val retry = Runnable { if (owner?.isShown == true) apply() }
    private var reserve = 0

    fun bind(view: View, host: GlassHostLayout) {
        if (owner !== view) {
            release()
            owner = view
            runCatching {
                url = view.javaClass.getMethod("getUrl").takeIf { it.returnType == String::class.java }
                evaluate = view.javaClass.getMethod("evaluateJavascript", String::class.java, ValueCallback::class.java)
                    .takeIf { it.returnType == Void.TYPE }
            }
        }
        val width = view.width
        if (evaluate == null || url == null || width <= 0) return
        val density = view.resources.displayMetrics.density
        val offset = glassHostHeightPx(density, host.config) + glassHostBottomMarginPx(host, host.config) + 10f * density
        reserve = (offset * 1000 / width).toInt()
        if (reserve !in 10..600 || applied == reserve) return
        apply()
    }

    private fun apply() {
        val view = owner ?: return
        val address = runCatching { url?.invoke(view) as? String }.getOrNull()
        if (address.isNullOrBlank() || address == "about:blank") {
            if (retries++ < 3) {
                view.removeCallbacks(retry)
                view.postDelayed(retry, 240L)
            }
            return
        }
        if (address.substringBefore('?').substringBefore('#') != HOME) return
        val value = reserve / 10f
        val css = """
            [class*="bottomSpace-"]{display:none!important}
            [class*="urgeBarContainer-"],[class*="strengthUrgeNewUserCouponContainer-"],
            [class*="floatBtnCarts-"]{bottom:${value}vw!important}
            [class*="fluttering-"]{bottom:calc(1.4rem + ${value}vw)!important}
            [class*="flutteringCloseBtn-"]{bottom:calc(2.52rem + ${value}vw)!important}
        """.trimIndent().replace("\n", "")
        val script = """(function(){if(location.origin+location.pathname!=='$HOME'||!document.head)return;
            var s=document.getElementById('$ID')||document.createElement('style');
            s.id='$ID';s.textContent=`$css`;if(!s.parentNode)document.head.appendChild(s)})()"""
        runCatching {
            evaluate?.invoke(view, script, null)
            applied = reserve
        }
    }

    fun release() {
        owner?.removeCallbacks(retry)
        if (applied > 0) runCatching {
            evaluate?.invoke(owner, "document.getElementById('$ID')?.remove()", null)
        }
        applied = 0
        retries = 0
        owner = null
        url = null
        evaluate = null
    }

    private companion object {
        const val ID = "liquidtab-flash-inset"
        const val HOME = "https://tb.ele.me/app/TBTakeout/et-home/home"
    }
}

package io.github.offlineglass.hook.adapters.taobao

import android.graphics.Rect
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.webkit.WebView
import io.github.offlineglass.hook.GlassHostLayout
import java.lang.ref.WeakReference
import kotlin.math.abs

/** Only the currently visible native tab owns the viewport. Do not walk product cells. */
internal class TaobaoHomeChannel(private val host: GlassHostLayout) {
    private val surface = TaobaoEngineSurface()
    private val rect = Rect()
    private val xy = IntArray(2)
    private var page: ViewGroup? = null
    private var target: View? = null
    private var pager: ViewGroup? = null
    private var scroll = 0
    private var observer: ViewTreeObserver? = null
    private var dirty = true
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }
    private var next = 0L
    private var flash = false
    private var shared = false
    private var engine: ViewGroup? = null
    private val web = TaobaoFlashWeb()
    private var hardwareWeb: WebView? = null
    private val fixes = ArrayList<Inset>(3)
    private class Inset(val view: View, val margin: ViewGroup.MarginLayoutParams?, val original: Int) {
        fun restore() {
            if (margin != null) {
                if (view.layoutParams === margin && margin.bottomMargin == 0) {
                    margin.bottomMargin = original
                    view.requestLayout()
                }
            } else if (view.paddingBottom == 0) {
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, original)
            }
        }
    }

    fun texture(): TextureView? = engine?.let(surface::texture)

    fun update(current: ViewGroup?, flashSale: Boolean, glasmio: Boolean) {
        if (page !== current || observer?.isAlive == false) {
            dispose()
            page = current
            observer = current?.viewTreeObserver?.also { it.addOnGlobalLayoutListener(layout) }
        }
        if (current == null || !current.isAttachedToWindow || current.width <= 0 || host.height <= 0) return
        val changed = flashSale != flash || glasmio != shared
        flash = flashSale
        shared = glasmio
        val x = pager?.scrollX ?: 0
        val moved = x != scroll
        val view = target
        if (changed || (view != null && (!view.isAttachedToWindow || !view.isShown ||
                moved && !visible(view, current.width)))) {
            unbind()
            dirty = true
            next = 0L
        }
        if (moved) { scroll = x; dirty = true }
        val now = SystemClock.uptimeMillis()
        if (dirty && now >= next) {
            dirty = false
            val ime = current.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            val chosen = if (ime) null else discover(current)
            if (target !== chosen) {
                unbind()
                target = chosen
            }
            if (chosen != null) {
                releaseBottomInset(chosen, current)
                if (shared && chosen is ViewGroup && chosen.javaClass.name == UNICORN) engine = chosen
                // The shared scene never re-enters a live WebView functor.
                // Only the one on-screen accelerated channel can lend a retained layer.
                if (shared && chosen is WebView && chosen.isHardwareAccelerated &&
                    chosen.layerType == View.LAYER_TYPE_NONE && hardwareWeb == null) {
                    chosen.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    hardwareWeb = chosen
                }
                if (isWeb(chosen)) web.bind(chosen, host)
            }
            next = now + if (chosen == null) 650L else 220L
        }
        val root = engine ?: return
        if (!surface.bound(root)) {
            val owner = WeakReference(this)
            val reference = WeakReference(root)
            surface.attach(root) {
                val state = owner.get()
                if (state != null && state.engine === reference.get() && state.engine?.isShown == true)
                    state.host.onGlasmioTextureFrame()
            }
        }
    }

    private fun visible(v: View, width: Int) = v.isShown && v.alpha > .01f &&
        v.getGlobalVisibleRect(rect) && rect.width() >= width * .85f

    private fun isWeb(v: View) = v is WebView || v.javaClass.name == "android.taobao.windvane.extra.uc.WVUCWebView"

    private fun discover(root: ViewGroup): View? {
        var budget = 320
        var viewport: View? = null
        var conflict = false
        val minHeight = root.rootView.height * .42f
        fun visit(v: View, depth: Int, inChannel: Boolean) {
            if (--budget < 0 || v === host || v.width < root.width * .8f ||
                v.height < minHeight || !visible(v, root.width)) return
            val type = v.javaClass.name
            if (v is ViewGroup && type == "com.taobao.tao.infoflow.multitab.viewprovider.viewpager.MultiTabViewPager") {
                pager = v
                scroll = v.scrollX
            }
            val channel = inChannel || type == "com.taobao.tao.infoflow.multitab.SubWrapFrameLayout"
            val list = v.javaClass.simpleName.endsWith("RecyclerView") || v is android.widget.AbsListView
            if (isWeb(v) || type == UNICORN || list) {
                if (channel || flash || type == UNICORN) {
                    if (viewport != null) conflict = true
                    viewport = v
                }
                return
            }
            if (v !is ViewGroup || depth >= 24) return
            for (i in 0 until v.childCount) {
                visit(v.getChildAt(i), depth + 1, channel)
                if (conflict || budget < 0) return
            }
        }
        visit(root, 0, false)
        return if (conflict || budget < 0) null else viewport
    }

    private fun releaseBottomInset(content: View, root: ViewGroup) {
        val display = root.rootView
        val maxGap = host.height * 2
        var v = content
        repeat(20) {
            if (v === root) return
            val parent = v.parent as? ViewGroup ?: return
            if (parent.width < root.width * .8f) return
            parent.getLocationInWindow(xy)
            val bottom = xy[1] + parent.height
            if (abs(display.height - bottom) <= maxGap && v.width >= root.width * .85f) {
                val gap = parent.height - v.bottom
                val params = v.layoutParams as? ViewGroup.MarginLayoutParams
                // Match exactly the space taken out of the viewport. Do not
                // resize list cells, the scrollable's content or a footer.
                if (gap in 1..maxGap && params != null && params.bottomMargin == gap &&
                    fixes.none { it.view === v && it.margin != null }) {
                    fixes.add(Inset(v, params, gap))
                    params.bottomMargin = 0
                    v.requestLayout()
                } else if (gap in 1..maxGap && parent.paddingBottom == gap &&
                    parent !== root && fixes.none { it.view === parent && it.margin == null }) {
                    fixes.add(Inset(parent, null, gap))
                    parent.setPadding(parent.paddingLeft, parent.paddingTop, parent.paddingRight, 0)
                }
            }
            v = parent
        }
    }

    private fun unbind() {
        surface.release()
        web.release()
        hardwareWeb?.takeIf { it.layerType == View.LAYER_TYPE_HARDWARE }
            ?.setLayerType(View.LAYER_TYPE_NONE, null)
        hardwareWeb = null
        engine = null
        target = null
        for (fix in fixes) fix.restore()
        fixes.clear()
    }

    fun dispose() {
        observer?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layout)
        observer = null
        unbind()
        page = null
        pager = null
        scroll = 0
        next = 0L
        dirty = true
    }

    private companion object {
        const val UNICORN = "io.unicorn.embedding.android.UnicornView"
    }
}

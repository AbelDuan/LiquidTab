package io.github.offlineglass.hook.adapters.taobao

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import io.github.offlineglass.hook.GlassHostLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Owns Taobao homepage coupon positioning independently of the shared glass host. */
internal class TaobaoPageChrome {
    private var taobaoCouponStrip: View? = null
    private var baseY = 0f
    private var appliedY = Float.NaN
    private var nextProbe = 0L
    private val clips = java.util.WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()

    private fun releaseCoupon() {
        taobaoCouponStrip?.let { if (it.translationY == appliedY) it.translationY = baseY }
        for ((view, original) in clips) {
            if (!view.clipChildren) view.clipChildren = original.first
            if (!view.clipToPadding) view.clipToPadding = original.second
        }
        clips.clear()
        taobaoCouponStrip = null
        appliedY = Float.NaN
    }

    private val taobaoCartBasePaddings = java.util.WeakHashMap<View, IntArray>()
    private var taobaoCartRoot: ViewGroup? = null
    private val cartHostLocation = IntArray(2)
    private val cartRootLocation = IntArray(2)
    private var cartRootId = 0
    private var cartProbeTree: android.view.ViewTreeObserver? = null
    private var cartProbeAfter = 0L
    private val cartLayout = android.view.ViewTreeObserver.OnGlobalLayoutListener { cartProbeAfter = 0L }

    private fun clearCartProbe() {
        cartProbeTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(cartLayout)
        cartProbeTree = null
        cartProbeAfter = 0L
    }
    private var cartInitialLayoutRequested: View? = null
    private var gestureDownY = Float.NaN
    private var gestureActive = false

    fun onWindowTouch(host: View, event: MotionEvent, flashSaleActive: Boolean) {
        if (!flashSaleActive) return
        val glassHost = host as? GlassHostLayout ?: return
        val density = host.resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureDownY = event.rawY
                gestureActive = false
            }
            MotionEvent.ACTION_MOVE -> {
                val downY = gestureDownY
                if (!downY.isNaN() && abs(event.rawY - downY) >= 8f * density) {
                    gestureActive = true
                    glassHost.adapterShowDuringScroll()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gestureActive) glassHost.adapterHideAfter(3_000L)
                gestureDownY = Float.NaN
                gestureActive = false
            }
        }
    }

    // The native resource is declared in current public.xml. Do not guess a
    // campaign from its size or an arbitrary matching offer in the product list.
    private var couponId: Int? = null
    private var couponTree: android.view.ViewTreeObserver? = null
    private var couponWindow = java.lang.ref.WeakReference<ViewGroup>(null)
    private var couponDirty = true
    private val couponLayout = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        couponDirty = true
    }
    private val couponLocation = IntArray(2)
    private val couponHostLocation = IntArray(2)

    private fun watchChromeLayout(root: ViewGroup) {
        if (couponWindow.get() !== root || couponTree?.isAlive != true) {
            couponTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(couponLayout)
            releaseCoupon()
            nextProbe = 0L
            couponWindow = java.lang.ref.WeakReference(root)
            couponTree = root.viewTreeObserver.also { it.addOnGlobalLayoutListener(couponLayout) }
            couponDirty = true
        }
    }

    fun adjustCoupon(host: View, navigationSource: ViewGroup?, flashSaleActive: Boolean) {
        if (!host.isAttachedToWindow || flashSaleActive) {
            if (couponTree != null) {
                couponTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(couponLayout)
                couponTree = null
                couponWindow.clear()
                releaseCoupon()
            }
            return
        }
        val root = host.rootView as? ViewGroup ?: return
        watchChromeLayout(root)
        var strip = taobaoCouponStrip?.takeIf { it.isAttachedToWindow && it.isShown && it.rootView === root }
        if (strip !== taobaoCouponStrip) {
            releaseCoupon()
            couponDirty = true
            nextProbe = 0L
        }
        if (couponDirty && SystemClock.uptimeMillis() >= nextProbe) {
            couponDirty = false
            val id = couponId ?: host.resources.getIdentifier("homepage_pop_view", "id", host.context.packageName).also { couponId = it }
            strip = null
            if (id != 0) {
                var matches = 0
                var left = 512
                fun visit(view: View, depth: Int) {
                    if (--left < 0 || view === host || view === navigationSource || !view.isShown) return
                    if (view.id == id) { matches++; strip = view; return }
                    if (view !is ViewGroup || depth == 24 || view.javaClass.simpleName.endsWith("RecyclerView")) return
                    for (i in 0 until view.childCount) {
                        visit(view.getChildAt(i), depth + 1)
                        if (left < 0 || matches > 1) break
                    }
                }
                visit(root, 0)
                if (matches != 1 || left < 0) strip = null
            }
            if (strip !== taobaoCouponStrip) {
                releaseCoupon()
                baseY = strip?.translationY ?: 0f
            }
            val now = SystemClock.uptimeMillis()
            nextProbe = now + if (strip == null) 750L else 200L
            taobaoCouponStrip = strip
        }
        val target = strip ?: return
        val density = host.resources.displayMetrics.density
        host.getLocationOnScreen(couponHostLocation)
        if (couponHostLocation[1] <= 0 || host.width <= 0 || host.height <= 0) return
        if (target.translationY != appliedY) baseY = target.translationY
        val base = baseY
        target.getLocationOnScreen(couponLocation)
        val originalBottom = couponLocation[1] + target.height - (target.translationY - base)
        val wanted = base + couponHostLocation[1] - (TAOBAO_COUPON_GLASS_GAP_DP * density).roundToInt() - originalBottom
        if (abs(target.translationY - wanted) > 0.5f) target.translationY = wanted
        appliedY = target.translationY
        if (clips.isNotEmpty()) return
        var ancestor = target.parent as? ViewGroup
        repeat(6) {
            ancestor?.let { clips[it] = it.clipChildren to it.clipToPadding; if (it.clipChildren) it.clipChildren = false; if (it.clipToPadding) it.clipToPadding = false }
            ancestor = ancestor?.parent as? ViewGroup
        }
    }

    fun adjustCart(host: View, selectedIndex: Int) {
        if (!host.isAttachedToWindow) return
        if (selectedIndex != 3 || !host.hasWindowFocus()) {
            if (cartProbeTree != null) clearCartProbe()
            if (selectedIndex != 3 && taobaoCartRoot != null) taobaoCartRoot = null
            TaobaoCartNativeBridge.suspend()
            return
        }
        val root = host.rootView as? ViewGroup ?: return
        val resolvedRoot = taobaoCartRoot?.takeIf {
            it.isAttachedToWindow && it.rootView === root
        } ?: run {
            val now = SystemClock.uptimeMillis()
            val tree = root.viewTreeObserver
            if (tree === cartProbeTree && tree.isAlive && now < cartProbeAfter) return
            if (cartRootId == 0) cartRootId =
                host.resources.getIdentifier("icart_weex_root_view", "id", host.context.packageName)
            val cart = if (cartRootId == 0) null else root.findViewById<View>(cartRootId) as? ViewGroup
            if (cart == null || !cart.isAttachedToWindow) {
                taobaoCartRoot = null
                // Dynamic resources may arrive after first routing. The first layout
                // retries immediately; a missing root costs no per-frame window search.
                if (cartProbeTree !== tree) {
                    clearCartProbe()
                    cartProbeTree = tree.also { it.addOnGlobalLayoutListener(cartLayout) }
                }
                cartProbeAfter = now + 200L
                return
            }
            if (cartProbeTree != null) clearCartProbe()
            taobaoCartRoot = cart
            cart
        }
        // INVISIBLE -> VISIBLE may redraw without a layout. Keep a known,
        // attached cart out of the missing-root cooldown.
        if (!resolvedRoot.isShown) return
        if (resolvedRoot.width <= 0 || resolvedRoot.height <= 0) {
            // The engine deliberately starts with unmeasured children. Ask for
            // one native measure pass; do not assign dimensions or padding.
            if (cartInitialLayoutRequested !== resolvedRoot) {
                cartInitialLayoutRequested = resolvedRoot
                resolvedRoot.post {
                    if (resolvedRoot.isAttachedToWindow) {
                        resolvedRoot.requestLayout()
                        (resolvedRoot.parent as? View)?.requestLayout()
                    }
                }
            }
            return
        }
        val contentReady = (0 until resolvedRoot.childCount).any {
            val child = resolvedRoot.getChildAt(it)
            child.visibility == View.VISIBLE && child.width > 0 && child.height > 0
        }
        if (!contentReady) return

        val base = taobaoCartBasePaddings.getOrPut(resolvedRoot) {

            intArrayOf(

                resolvedRoot.paddingLeft,

                resolvedRoot.paddingTop,

                resolvedRoot.paddingRight,

                resolvedRoot.paddingBottom,

            )

        }

        (host as? GlassHostLayout)?.let { TaobaoCartInitialResource.prepareRoot(resolvedRoot, it) }
        if (TaobaoCartInitialResource.owns(resolvedRoot)) {
            ((host as? GlassHostLayout)?.appNavigationState as? TaobaoNavigationState)?.bindCartScene(resolvedRoot)
            (host as? GlassHostLayout)?.let {
                TaobaoCartInitialResource.bindNativeButtons(resolvedRoot, it)
            }
            if (resolvedRoot.paddingLeft != base[0] || resolvedRoot.paddingTop != base[1] ||
                resolvedRoot.paddingRight != base[2] || resolvedRoot.paddingBottom != base[3]) {
                resolvedRoot.setPadding(base[0], base[1], base[2], base[3])
            }
            if (resolvedRoot.clipChildren) resolvedRoot.clipChildren = false
            if (resolvedRoot.clipToPadding) resolvedRoot.clipToPadding = false
            return
        }

        val hostLocation = cartHostLocation.also(host::getLocationOnScreen)
        val cartLocation = cartRootLocation.also(resolvedRoot::getLocationOnScreen)

        val desiredCheckoutBottom = hostLocation[1] - host.translationY.roundToInt()

        val cartBottom = cartLocation[1] + resolvedRoot.height

        val requiredBottomPadding = (cartBottom - desiredCheckoutBottom)

            .coerceAtLeast(base[3])

            .coerceAtMost((resolvedRoot.height * 0.45f).roundToInt())

        if (resolvedRoot.paddingLeft != base[0] || resolvedRoot.paddingTop != base[1] ||

            resolvedRoot.paddingRight != base[2] || resolvedRoot.paddingBottom != requiredBottomPadding

        ) {

            resolvedRoot.setPadding(base[0], base[1], base[2], requiredBottomPadding)

            resolvedRoot.requestLayout()

            resolvedRoot.invalidate()

        }

        if (resolvedRoot.clipChildren) resolvedRoot.clipChildren = false
        if (resolvedRoot.clipToPadding) resolvedRoot.clipToPadding = false

        // Native engine owns RecyclerView sizing, including its 0x0 bootstrap.
        // Never compete with that layout by stretching its feed on every draw.

    }



    fun dispose() {
        couponTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(couponLayout)
        couponTree = null; couponWindow.clear(); couponDirty = true
        TaobaoCartNativeBridge.clear()
        clearCartProbe()
        taobaoCartRoot = null
        cartRootId = 0
        cartInitialLayoutRequested = null
        releaseCoupon()
    }

    private companion object {
        const val TAOBAO_COUPON_GLASS_GAP_DP = 4f
    }
}

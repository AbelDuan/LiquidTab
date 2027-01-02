package io.github.offlineglass.hook.adapters.tiktok

import io.github.offlineglass.hook.adapters.shortfeed.isTallVideo
import android.view.Gravity
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch

/** Normalize actual player view placements without renamed renderer classes. */
internal object TikTokPlayerLayout {
    private var installed = false
    private var coverId = 0
    private val modal = TikTokPageLayout()
    private val media = java.util.WeakHashMap<View, Boolean>()
    fun owns(view: View) = media.containsKey(view)

    fun install(loader: ClassLoader) {
        if (installed) return
        TikTokAdaptationCommit.install(loader)
        val cell = Class.forName("com.ss.android.ugc.aweme.feed.adapter.VideoViewCell", false, loader)
        check(View::class.java.isAssignableFrom(cell.getDeclaredMethod("getVideoView").returnType))
        XposedBridge.hookAllMethods(cell, "getVideoView", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.result as? View ?: return
                media[view] = true
                if (view is TextureView) TikTokTextureHooks.observe(view)
                TikTokVideoCenter.prepare(view)
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setLayoutParams", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? View ?: return
                val original = param.args.firstOrNull() as? FrameLayout.LayoutParams ?: return
                if (original.width <= 0 || original.height <= 0) return
                val parent = view.parent as? ViewGroup ?: return
                val player = owns(view)
                if (!player && view !is SurfaceView && view !is TextureView) {
                    if (view.id == View.NO_ID) return
                    if (coverId == 0) coverId = view.resources.getIdentifier("cover", "id",
                        "com.zhiliaoapp.musically").takeIf { it != 0 } ?: View.NO_ID
                    if (view.id != coverId) return
                }
                if (!player && (coverId <= 0 || view.id != coverId) &&
                    AdapterNavigationSearch.resourceEntryName(parent) != "player_view") return
                val viewport = TikTokVideoCenter.feedViewport(view) ?: return
                param.args[0] = fit(original, viewport.first, viewport.second, tallVideoFill(view))
            }
        })
        installed = true
    }

    fun update(parent: ViewGroup) {
        if (modal.overlayVisible(parent.rootView)) return
        if (parent.clipBounds != null) parent.clipBounds = null
        for (i in 0 until parent.childCount) {
            val surface = parent.getChildAt(i)
            if (surface !is SurfaceView && surface !is TextureView) continue
            if (surface.clipBounds != null) surface.clipBounds = null
            // Native transitions own the transforms; placement is committed by setLayoutParams.
        }
    }

    fun tallVideoFill(view: View): Boolean {
        val config = io.github.offlineglass.hook.HookConfigReader.read(view.context, "com.zhiliaoapp.musically")
        return config.enabled && config.tallVideoFill
    }

    fun fit(original: FrameLayout.LayoutParams, width: Int, height: Int,
            fillTallVideo: Boolean = false): FrameLayout.LayoutParams {
        val fillHeight = fillTallVideo && isTallVideo(original.width, original.height)
        val scale = if (fillHeight) height.toDouble() / original.height
            else minOf(width.toDouble()/original.width, height.toDouble()/original.height)
        val h = if (fillHeight) height.coerceAtLeast(1) else (original.height*scale).toInt().coerceAtLeast(1)
        val w = (original.width*scale).toInt().coerceAtLeast(1)
        return FrameLayout.LayoutParams(original).apply {
            this.width = w; this.height = h
            gravity = Gravity.CENTER
            setMargins(0, 0, 0, 0)
        }
    }
}

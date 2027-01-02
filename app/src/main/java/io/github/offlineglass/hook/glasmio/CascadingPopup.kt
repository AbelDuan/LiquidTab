package io.github.offlineglass.hook.glasmio

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioMenuAnchorState
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenu
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem as Item
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.roundToInt

/** One set of mutable Glasmio programs per filter button. The worker never owns
 * a View or Activity. An early tap uses Glasmio's normal path without waiting. */
internal class CascadingPrograms {
    private var started = false
    @Volatile private var ready: GlasmioMenuAnchorState? = null

    fun prepare() {
        if (started || android.os.Build.VERSION.SDK_INT < 33) return
        started = true
        Dispatchers.Default.dispatch(EmptyCoroutineContext) {
            runCatching { GlasmioMenuAnchorState().apply { prewarmShaders() } }
                .onSuccess { ready = it }
                .onFailure { Log.w("LiquidTabMenu", "Menu shader warm-up unavailable", it) }
        }
    }

    fun bind(rect: Rect) = ready?.takeUnless { it.isAcquired }?.also { it.bind(null, rect) }
}

/** The Glasmio popup, its source layer and scheduler lease live only while open.
 * Keep the composition resumed during focus transfer to the popup window. */
internal class CascadingPopup(private val host: ViewGroup, private val anchor: View, private val heading: String) : SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry
    private val view = ComposeView(GlasmioContext(host.context))
    private val window = GlasmioWindow.acquire(host.context)
    private var disposed = false
    private val underlay = RenderNode("LiquidTab menu frost")

    fun show(page: View, pager: View?, programs: CascadingPrograms, dark: Boolean,
             groups: List<Item>, dismiss: () -> Unit) {
        val xy = IntArray(2)
        anchor.getLocationInWindow(xy)
        val rect = Rect(xy[0].toFloat(), xy[1].toFloat(), (xy[0]+anchor.width).toFloat(), (xy[1]+anchor.height).toFloat())
        val menuAnchor = programs.bind(rect)
        // Do not feed the fading trigger, status blur and other lenses back into
        // the menu. Retain just the results, in their parent's coordinate space.
        val results = pager?.takeIf { it.isShown && it.rootView === host.rootView }
        val listNode = results?.let(SurfaceSafeScene::retained)
        val input = results?.takeIf { listNode != null } ?: page
        val source = listNode ?: requireNotNull(SurfaceSafeScene.retained(page))
        val parent = input.parent as View
        host.getLocationInWindow(xy)
        val hostX = xy[0]
        val hostY = xy[1]
        parent.getLocationInWindow(xy)
        // Keep about six texels per blur radius on dense screens. Only the
        // shared frost input changes resolution, never menu text or optics.
        val blurPx = 9f * host.resources.displayMetrics.density
        val scale = (blurPx / 6f).roundToInt().coerceIn(2, 6)
        val radius = blurPx / scale
        underlay.setPosition(0, 0, (host.width + scale - 1) / scale, (host.height + scale - 1) / scale)
        underlay.setClipToBounds(true)
        underlay.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        val layer = underlay.beginRecording()
        try {
            layer.drawColor(if (dark) 0xff17181a.toInt() else Color.WHITE)
            layer.scale(1f / scale, 1f / scale)
            layer.translate((xy[0] - hostX - parent.scrollX).toFloat(), (xy[1] - hostY - parent.scrollY).toFloat())
            SurfaceSafeScene.draw(layer, input, source, SurfaceSafeScene.paths(input))
            layer.drawColor(if (dark) 0x48777581 else 0x44ffffff)
        } finally { underlay.endRecording() }
        controller.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setParentCompositionContext(window.recomposer)
        view.setContent {
            GlasmioTheme(isDark = dark) {
                val scene = rememberLayerBackdrop {
                    val canvas = drawContext.canvas.nativeCanvas
                    val save = canvas.save()
                    try {
                        canvas.scale(scale.toFloat(), scale.toFloat())
                        canvas.drawRenderNode(underlay)
                    } finally { canvas.restoreToCount(save) }
                }
                Box(Modifier.fillMaxSize()) {
                    // Popup coordinates belong to a different Compose owner. Both menu
                    // levels resolve the recorded layer through its screen position.
                    Box(Modifier.fillMaxSize().graphicsLayer().layerBackdrop(scene).trackBackdropPosition(scene))
                    GlasmioCascadingMenu(
                        anchorBounds = rect, items = groups, title = heading,
                        expandedDescription = "收起", collapsedDescription = "展开",
                        backdrop = scene, morphFromAnchor = true, menuAnchorState = menuAnchor,
                        onTriggerAlphaChanged = { if (!disposed) anchor.alpha = it.coerceIn(0f, 1f) },
                        onDismiss = { if (!disposed) host.post { if (!disposed) dismiss() } },
                    )
                }
            }
        }
        host.addView(view, -1, -1)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        anchor.alpha = 1f
        view.disposeComposition()
        underlay.discardDisplayList()
        host.removeView(view)
        lifecycle.currentState = Lifecycle.State.DESTROYED
        window.release(host.context, true)
    }
}

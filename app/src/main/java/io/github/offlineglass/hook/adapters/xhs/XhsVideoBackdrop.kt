package io.github.offlineglass.hook.adapters.xhs

import android.graphics.RenderNode
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.glasmio.SurfaceSafeScene
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** One retained scene for the current player layers. Video buffers stay in TextureView. */
internal class XhsVideoBackdrop {
    val scene = RenderNode("XHS-shared-video-backdrop")
    private var sources = emptyList<View>()
    private val textures = ArrayList<TextureView>()
    private val inputs = ArrayList<View>()
    private var video = false
    private var dirtyBinding = true
    private val changed = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> dirtyBinding = true }
    private var recordedGeometry = Long.MIN_VALUE
    private var recordedRevision = Long.MIN_VALUE
    private var recordedRoot: View? = null
    var nativeSurface = false
        private set
    private var hasReplay = false
    private val nodes = ArrayList<RenderNode?>()
    private val position = IntArray(2)
    private val origin = IntArray(2)
    private var scanAt = 0L
    private var textureUpdatePending = false
    private val owner = WeakReference(this)

    // Read before native drawing clears these flags. TextureView invalidates
    // itself on frame arrival even when its app listener is absent or replaced.
    fun consumeContentUpdate(): Boolean {
        val pending = textureUpdatePending
        textureUpdatePending = false
        if (!hasReplay) return false
        return pending || textures.any { it.isAttachedToWindow && it.isShown && it.isDirty } ||
            sources.any { it.isDirty }
    }

    fun bind(players: List<View>, video: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (sources == players && this.video == video && !dirtyBinding && now - scanAt < 500L &&
            textures.all { it.isAttachedToWindow && it.isShown }) return
        if (sources != players || this.video != video) {
            sources.forEach { it.removeOnLayoutChangeListener(changed) }
            sources = players.toList()
            this.video = video
            if (video) sources.forEach { it.addOnLayoutChangeListener(changed) }
        }
        dirtyBinding = false
        scanAt = now
        unregisterTextures()
        textures.clear()
        inputs.clear()
        if (!video) {
            inputs.addAll(sources)
            return
        }
        // Never record a mutable player ancestor. Even an empty display list
        // can later acquire a SurfaceView's HWUI position listener in place.
        for (player in sources) videoTexture(player)?.let { textures.add(it); inputs.add(it) }
        if (textures.isNotEmpty() && frameworkUpdates) for (texture in textures) owners[texture] = owner
    }

    private fun videoTexture(player: View): TextureView? {
        var budget = 64
        var result: TextureView? = null
        fun visit(view: View, depth: Int): Boolean {
            if (--budget < 0 || depth > 8) return false
            if (view.visibility != View.VISIBLE || view.alpha <= 0f) return true
            if (view is SurfaceView) return false
            if (view is TextureView) {
                if (result != null) return false
                result = view
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) if (!visit(view.getChildAt(i), depth + 1)) return false
            }
            return true
        }
        return if (visit(player, 0)) result else null
    }

    fun prepare(root: View): Long {
        if (sources.isEmpty() || root.width <= 0 || root.height <= 0) return Long.MIN_VALUE
        val replay = video || SurfaceSafeScene.canReplay()
        val revision = if (video) 0L else SurfaceSafeScene.revision()
        root.getLocationInWindow(origin)
        var signature = root.width.toLong() * 31 + root.height
        signature = signature * 31 + revision
        signature = signature * 31 + if (video) 1 else 0
        signature = signature * 31 + sources.size
        nodes.clear()
        for (source in inputs) {
            val node = if (replay && source.isAttachedToWindow && source.isShown && source.rootView === root.rootView)
                SurfaceSafeScene.retained(source) else null
            nodes.add(node)
            source.getLocationInWindow(position)
            signature = signature * 31 + System.identityHashCode(source)
            signature = signature * 31 + System.identityHashCode(node)
            signature = signature * 31 + position[0] - origin[0]
            signature = signature * 31 + position[1] - origin[1]
            signature = signature * 31 + source.width
            signature = signature * 31 + source.height
            signature = signature * 31 + source.x.toRawBits()
            signature = signature * 31 + source.y.toRawBits()
        }
        if (recordedRoot === root && recordedRevision == revision && recordedGeometry == signature &&
            scene.hasDisplayList()) return signature
        val paths = if (!video && replay) SurfaceSafeScene.paths(root) else null
        nativeSurface = video && (inputs.size != sources.size || nodes.any { it == null })
        hasReplay = false
        scene.setPosition(0, 0, root.width, root.height)
        val recording = scene.beginRecording(root.width, root.height)
        try {
            for (index in inputs.indices) {
                val source = inputs[index]
                val node = nodes[index] ?: continue
                source.getLocationInWindow(position)
                val saved = recording.save()
                recording.translate((position[0] - origin[0]).toFloat(), (position[1] - origin[1]).toFloat())
                recording.clipRect(0, 0, source.width, source.height)
                recording.translate(-source.x, -source.y)
                if (video) {
                    if (source is TextureView) recording.drawRenderNode(node)
                } else SurfaceSafeScene.draw(recording, source, node, paths)
                hasReplay = true
                recording.restoreToCount(saved)
            }
        } finally { scene.endRecording() }
        recordedGeometry = signature
        recordedRoot = root
        recordedRevision = revision
        return signature
    }

    fun release() {
        if (sources.isEmpty() && !scene.hasDisplayList()) return
        sources.forEach { it.removeOnLayoutChangeListener(changed) }
        sources = emptyList()
        inputs.clear()
        dirtyBinding = true
        unregisterTextures()
        textures.clear()
        textureUpdatePending = false
        nodes.clear()
        scanAt = 0L
        scene.discardDisplayList()
        recordedGeometry = Long.MIN_VALUE
        recordedRevision = Long.MIN_VALUE
        recordedRoot = null
        nativeSurface = false
        hasReplay = false
    }

    private fun unregisterTextures() {
        for (texture in textures) if (owners[texture] === owner) owners.remove(texture)
    }

    companion object {
        private val owners = WeakHashMap<TextureView, WeakReference<XhsVideoBackdrop>>()
        private val frameworkUpdates by lazy {
            runCatching {
                // Framework frame arrival marks the texture layer before traversal.
                // The player is free to replace its SurfaceTextureListener.
                val method = TextureView::class.java.getDeclaredMethod("updateLayer")
                check(method.returnType == Void.TYPE)
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val texture = param.thisObject as? TextureView ?: return
                        val backdrop = owners[texture]?.get() ?: return
                        if (texture.isAttachedToWindow && texture.isShown) backdrop.textureUpdatePending = true
                    }
                })
            }.onFailure { android.util.Log.w("LiquidTabInject", "XHS framework texture signal unavailable", it) }.isSuccess
        }
    }
}

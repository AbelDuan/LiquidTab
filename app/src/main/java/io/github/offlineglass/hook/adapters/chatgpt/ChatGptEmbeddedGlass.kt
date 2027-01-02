package io.github.offlineglass.hook.adapters.chatgpt

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RenderNode
import android.view.View
import androidx.compose.ui.graphics.Shape
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.glasmio.GlasmioControls
import java.lang.ref.WeakReference

/**
 * Compose can reuse the background display list after the panel's own texture
 * becomes ready. Give the panel a replaceable child, leaving the editor, icons
 * and native hit targets in the original display list.
 */
internal class ChatGptEmbeddedGlass(private val anchor: View, private val surface: ChatGptSurface) {
    private val panel = GlasmioControls()
    private var owner: WeakReference<Any>? = null
    private var child: RenderNode? = null
    private var input: RenderNode? = null
    private var offset = 0f
    private var key = 0L
    private var refreshRequested = false
    private var reported = ""

    fun draw(node: Any, canvas: Canvas, config: GlassConfig, dark: Boolean, scene: RenderNode?,
             translation: Float, width: Int, height: Int, revision: Long?, shape: Shape, clip: Path): Boolean {
        if (owner?.get() !== node) {
            release()
            owner = WeakReference(node)
        }
        val output = child ?: RenderNode("ChatGPT-glasmio-$surface").also { child = it }
        output.setPosition(0, 0, width, height)
        refreshRequested = false
        input = scene
        offset = translation
        key = revision ?: 0L
        val recording = output.beginRecording(width, height)
        val painted = try {
            panel.draw(anchor, recording, config, dark, scene, translation, translation, width, height,
                signature = key, contour = shape)
        } finally { output.endRecording() }
        if (!painted) {
            report("panel unavailable")
            return false
        }
        val save = canvas.save()
        try {
            canvas.clipPath(clip)
            canvas.drawRenderNode(output)
        } finally { canvas.restoreToCount(save) }
        report(if (scene == null) "awaiting source" else "Glasmio submitted")
        return true
    }

    // Called once per owner from pre-draw, never from an independent frame timer.
    fun refresh(node: Any): Boolean {
        if (owner?.get() !== node || refreshRequested || !anchor.isShown) return false
        val output = child ?: return false
        return try {
            val scene = input
            if (scene == null) {
                if (!ChatGptPageSource.hasBackdrop(node)) return false
            } else if (output.hasDisplayList() && scene.hasDisplayList() &&
                ChatGptPageSource.sceneCurrent(node, key)) {
                if (panel.prepareEmbeddedFrame(anchor)) {
                    panel.refreshEmbeddedOutput(anchor, output, scene, offset, offset, key)
                    report("Glasmio refreshed")
                }
                return false
            }
            refreshRequested = true
            true
        } catch (failure: Exception) {
            report("refresh failed " + failure.javaClass.simpleName)
            refreshRequested = true
            true
        }
    }

    private fun report(state: String) {
        if (state == reported || reported == "Glasmio refreshed" && state == "Glasmio submitted") return
        reported = state
        ChatGptDiagnostics.report(anchor.context, "output.$surface", state)
    }

    fun release() {
        if (child == null) return
        panel.release()
        child?.discardDisplayList()
        child = null
        input = null
        owner = null
        refreshRequested = false
        report("released")
    }
}

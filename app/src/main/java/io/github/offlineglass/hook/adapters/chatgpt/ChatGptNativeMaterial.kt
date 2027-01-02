package io.github.offlineglass.hook.adapters.chatgpt

import io.github.offlineglass.rendering.setFloatUniformExact


import android.graphics.Canvas
import android.graphics.Color
import android.graphics.BlendMode
import io.github.offlineglass.rendering.GlassEdgeHighlight
import android.graphics.Path
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.view.View
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.BloomTiltTracker
import io.github.offlineglass.rendering.KYANT_LENS_SHADER
import io.github.offlineglass.rendering.PostureGlass
import kotlin.math.ceil
import kotlin.math.min

/** Consumer-only display list. Its children are native Haze source layers, never the View root. */
internal class ChatGptNativeMaterial(private val anchor: View, private val surface: ChatGptSurface) {
    private val inputContour = surface == ChatGptSurface.COMPOSER || surface == ChatGptSurface.SEARCH
    private val embedded = ChatGptEmbeddedGlass(anchor, surface)
    private val edge by lazy { ChatGptHairline() }
    private var glasmioRim = false
    private var rimReported = false
    fun refreshOutput(node: Any) = embedded.refresh(node)
    private val hairline = Paint(Paint.ANTI_ALIAS_FLAG)
    private var opticalRadius = Float.NaN
    private var opticalDensity = Float.NaN
    private val rimPass: (Canvas) -> Unit = ::drawRim
    private var rimDark = false
    private fun drawRim(canvas: Canvas) {
        val save = canvas.save()
        try {
            canvas.clipPath(continuous)
            if (glasmioRim) {
                val band = edge.draw(canvas, continuous, rimDark)
                if (!rimReported) {
                    rimReported = true
                    ChatGptDiagnostics.report(anchor.context, "rim.$surface", band)
                }
            } else GlassEdgeHighlight.drawPanelHairline(canvas, continuous, hairline, opticalDensity, rimDark)
        } finally { canvas.restoreToCount(save) }
    }
    private var glassShape: androidx.compose.ui.graphics.Shape? = null
    private val sample = RenderNode("LiquidTab-ChatGPT-$surface")
    private val lens: RuntimeShader? = runCatching {
        PostureGlass.shader(if (inputContour)
            ChatGptComposerOptics.source
            else "uniform float4 safeSampleBounds;\n" + KYANT_LENS_SHADER)
    }.getOrElse {
        ChatGptDiagnostics.report(anchor.context, "shaderError", it.toString())
        null
    }
    private val contour = ChatGptContour()
    private val independentShadow = ChatGptControlShadow(surface.name)

    private val highlight by lazy {
        runCatching { io.github.offlineglass.rendering.GlassEdgeHighlight.shader().apply {
        setFloatUniform("highlightAlpha",.25f);setColorUniform("strokeColor",Color.WHITE)
        setFloatUniform("strokeAlphaMul",if(inputContour)0f else .12f)
        setColorUniform("lightColor1",Color.WHITE);setFloatUniform("lightIntensity1",1f)
        setFloatUniform("lightDir2",0f,.19611613f,-.9805807f)
            setColorUniform("lightColor2",Color.WHITE);setFloatUniform("lightIntensity2",.4f)
        } }.onFailure {
            ChatGptDiagnostics.report(anchor.context, "highlightFailure.$surface", it.toString())
        }.getOrNull()
    }
    private var highlightFailed = false
    private var highlightShape: ChatGptComposeBackground.Shape? = null
    private var highlightX=Float.NaN
    private var highlightY=Float.NaN
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val continuous = Path()
    private val outsideComposer = Path()
    private val composerMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.DST_OUT }
    private var cornerKey = ""
    private var effectKey = ""
    private var appliedRefraction = Float.NaN
    private var opticsKey = ""
    private var recordingKey: Long? = null
    private var recordedWidth=Float.NaN;private var recordedHeight=Float.NaN;private var recordedPad=-1
    private var reportedShape:ChatGptComposeBackground.Shape?=null
    private var reportedConfig:GlassConfig?=null;private var reportedSources=-1
    private var sourceCount = 0
    private var geometryShape:ChatGptComposeBackground.Shape?=null
    private var geometryDensity=Float.NaN
    private var effectiveRadiiCache=FloatArray(4)
    private var geometryKey=""
    private var appliedRadius=Float.NaN;private var appliedPad=-1;private var appliedLiquid:Boolean?=null


    fun draw(canvas: Canvas, consumer: Any, screen: Rect, shape: ChatGptComposeBackground.Shape): Boolean {
        if (!canvas.isHardwareAccelerated || screen.isEmpty) return false
        val config = ChatGptLiveConfig.material(anchor.context)
        if (!config.enabled) { suspendRendering(); return false }
        val density = anchor.resources.displayMetrics.density
        // Composer may expose a generic Path outline, unlike header buttons.
        // Its cornerRadii array is then all zero; that is not a rectangular input.
        val geometryChanged=geometryShape!==shape||geometryDensity!=density
        if(geometryChanged){
        geometryShape=shape;geometryDensity=density
            val limit = min(shape.width, shape.height) * .5f
            val radius = when {
                // A one-line editor is clipped by the native capsule (52 dp tall).
                // Inscribing a smaller radius here cuts the four shoulders off the rim.
                // Keep this radius bounded when the editor expands to multiple lines.
                inputContour -> min(26f * density, limit)
                surface == ChatGptSurface.POPUP -> 22f * density
                else -> limit
            }.coerceIn(0f, limit)
            effectiveRadiiCache = FloatArray(4) { radius }
            geometryKey = "${shape.width}/${shape.height}/$radius/$density"
        }
        val effectiveRadii = effectiveRadiiCache
        val key = geometryKey
        if (cornerKey != key) {
            if (opticalRadius != effectiveRadii[0] || opticalDensity != density) {
                opticalRadius = effectiveRadii[0]
                opticalDensity = density
                glassShape = contour.shape(opticalRadius, density)
            }
            contour.resolve(continuous, shape.width, shape.height, glassShape!!, density)
            edge.resize(shape.width, shape.height, opticalRadius, density)
            cornerKey = key
            if (inputContour) {
                outsideComposer.set(continuous)
                outsideComposer.toggleInverseFillType()
            }
        }
        shape.contentClip = continuous
        val useGlasmio = config.activeGlasmioFace != null
        // The outer edge of a Compose background is clipped by its parent.
        // Finish its hairline inside that boundary, after native content.
        glasmioRim = useGlasmio
        val rimEnabled = (useGlasmio || config.outlineEnabled) && !config.solidBarEnabled &&
            (useGlasmio || surface != ChatGptSurface.POPUP && surface != ChatGptSurface.SEARCH)
        rimDark = anchor.resources.configuration.uiMode and 0x30 == 0x20
        shape.afterContent = if (rimEnabled) rimPass else null
        if (!useGlasmio) embedded.release()
        if (config.solidBarEnabled) {
            if (recordingKey != null || sample.hasDisplayList()) suspendRendering()
            PostureGlass.track(anchor, false)
            val dark = anchor.resources.configuration.uiMode and 0x30 == 0x20
            io.github.offlineglass.rendering.FlatGlassSurface.draw(canvas, continuous, paint,
                if (dark) Color.rgb(32, 32, 34) else Color.WHITE, dark, density, config.outlineEnabled)
            return true
        }
        val radius = (config.activeGlasmioFace?.blurRadius ?: config.blurRadius) * density
        val pad = ceil(NativeBackdropBlur.padding(radius, 24f * density * config.refractionPaddingScale)).toInt()
        val renderScale = if (inputContour && !useGlasmio) .75f else 1f
        val width = ceil((shape.width+2*pad)*renderScale).toInt()
        val height = ceil((shape.height+2*pad)*renderScale).toInt()
        val producerKey = ChatGptHazeBackdrop.recordingKey(consumer, inputContour)
        val live = if (useGlasmio && inputContour && producerKey != null) ChatGptPageSource.localScene(consumer) else null
        if (producerKey == null && !useGlasmio) {
            independentShadow.hide()
            return false
        }

        if (producerKey != null && live == null && (producerKey != recordingKey || sample.width != width || sample.height != height ||
            recordedWidth != shape.width || recordedHeight != shape.height || recordedPad != pad || !sample.hasDisplayList())) {
            sample.setPosition(0, 0, width, height)
            val recording = sample.beginRecording(width, height)
            try {
                recording.scale(renderScale,renderScale)
                sourceCount = ChatGptHazeBackdrop.draw(recording, anchor, consumer, screen, shape.width, shape.height, pad)
            } finally { sample.endRecording() }
            recordingKey = if (sourceCount > 0) producerKey else null
            recordedWidth=shape.width;recordedHeight=shape.height;recordedPad=pad
        }
        val count = if (producerKey == null) 0 else if (live != null) 1 else sourceCount
        if(reportedShape==null||reportedConfig!==config||reportedSources!=count){
        reportedShape=shape;reportedConfig=config;reportedSources=count
        ChatGptDiagnostics.report(anchor.context, "material.$surface",
            "glasmio=$useGlasmio; face=${config.activeGlasmioFace}; radius=$opticalRadius; extraRim=$rimEnabled; nativeSources=$count; nativeSize=${shape.width}x${shape.height}; screen=$screen; blurPx=$radius; liquid=${config.liquidGlassEnabled}; lens=${lens != null}; nativeBorderSkipped=${ChatGptComposeBackground.hasSkippedBorder(consumer)}; nativeShadowSkipped=${ChatGptComposeBackground.hasSkippedShadow(consumer)}")
        }
        if (count == 0 && !useGlasmio) {
            independentShadow.hide()
            return false
        }
        val dark = anchor.resources.configuration.uiMode and 0x30 == 0x20

        if (!useGlasmio && (!dark || surface == ChatGptSurface.ACTIONS) && ChatGptBindings.exteriorShadow) {
            runCatching { independentShadow.update(anchor,consumer,continuous,shape.width,shape.height,density,key,glow = dark) }
                .onFailure {
                    independentShadow.hide()
                    ChatGptDiagnostics.report(anchor.context, "exteriorShadowFailure.$surface", it.toString())
                }
        } else independentShadow.hide()
        if (useGlasmio) {
            PostureGlass.track(anchor, false)
            sample.setRenderEffect(null)
            appliedRadius = Float.NaN
            val offset = if (live == null) -pad.toFloat() else 0f
            return embedded.draw(consumer, canvas, config, dark, if (count == 0) null else live ?: sample,
                offset, ceil(shape.width).toInt(), ceil(shape.height).toInt(), producerKey, glassShape!!, continuous)
        }
        if (key != effectKey || radius != appliedRadius || pad != appliedPad || config.liquidGlassEnabled != appliedLiquid ||
            appliedRefraction != config.refractionStrength) {
        appliedRefraction = config.refractionStrength
        effectKey = key;appliedRadius=radius;appliedPad=pad;appliedLiquid=config.liquidGlassEnabled
        val blur = if (radius > 0f) NativeBackdropBlur.effect(radius*renderScale, 1.25f) else null
        val refraction = if (config.liquidGlassEnabled) lens?.let {
            if (inputContour) {
                if (opticsKey != key) {
                    val opticalPath = Path(continuous).apply {
                        transform(android.graphics.Matrix().apply { setScale(renderScale,renderScale) })
                    }
                    ChatGptComposerOptics.bind(it, opticalPath, (effectiveRadii.maxOrNull() ?: 0f)*renderScale)
                    opticsKey = key
                }
                it.setFloatUniform("detachedGeometry", 0f,0f,0f)
                it.setFloatUniformExact("unifiedDropletPilot", 0f)
                it.setFloatUniformExact("directionalRimPilot", 0f)
                it.setFloatUniformExact("monotoneFlowPilot", 0f)
            }
            it.setFloatUniform("size", shape.width*renderScale, shape.height*renderScale)
            it.setFloatUniform("offset", -pad*renderScale, -pad*renderScale)
            it.setFloatUniform("cornerRadii", effectiveRadii.map { radius -> radius*renderScale }.toFloatArray())
            it.setFloatUniform("safeSampleBounds", 0f, 0f, width.toFloat(), height.toFloat())
            it.setFloatUniform("refractionHeight", min(shape.height / 3f, 12f * density)*renderScale)
            it.setFloatUniform("refractionAmount", -24f * density*renderScale * config.refractionScale)
            it.setFloatUniform("depthEffect", 0f)
            RenderEffect.createRuntimeShaderEffect(it, "content")
        } else null
        sample.setRenderEffect(if (refraction != null && blur != null)
            RenderEffect.createChainEffect(refraction, blur) else refraction ?: blur)
        }
        lens?.let { PostureGlass.sync(it, anchor, config.liquidGlassEnabled && config.postureEffectsEnabled, config.liquidViscosity,
            config.flowHorizontalStrength, config.flowVerticalStrength) }
        val base = if (dark) Color.rgb(32, 32, 34) else Color.WHITE
        val alpha = ((if (dark) config.darkAlpha else config.lightAlpha) * 255).toInt().coerceIn(0, 255)
        val tint = (base and 0x00ffffff) or (alpha shl 24)
        if (inputContour) {
            // Mask once after composing the entire material. A path clip on the
            // filtered RenderNode otherwise introduces a hard, pixel-stepped edge.
            val layer = canvas.saveLayer(0f, 0f, shape.width, shape.height, null)
            try {
                canvas.clipRect(0f, 0f, shape.width, shape.height)
                canvas.drawColor(base)
                drawSample(canvas, pad, renderScale)
                canvas.drawColor(tint)
                canvas.drawPath(outsideComposer, composerMaskPaint)
            } finally {
                canvas.restoreToCount(layer)
            }
        } else {
            paint.color = base
            canvas.drawPath(continuous, paint)
            val saved = canvas.save()
            try {
                canvas.clipPath(continuous)
                drawSample(canvas, pad, renderScale)
            } finally {
                canvas.restoreToCount(saved)
            }
            paint.color = tint
            canvas.drawPath(continuous, paint)
        }
        if (config.outlineEnabled && !highlightFailed) highlight?.let { highlight ->
            try {
            if (highlightShape !== shape) {
                highlight.setFloatUniform("halfView", shape.width / 2f, shape.height / 2f)
                highlightShape = shape
            }
            // XhsDetailGlass.DetailBackground.drawHighlight, using the shared
            // two-light bloom shader and the exact XHS button contour.
            var gx = if (config.postureEffectsEnabled) BloomTiltTracker.gravityX else 0f
            var gy = if (config.postureEffectsEnabled) BloomTiltTracker.gravityY else 0f
            when (anchor.display?.rotation) {
                android.view.Surface.ROTATION_90 -> { val x = gx; gx = -gy; gy = x }
                android.view.Surface.ROTATION_180 -> { gx = -gx; gy = -gy }
                android.view.Surface.ROTATION_270 -> { val x = gx; gx = gy; gy = -x }
            }
            val length = kotlin.math.sqrt(gx * gx + gy * gy)
            if (length > .1f) { gx /= length; gy /= length } else { gx = 0f; gy = -1f }

            if(highlightX!=gx||highlightY!=gy){
                highlightX=gx;highlightY=gy
                highlight.setFloatUniform("lightDir1",gx,gy,-.05f)
            }
            paint.alpha = 255
            highlight.setFloatUniformExact("highlightAlpha", .50f * config.darkBarHighlightStrength)
            paint.shader = highlight
            paint.blendMode = BlendMode.SCREEN
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            io.github.offlineglass.rendering.GlassEdgeHighlight.draw(
                canvas, continuous, paint, highlight, density, dark, config.darkBarHighlightStrength > 0f,
                blackOutline = !rimEnabled)
            } catch (error: Exception) {
                highlightFailed = true
                ChatGptDiagnostics.report(anchor.context, "highlightFailure.$surface", error.toString())
            } finally {
                paint.shader = null
                paint.blendMode = BlendMode.SRC_OVER
                paint.style = Paint.Style.FILL
            }
        }

        return true
    }
    private fun drawSample(canvas: Canvas, pad: Int, renderScale: Float) {
        val saved = canvas.save()
        try {
            canvas.translate(-pad.toFloat(), -pad.toFloat())
            canvas.scale(1f / renderScale, 1f / renderScale)
            canvas.drawRenderNode(sample)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    fun syncShadowPosition() { independentShadow.syncPosition() }
    fun suspendRendering() {
        embedded.release()
        independentShadow.close()

        sample.discardDisplayList()
        recordingKey = null
        sourceCount = 0
    }
    fun close() { suspendRendering() }
}

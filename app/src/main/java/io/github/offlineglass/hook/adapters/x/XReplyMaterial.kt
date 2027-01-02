package io.github.offlineglass.hook.adapters.x

import io.github.offlineglass.rendering.setFloatUniformExact

import android.graphics.*
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import android.view.View
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.BloomTiltTracker
import io.github.offlineglass.hook.setBottomBarSquircle
import io.github.offlineglass.rendering.ContinuousControlOptics
import io.github.offlineglass.rendering.NativeBackdropBlur
import io.github.offlineglass.rendering.PostureGlass
import kotlin.math.ceil
import kotlin.math.min

/** Native-position material: one contour drives the mask, refraction normals and rim. */
internal class XReplyMaterial(private val anchor: View,private val source: XReplyPageSource,bridge: XComposeBridge) {
    private companion object {
        const val LENS_HEIGHT_DP=16f
        const val LENS_AMOUNT_DP=28f
        const val EXPANDED_LENS_HEIGHT_DP=20f
        const val EXPANDED_LENS_AMOUNT_DP=34f
    }
    private val halo=XReplyHalo(anchor,bridge)
    private val glasmio = io.github.offlineglass.hook.glasmio.GlasmioControls()
    private val hairline by lazy(LazyThreadSafetyMode.NONE) { XReplyHairline() }
    private var exteriorVisible=false
    private var sample=RenderNode("LiquidTab-X-reply-glass-front")
    private var staging=RenderNode("LiquidTab-X-reply-glass-staging")
    private val output=RenderNode("LiquidTab-X-reply-material")
    private var outputDark=false
    private var refreshes=0L
    private var sampleWidth=0f
    private var sampleHeight=0f
    private var samplePadding=0f
    private var sampleInputs: List<XReplyPageSource.Input>?=null
    private var currentEffect: RenderEffect?=null
    private var sampleEffect: RenderEffect?=null
    private var liveFrames=0L
    private var retainedFrames=0L
    private var waitingFrames=0L
    private var sceneRecords=0L
    private var sceneIssue=""
    private var shaderFailure=""
    private val shader by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { PostureGlass.shader(XReplyOptics.source) }.getOrElse {
            shaderFailure=it.stackTraceToString();null
        }
    }
    private val highlight by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { io.github.offlineglass.rendering.GlassEdgeHighlight.shader() }.getOrNull()
    }
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    val contour=Path()
    private var contourSize=Long.MIN_VALUE
    private var contourRadius=0f
    private var contourDensity=0f
    private var contourKey=""
    private var usingGlass = false
    private var glassShape: androidx.compose.ui.graphics.Shape? = null
    // Haze and the native editor retain this display list. A texture-only
    // update must not request another Haze draw on the same host in pre-draw.
    fun needsNativeDraw(): Boolean {
        if(!usingGlass || !glasmio.prepareEmbeddedFrame(anchor)) return false
        if(!output.hasDisplayList() || !sample.hasDisplayList() || sceneStatus!="live" ||
            outputDark!=(anchor.resources.configuration.uiMode and 0x30==0x20) ||
            contourDensity!=anchor.resources.displayMetrics.density ||
            sampleInputs?.any { !it.node.hasDisplayList() }!=false) return true
        return try {
            glasmio.refreshEmbeddedOutput(anchor,output,sample,-samplePadding,-samplePadding,sceneRecords)
            refreshes++
            false
        } catch (_: RuntimeException) {
            output.discardDisplayList()
            true
        }
    }
    private var effectKey=""
    private var sceneStatus="awaiting scene"
    private var materialMode="native fallback"
    val diagnostic: String get()="$materialMode $contourKey; material=$sceneStatus; frames=$liveFrames/$retainedFrames/$waitingFrames; records=$sceneRecords; refreshes=$refreshes; exterior=${halo.diagnostic}; ${sceneIssue.ifEmpty { source.diagnostic }}"
    private fun replyRadius(shape: XComposeBridge.Shape, height: Float, density: Float): Float {
        val half = height * .5f
        val native = shape.radius
        // A percentage capsule resolved after expansion is not a fixed corner.
        return if (native > 0f && native < half - .5f) native else min(28f * density, half)
    }
    fun prepareContour(frame: XComposeBridge.Frame,shape: XComposeBridge.Shape, continuous: Boolean = false): Path {
        val density=anchor.resources.displayMetrics.density
        val radius=if (continuous) min(28f*density, frame.height*.5f) else replyRadius(shape,frame.height,density)
        if(contourSize!=frame.size || contourRadius!=radius || contourDensity!=density || continuous!=(glassShape!=null)) {
            if (continuous) {
                val metrics = androidx.compose.ui.unit.Density(density)
                val surface = com.kyant.capsule.ContinuousRoundedRectangle(with(metrics) { radius.toDp() })
                val outline = surface.createOutline(androidx.compose.ui.geometry.Size(frame.width, frame.height),
                    androidx.compose.ui.unit.LayoutDirection.Ltr, metrics)
                contour.set(androidx.compose.ui.graphics.Path().apply { addOutline(outline) }.asAndroidPath())
                glassShape = surface
                hairline.resize(frame.width,frame.height,radius,density)
            } else {
                glassShape = null
                contour.setBottomBarSquircle(RectF(0f,0f,frame.width,frame.height),radius,-1f)
            }
            contourSize=frame.size;contourRadius=radius;contourDensity=density
            contourKey="${frame.width}/${frame.height}/$radius"
            effectKey=""
        }
        return contour
    }
    fun setExteriorVisible(visible: Boolean) {
        exteriorVisible=visible
        if(!visible) halo.hide()
    }
    fun syncExterior(): Boolean = if(exteriorVisible) halo.syncPosition() else true
    fun hideExterior() = halo.hide()

    fun draw(canvas: Canvas,node: Any,coordinate: Any,frame: XComposeBridge.Frame,shape: XComposeBridge.Shape): Boolean {
        val cfg=XReplyComposerGlass.snapshot(anchor.context)
        val useGlasmio = cfg.enabled && cfg.glassmioEnabled && cfg.liquidGlassEnabled && !cfg.solidBarEnabled && cfg.backdropCapture
        if (usingGlass != useGlasmio) {
            usingGlass = useGlasmio
            effectKey=""
            if (useGlasmio) {
                halo.hide()
                PostureGlass.track(anchor,false)
            } else {
                output.discardDisplayList()
                glasmio.release()
            }
        }
        if (!cfg.enabled) { halo.hide();return false }
        val density=anchor.resources.displayMetrics.density
        val w=frame.width;val h=frame.height
        val radius=replyRadius(shape,h,density)
        val lens=if(useGlasmio) null else shader
        prepareContour(frame,shape,useGlasmio)
        val next=contourKey
        val dark=anchor.resources.configuration.uiMode and 0x30==0x20
        val base=if(dark) Color.rgb(32,32,34) else Color.WHITE
        if (cfg.solidBarEnabled) {
            close()
            materialMode="solid"
            io.github.offlineglass.rendering.FlatGlassSurface.draw(canvas, contour, paint,
                base, dark, density, cfg.outlineEnabled)
            return true
        }
        if (!cfg.backdropCapture) { halo.hide();return false }
        val blur=cfg.blurRadius*density
        // Follow measured native height continuously, including IME/line-count animations.
        // No dependency on private expanded-state fields or version-specific class names.
        val expansion=((h/density-64f)/64f).coerceIn(0f,1f)
        val blend=expansion*expansion*(3f-2f*expansion)
        val lensHeight=(LENS_HEIGHT_DP+(EXPANDED_LENS_HEIGHT_DP-LENS_HEIGHT_DP)*blend)*density
        val lensAmount=(LENS_AMOUNT_DP+(EXPANDED_LENS_AMOUNT_DP-LENS_AMOUNT_DP)*blend)*density
        val pad=if (useGlasmio) 0 else ceil(NativeBackdropBlur.padding(blur,lensAmount * cfg.refractionPaddingScale)).toInt()
        val width=ceil(w+pad*2).toInt();val height=ceil(h+pad*2).toInt()
        // Publish complete recordings atomically. A temporary native source
        // gap must not erase the last valid material or reveal native styling.
        sceneIssue=""
        val inputs=runCatching { source.resolve(node,coordinate,sampleInputs) }.getOrElse {
            sceneIssue="${it.javaClass.simpleName}: ${it.message}"
            null
        }
        val reuse=inputs!=null && sample.hasDisplayList() && sampleInputs==inputs &&
            sampleWidth==w && sampleHeight==h && samplePadding==pad.toFloat()
        val recorded=inputs!=null && !reuse && runCatching {
            staging.setPosition(0,0,width,height)
            val recording=staging.beginRecording(width,height)
            try { source.draw(recording,inputs,pad.toFloat()) } finally { staging.endRecording() }
        }.onFailure { sceneIssue="${it.javaClass.simpleName}: ${it.message}" }.isSuccess
        val valid=reuse || recorded
        if(valid) {
            if(recorded) {
                val previous=sample;sample=staging;staging=previous
                sampleWidth=w;sampleHeight=h;samplePadding=pad.toFloat();sampleInputs=inputs
                sceneRecords++
            }
            liveFrames++
        } else if(sample.hasDisplayList()) retainedFrames++ else waitingFrames++
        sceneStatus=if(valid) "live" else if(sample.hasDisplayList()) "retained" else "awaiting scene"
        if (useGlasmio) {
            if (sampleEffect != null || recorded) {
                sample.setRenderEffect(null)
                sampleEffect = null
            }
            output.setPosition(0,0,width,height)
            val recording=output.beginRecording()
            val embedded=try {
                glasmio.draw(anchor,recording,cfg,dark,sample,-samplePadding,-samplePadding,
                    width,height,signature=sceneRecords,contour=glassShape)
            } finally { output.endRecording() }
            if (embedded) {
                outputDark=dark
                canvas.drawRenderNode(output)
                materialMode=hairline.draw(canvas,contour,dark)
                return true
            }
            output.discardDisplayList()
        }
        val key="$next/$blur/$pad/$lensHeight/$lensAmount/${cfg.liquidGlassEnabled}/${cfg.postureEffectsEnabled}:${cfg.refractionStrength}"
        if(effectKey!=key || cfg.postureEffectsEnabled) {
            if(effectKey!=key) lens?.let { ContinuousControlOptics.bind(it,contour,radius) }
            effectKey=key
            val optical=if(cfg.liquidGlassEnabled) lens?.let {
                it.setFloatUniform("size",w,h)
                it.setFloatUniform("offset",-pad.toFloat(),-pad.toFloat())
                it.setFloatUniform("cornerRadii",radius,radius,radius,radius)
                it.setFloatUniform("detachedGeometry",0f,0f,0f)
                it.setFloatUniform("safeSampleBounds",.5f,.5f,width-.5f,height-.5f)
                it.setFloatUniform("refractionHeight",min(h/3f,lensHeight))
                it.setFloatUniform("refractionAmount",-lensAmount * cfg.refractionScale)
                it.setFloatUniform("depthEffect",0f)
                it.setFloatUniformExact("unifiedDropletPilot",0f)
                it.setFloatUniformExact("directionalRimPilot",0f)
                it.setFloatUniformExact("monotoneFlowPilot",0f)
                PostureGlass.sync(it,anchor,cfg.postureEffectsEnabled,cfg.liquidViscosity,cfg.flowHorizontalStrength,cfg.flowVerticalStrength)
                RenderEffect.createRuntimeShaderEffect(it,"content")
            } else null
            val gaussian=if(blur>0) NativeBackdropBlur.effect(blur,1.25f) else null
            currentEffect=if(optical!=null && gaussian!=null) RenderEffect.createChainEffect(optical,gaussian) else optical?:gaussian
        }
        if(sample.hasDisplayList() && (recorded || sampleEffect!==currentEffect)) {
            sample.setRenderEffect(currentEffect)
            sampleEffect=currentEffect
        }
        if(exteriorVisible && !useGlasmio) halo.update(coordinate,contour,w,h,density,dark,next)
        paint.color=base
        // The complete native pass is clipped to this same contour upstream.
        // No rectangular refill may reintroduce the old native boundary.
        canvas.drawPath(contour,paint)
        val save=canvas.save()
        try {
            canvas.clipPath(contour)
            if(sample.hasDisplayList() && sampleWidth>0 && sampleHeight>0) {
                // Retained optics remain in their recorded coordinate system;
                // only the temporary scene is fitted to the current native size.
                canvas.scale(w/sampleWidth,h/sampleHeight)
                canvas.translate(-samplePadding,-samplePadding)
                canvas.drawRenderNode(sample)
            }
        } finally { canvas.restoreToCount(save) }
        paint.color=(base and 0x00ffffff) or (((if(dark) cfg.darkAlpha else cfg.lightAlpha)*255).toInt().coerceIn(0,255) shl 24)
        canvas.drawPath(contour,paint)
        if(cfg.outlineEnabled) {
            paint.style=Paint.Style.STROKE;paint.strokeWidth=density
            paint.color=if(dark) 0x55ffffff else 0x77ffffff
            highlight?.takeIf { cfg.liquidGlassEnabled }?.let {
                var gx=if(cfg.postureEffectsEnabled) BloomTiltTracker.gravityX else 0f
                var gy=if(cfg.postureEffectsEnabled) BloomTiltTracker.gravityY else 0f
                when(anchor.display?.rotation) {
                    android.view.Surface.ROTATION_90 -> { val x=gx;gx=-gy;gy=x }
                    android.view.Surface.ROTATION_180 -> { gx=-gx;gy=-gy }
                    android.view.Surface.ROTATION_270 -> { val x=gx;gx=gy;gy=-x }
                }
                val length=kotlin.math.sqrt(gx*gx+gy*gy)
                if(length>.1f) { gx/=length;gy/=length } else { gx=0f;gy=-1f }

                it.setFloatUniform("halfView",w/2f,h/2f)
                it.setFloatUniform("highlightAlpha", .50f * cfg.darkBarHighlightStrength)
                it.setColorUniform("strokeColor",Color.WHITE)
                it.setFloatUniform("strokeAlphaMul",0f)
                it.setFloatUniform("lightDir1",gx,gy,-.05f)
                it.setColorUniform("lightColor1",Color.WHITE)
                it.setFloatUniform("lightIntensity1",1f)
                it.setFloatUniform("lightDir2",0f,.19611613f,-.9805807f)
                it.setColorUniform("lightColor2",Color.WHITE)
                it.setFloatUniform("lightIntensity2",.4f)
                paint.alpha=255;paint.shader=it;paint.blendMode=BlendMode.SCREEN
            }
            val rim=canvas.save()
            canvas.clipPath(contour)
            val edgeShader = highlight
            if (cfg.liquidGlassEnabled && !cfg.solidBarEnabled && edgeShader != null)
                io.github.offlineglass.rendering.GlassEdgeHighlight.draw(canvas, contour, paint, edgeShader, density, dark, cfg.darkBarHighlightStrength > 0f)
            else canvas.drawPath(contour,paint)
            canvas.restoreToCount(rim)
            paint.shader=null;paint.blendMode=BlendMode.SRC_OVER;paint.style=Paint.Style.FILL
        }
        materialMode=if(dark) "continuous-contour glow" else "continuous-contour shadow"
        if(cfg.liquidGlassEnabled && lens==null) sceneIssue="shader unavailable: ${shaderFailure.take(160)}"
        return true
    }
    fun close() {
        usingGlass=false
        output.discardDisplayList()
        glasmio.release()
        halo.close();sample.discardDisplayList();staging.discardDisplayList()
        sampleWidth=0f;sampleHeight=0f;samplePadding=0f;sampleInputs=null;sampleEffect=null;effectKey=""
        PostureGlass.track(anchor,false)
    }
}

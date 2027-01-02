package io.github.offlineglass.hook.adapters.x

import android.app.Activity
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.config.GlassConfig
import io.github.libxposed.api.XposedInterface
import io.github.offlineglass.rendering.LiquidMotion
import io.github.offlineglass.rendering.PostureGlass
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/** X reply composer only. Preserve the native editor, gestures and dynamic layout. */
internal object XReplyComposerGlass {
    private var nextSyncAt = 0L

    // Compose may draw the mask, native border and optical material separately.
    // Keep each pass current without reserving a sync request on each draw.
    fun snapshot(context: android.content.Context): GlassConfig {
        val now = SystemClock.uptimeMillis()
        if (now < nextSyncAt) HookConfigReader.cachedSnapshot(XAdapter.PACKAGE_NAME)?.let { return it }
        nextSyncAt = now + 5_000L
        return HookConfigReader.read(context, XAdapter.PACKAGE_NAME)
    }

    private const val TAG="OfflineGlassXReply"
    private var bridge: XComposeBridge?=null
    private var activityRef: WeakReference<Activity>?=null
    private var active=false
    private val controllers=WeakHashMap<View,Controller>()
    private val nodes=WeakHashMap<Any,Controller>()
    private data class Observed(val coordinate: WeakReference<Any>,val width: Float,val height: Float)
    private val observed=WeakHashMap<Any,Observed>()
    private val boundCoordinates=WeakHashMap<Any,WeakReference<Any>>()
    private var lastError=0L

    fun install(bindings: XBindingResolver.Bindings) {
        val binding=XComposeBridge(bindings)
        XReplyPageSource(binding) // Validate all source contracts before installing any hooks.
        bridge=binding
        val surface=requireNotNull(bindings.methods["replySurface"]) { "reply surface semantic scope missing" }
        val stateType=surface.parameterTypes.single { it.name.startsWith("dev.chrisbanes.haze.") }
        val stateIndex=surface.parameterTypes.indices.single { surface.parameterTypes[it]==stateType }
        hook(surface,object: XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val state=p.args[stateIndex] ?: return
                binding.rememberReplyState(state)
                // The first native recording can precede the accessibility tree.
                active=true
            }
            override fun afterHookedMethod(p: MethodHookParam) { if(nodes.isEmpty()) schedule() }
        })
        data class Pass(val hook: XC_MethodHook.MethodHookParam,val scope: Any,val frame: XComposeBridge.Frame,
                        val coordinate: Any,var controller: Controller?=null,var shape: XComposeBridge.Shape?=null,
                        var painted: Boolean=false,var outerClip: Int=-1) {
            val node: Any get() = hook.thisObject
        }
        val passes=ThreadLocal.withInitial { ArrayDeque<Pass>() }
        hook(binding.drawMethod,object: XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                if(!active) return
                val scope=p.args.firstOrNull() ?: return
                runCatching {
                    if(!binding.ownsReply(p.thisObject)) return
                    val frame=binding.frame(scope) ?: return
                    if(!frame.canvas.isHardwareAccelerated) return
                    val coordinate=binding.coordinator(p.thisObject) ?: return
                    val pass=Pass(p,scope,frame,coordinate)
                    passes.get()?.addLast(pass)
                    val controller=resolveOwner(binding,p.thisObject,coordinate,frame)
                    if(controller==null) { if(controllers.isEmpty()) schedule();return }
                    if(!controller.windowReady) return
                    val config=snapshot(controller.anchor.context)
                    if(!config.enabled || (!config.backdropCapture && !config.solidBarEnabled)) return
                    pass.controller=controller
                    // Keep the old exterior stroke out of the clipped native
                    // recording. The inset rim and foreground share this clip.
                    val continuous=config.glassmioEnabled && config.liquidGlassEnabled && !config.solidBarEnabled
                    val shape=if(continuous) binding.defaultShape else binding.shape(p.thisObject,scope,frame)
                    pass.shape=shape
                    val contour=controller.material.prepareContour(frame,shape,continuous)
                    pass.outerClip=frame.canvas.save()
                    frame.canvas.clipPath(contour)
                }.onFailure(::failure)
            }
            override fun afterHookedMethod(p: MethodHookParam) {
                val stack=passes.get() ?: return
                if(stack.lastOrNull()?.hook===p) {
                    val pass=stack.removeLast()
                    if(pass.outerClip>=0) pass.frame.canvas.restoreToCount(pass.outerClip)
                }
            }
        })
        // Material is inserted immediately before native foreground content.
        // The original Haze draw and its try/finally lifecycle always run normally.
        fun paint(pass: Pass): Int {
            val node=pass.node
            if(!binding.isDrawing(pass.scope,node)) return -1
            val frame=binding.frame(pass.scope) ?: return -1
            // A renderer may record its foreground into a different layer.
            if(frame.canvas!==pass.frame.canvas || !frame.canvas.isHardwareAccelerated) return -1
            val coordinate=binding.coordinator(node) ?: return -1
            val sameGeometry=coordinate===pass.coordinate && frame.size==pass.frame.size
            val controller=if(sameGeometry) pass.controller ?: return -1 else {
                if(!binding.ownsReply(node)) return -1
                resolveOwner(binding,node,coordinate,frame) ?: return -1
            }
            if(!controller.windowReady) return -1
            val shape=(if(sameGeometry) pass.shape else null) ?: binding.shape(node,pass.scope,frame)
            pass.painted=true
            if(!controller.render(node,coordinate,frame,shape) || (sameGeometry && pass.outerClip>=0)) return -1
            val save=frame.canvas.save()
            try { frame.canvas.clipPath(controller.material.contour) }
            catch(error: Throwable) { frame.canvas.restoreToCount(save);throw error }
            return save
        }
        // drawContent runs for the entire Compose tree. Unrelated draws need
        // neither a compatibility callback object nor a per-call clip map.
        XposedBridge.framework().hook(binding.contentMethod)
            .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH).intercept { chain ->
                if(!active) return@intercept chain.proceed()
                val pass=passes.get()?.lastOrNull() ?: return@intercept chain.proceed()
                if(pass.painted || pass.scope!==chain.thisObject) return@intercept chain.proceed()
                val clip=try { paint(pass) } catch(error: Throwable) { failure(error);-1 }
                try { chain.proceed() } finally {
                    if(clip>=0) pass.frame.canvas.restoreToCount(clip)
                }
            }
    }
    fun onHostDestroyed(activity: Activity) {
        if(activity!==activityRef?.get()) return
        controllers.values.toList().forEach { it.close() }
        controllers.clear();nodes.clear();boundCoordinates.clear();observed.clear()
        bridge?.resetScene();activityRef=null;active=false
    }
    fun onHostReady(activity: Activity) {
        if(bridge==null || activity.packageName!=XAdapter.PACKAGE_NAME || activity.isDestroyed) return
        activityRef=WeakReference(activity)
        // Do not wait for another lifecycle callback when hooks were installed
        // after resume. The visible editor semantics establish the reply scope.
        XPageSemantics.request(activity.window.decorView)
    }
    fun onDetailChanged(enabled: Boolean) {
        // Decompose hints can arrive out of order during expansion/navigation.
        // Visible semantic ownership and native coordinate lifetime are decisive.
        active=enabled || controllers.values.any { it.target!=null }
        schedule()
    }
    private fun schedule() { activityRef?.get()?.window?.decorView?.let(XPageSemantics::request) }
    private fun resolveOwner(binding: XComposeBridge,node: Any,coordinate: Any,frame: XComposeBridge.Frame): Controller? {
        val previous=observed[node]
        if(previous==null || previous.coordinate.get()!==coordinate || previous.width!=frame.width || previous.height!=frame.height)
            observed[node]=Observed(WeakReference(coordinate),frame.width,frame.height)
        // The caller has already checked native Haze ownership on this draw.
        nodes[node]?.let { current ->
            if(current.anchor.isAttachedToWindow && current.anchor.isShown &&
                boundCoordinates[node]?.get()===coordinate) return current
            nodes.remove(node);boundCoordinates.remove(node)
        }
        val rect=binding.bounds(coordinate) ?: return null
        val controller=controllers.values.singleOrNull {
            it.anchor.isAttachedToWindow && it.anchor.isShown && it.matches(coordinate,rect,frame.width,frame.height)
        } ?: return null
        for((candidate,seen) in observed) {
            if(candidate===node || !binding.ownsReply(candidate)) continue
            val position=seen.coordinate.get() ?: continue
            val bounds=binding.bounds(position) ?: continue
            if(controller.matches(position,bounds,seen.width,seen.height)) {
                if(nodes.remove(candidate)!=null) boundCoordinates.remove(candidate)
                return null
            }
        }
        nodes[node]=controller;boundCoordinates[node]=WeakReference(coordinate)
        return controller
    }
    fun onSemantics(anchor: View,target: RectF?) {
        val binding=bridge ?: return
        if(target==null) { controllers[anchor]?.acceptTarget(null);return }
        active=true
        controllers.getOrPut(anchor) { Controller(anchor,binding) }.acceptTarget(target)
    }
    private fun failure(error: Throwable) {
        val now=SystemClock.uptimeMillis()
        if(now-lastError<2000) return
        lastError=now
        android.util.Log.w(TAG,"Native composer retained",error)
        val context=activityRef?.get() ?: return
        XBottomBarHooks.writePageReport(context, "liquidtab-x-reply.txt", error.stackTraceToString().take(6000))
    }
    private fun hook(method: java.lang.reflect.Method,callback: XC_MethodHook) {
        XposedBridge::class.java.getMethod("hookMethod",java.lang.reflect.Member::class.java,XC_MethodHook::class.java)
            .invoke(null,method,callback)
    }
    private class Controller(val anchor: View,private val bridge: XComposeBridge) {
        val source=XReplyPageSource(bridge)
        val material=XReplyMaterial(anchor,source,bridge)
        var target: RectF?=null
        private var lastReport=""
        private var lastReportAt=0L
        private var lastPose=Long.MIN_VALUE
        private var moving=false
        private var lastConfig: GlassConfig?=null
        private var renderOutcome="awaiting native draw"
        private var observer: ViewTreeObserver?=null
        private var missingSince=0L
        // A restored post can be the first frame of a cold process. Let the
        // window finish dispatching focus before mounting a nested ComposeView.
        var windowReady=false
            private set
        private val readyAfterFocus=Runnable {
            if(!windowReady && anchor.isAttachedToWindow && anchor.hasWindowFocus()) {
                windowReady=true
                if(target!=null && missingSince==0L) invalidate()
            }
        }
        private val focusListener=ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if(!windowReady) {
                anchor.removeCallbacks(readyAfterFocus)
                if(focused) anchor.post(readyAfterFocus)
            }
        }
        private val confirmMissing=Runnable {
            if(missingSince!=0L && SystemClock.uptimeMillis()-missingSince>=350L) releaseBindings()
        }
        private val preDraw=ViewTreeObserver.OnPreDrawListener {
            if(active && windowReady && target!=null && missingSince==0L) {
                val cfg=snapshot(anchor.context)
                var repaint=lastConfig!=cfg
                lastConfig=cfg
                if(cfg.enabled && cfg.glassmioEnabled && cfg.liquidGlassEnabled && !cfg.solidBarEnabled && cfg.backdropCapture) {
                    repaint=repaint || material.needsNativeDraw()
                    moving=false
                } else {
                    val enabled=cfg.enabled && cfg.postureEffectsEnabled
                    val revision=PostureGlass.revision(anchor,enabled)
                    val motion=LiquidMotion.sample(anchor,cfg.liquidViscosity,enabled)
                    repaint=repaint || !material.syncExterior() || revision!=lastPose || motion.active || moving
                    lastPose=revision;moving=motion.active
                }
                if(repaint) invalidate()
            }
            true
        }
        private val attachment=object: View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(view: View) { controllers.remove(view);close() }
            override fun onViewAttachedToWindow(view: View) = Unit
        }
        init {
            anchor.addOnAttachStateChangeListener(attachment)
            attachObserver()
            XPageSemantics.request(anchor)
        }
        private fun attachObserver() {
            val current=anchor.viewTreeObserver
            if(observer===current) return
            detachObserver();observer=current
            current.addOnWindowFocusChangeListener(focusListener)
            if(anchor.hasWindowFocus()) anchor.post(readyAfterFocus)
            current.addOnPreDrawListener(preDraw)
        }
        private fun detachObserver() {
            anchor.removeCallbacks(readyAfterFocus)
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnWindowFocusChangeListener(focusListener)
                it.removeOnPreDrawListener(preDraw)
            }
            observer=null
        }
        fun matches(coordinate: Any,rect: RectF,w: Float,h: Float): Boolean {
            val t=target ?: return false
            if(abs(rect.left-t.left)>=4f || abs(rect.top-t.top)>=4f || abs(rect.width()-t.width())>=4f) return false
            // Compare like coordinate spaces. A page transition can scale window
            // bounds, and the IME can clip the accessibility rectangle.
            val (localWidth,localHeight)=runCatching { bridge.size(coordinate) }.getOrNull() ?: return false
            if(abs(w-localWidth)>=4f || abs(h-localHeight)>=4f) return false
            return abs(rect.height()-t.height())<4f ||
                (rect.bottom>=t.bottom && t.height()>=rect.height()*.5f)
        }
        fun render(node: Any,coordinate: Any,frame: XComposeBridge.Frame,shape: XComposeBridge.Shape): Boolean {
            val rendered=material.draw(frame.canvas,node,coordinate,frame,shape)
            val firstRender=rendered && !renderOutcome.startsWith("rendered=true")
            if(!firstRender && SystemClock.uptimeMillis()-lastReportAt<2000L) return rendered
            renderOutcome="rendered=$rendered; ${material.diagnostic}"
            report("target=$target; $renderOutcome; nativeBordersRemoved=${XReplyNativeBorder.removed}; footerMasksRemoved=${XReplyBackdropMask.removed}", firstRender)
            return rendered
        }
        fun invalidate() {
            for ((node,controller) in nodes) if(controller===this) runCatching { bridge.invalidate(node) }
        }
        fun acceptTarget(found: RectF?) {
            // The native binding may survive a semantic rebuild, but a root-overlay
            // decoration must never survive the visible editor that owns it.
            material.setExteriorVisible(found!=null)
            if(found==null) {
                if(missingSince==0L) {
                    missingSince=SystemClock.uptimeMillis()
                    anchor.postDelayed(confirmMissing,350L)
                }
                return
            }
            val changed=target!=found || missingSince!=0L
            if(!changed && nodes.containsValue(this)) return
            missingSince=0L;anchor.removeCallbacks(confirmMissing)
            target=found
            // Reject duplicate native draw owners instead of selecting by order.
            val candidates=observed.entries.toList().mapNotNull { (node,seen) ->
                if(!bridge.ownsReply(node)) return@mapNotNull null
                val coordinate=seen.coordinate.get() ?: return@mapNotNull null
                val bounds=bridge.bounds(coordinate) ?: return@mapNotNull null
                if(matches(coordinate,bounds,seen.width,seen.height)) node to coordinate else null
            }
            if(candidates.size==1) {
                val (node,coordinate)=candidates.single()
                if(nodes[node]!==this || boundCoordinates[node]?.get()!==coordinate) {
                    nodes[node]=this;boundCoordinates[node]=WeakReference(coordinate)
                    anchor.post { invalidate();anchor.invalidate() }
                }
            } else if(candidates.size>1) {
                candidates.forEach { (node,_) ->
                    if(nodes.remove(node)!=null) runCatching { bridge.invalidate(node) }
                    boundCoordinates.remove(node)
                }
            }
            if(changed) invalidate()
            if(SystemClock.uptimeMillis()-lastReportAt<2000L) return
            val evidence=if(candidates.isEmpty()) observed.entries.take(6).joinToString { (node,seen) ->
                "${seen.width.toInt()}x${seen.height.toInt()}/${seen.coordinate.get()?.let(bridge::bounds)}/owned=${bridge.ownsReply(node)}"
            } else ""
            report("semantics target=$found; nativeCandidates=${candidates.size}; bound=${nodes.values.count { it===this }}; $renderOutcome; observed=[$evidence]; source=${source.diagnostic}")
        }
        private fun report(text: String, immediate: Boolean=false) {
            val now=SystemClock.uptimeMillis()
            if(text==lastReport || (!immediate && now-lastReportAt<2000L)) return
            lastReportAt=now
            lastReport=text
            XBottomBarHooks.writePageReport(anchor.context, "liquidtab-x-reply.txt", text)
        }
        fun clear() {
            anchor.removeCallbacks(confirmMissing);missingSince=0L
            releaseBindings()
            source.clear()
        }
        private fun releaseBindings() {
            val mine=nodes.entries.filter { it.value===this }.map { it.key }
            mine.forEach { runCatching { bridge.invalidate(it) };nodes.remove(it);boundCoordinates.remove(it);observed.remove(it) }
            target=null;renderOutcome="no visible reply editor";material.close()
            if(controllers.values.none { it.target!=null }) {
                active=false
                observed.clear()
                bridge.resetScene()
            }
        }
        fun close() {
            anchor.removeOnAttachStateChangeListener(attachment)

            clear()
            detachObserver()
        }
    }
}


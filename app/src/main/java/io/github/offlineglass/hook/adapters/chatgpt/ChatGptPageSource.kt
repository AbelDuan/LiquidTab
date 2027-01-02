package io.github.offlineglass.hook.adapters.chatgpt

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.SystemClock
import android.view.View
import io.github.offlineglass.hook.adapters.RetainedNavigationBackdrop
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Captures one disjoint branch during normal native traversal, never a root replay. */
internal object ChatGptPageSource {
    private val b get()=ChatGptBindings
    private class Source(layout:Any,parent:Any,anchor:View){
        val layout=WeakReference(layout);val parent=WeakReference(parent);val view=WeakReference(anchor)
        val node=RenderNode("ChatGPT-disjoint-page").apply {setClipToBounds(false)}
        val toScreen=Matrix()
        val backdrop = RetainedNavigationBackdrop(node, toScreen)
        val matrixValues=FloatArray(9);var recording=false;var ready=false;var dirty=true;var pending=false
        var requestedAt = SystemClock.uptimeMillis()
        var revision = 0L
        var publishNext = true
        var notifyPosted = false
        var checkedAt = 0L
        var wrapper: Any? = null
    }
    private data class Frame(val source:Source,val original:Any,val canvas:Canvas)
    private val sources=WeakHashMap<Any,Source>()
    private val owners=WeakHashMap<Any,WeakReference<View>>()
    private val consumers=WeakHashMap<Any,Source>()
    private val navigationDecor = WeakHashMap<Any, List<Any>>()
    private val settling = WeakHashMap<Any, Runnable>()
    private data class Content(val scroll: List<Int>, val text: List<Int>)
    private val content = WeakHashMap<View, Content>()
    private class Miss(val owners: Set<Int>, val attempts: Int, val until: Long)
    private val misses = WeakHashMap<View, Miss>()
    private fun backingOff(anchor: View) = (misses[anchor]?.until ?: 0L) > SystemClock.uptimeMillis()
    private var actualSearches = 0L

    fun observeContent(view: View, scroll: List<Int>, text: List<Int>) {
        val next = Content(scroll, text)
        if (content.put(view, next) != next) misses.remove(view)
    }
    private fun layoutFor(key: Any): Any? = if (navigationDecor.containsKey(key)) key else b.layout(key)
    private fun isPlaced(key: Any): Boolean = if (navigationDecor.containsKey(key)) b.placed(key) else b.attached(key)

    fun bindNavigation(row: Any, anchor: View, decor: List<Any>) {
        val same = navigationDecor[row] == decor && owners[row]?.get() === anchor
        if (same && consumers[row] == null && backingOff(anchor)) return
        navigationDecor[row] = decor
        owners[row] = WeakReference(anchor)
        bindAll(emptySet(), anchor)
        if (!same) settle(row, anchor)
    }

    fun navigationBackdrop(row: Any): RetainedNavigationBackdrop? {
        val source = consumers[row] ?: return null
        val view = owners[row]?.get() ?: return null
        if (source.view.get() !== view || !ready(source)) return null
        // Tabs without an editor have no Controller to check layout ownership.
        // Keep reflection out of the hot path when the host samples every frame.
        val now = SystemClock.uptimeMillis()
        if (now - source.checkedAt >= 200L) {
            if (!usable(source, view)) return null
            source.checkedAt = now
        }
        return source.backdrop
    }

    fun onPageChanged(row: Any, anchor: View) {
        if (!navigationDecor.containsKey(row)) return
        misses.remove(anchor)
        owners[row] = WeakReference(anchor)
        bindAll(emptySet(), anchor)
        consumers[row]?.let { it.publishNext = true; request(it) }
        settle(row, anchor)
    }

    private fun settle(row: Any, anchor: View, attempt: Int = 0) {
        // The fast tab scan intentionally skips most of the content tree. Refresh
        // its evidence after the page settles, including on a replaced row.
        settling.remove(row)?.let { anchor.removeCallbacks(it) }
        val task = Runnable {
            settling.remove(row)
            if (anchor.isAttachedToWindow && anchor.isShown && navigationDecor.containsKey(row) &&
                b.placed(row) && b.read("layout.owner", row) === anchor) {
                val activity = ChatGptWindows.activity(anchor.context) ?: return@Runnable
                if (activity.isFinishing || activity.isDestroyed) return@Runnable
                ChatGptComposerGlass.scan(activity)
                if (!navigationDecor.containsKey(row) || !b.placed(row) || owners[row]?.get() !== anchor)
                    return@Runnable
                resolveBindings(emptySet(), anchor, rescan = true)
                if (consumers[row] == null && attempt < 2 && settling[row] == null)
                    settle(row, anchor, attempt + 1)
            }
        }
        if (anchor.postDelayed(task, 360L shl attempt)) settling[row] = task
    }
    private class Sampling {
        var source:Source?=null;var revision=0L
        var sourceRevision = 0L
        var waiting = false
        val consumer=Matrix();val inverse=Matrix();val transform=Matrix()
        val values=FloatArray(9);val previous=FloatArray(9){Float.NaN}
        var translatedSource: RenderNode? = null
    }
    private val transforms=WeakHashMap<Any,Sampling>()
    private var samplingRevision=0L
    private val frames=WeakHashMap<XC_MethodHook.MethodHookParam,Frame>()
    private data class NavigationFrame(val original: Any, val draw: ChatGptBottomBar.NativeDraw)
    private val navigationFrames = WeakHashMap<XC_MethodHook.MethodHookParam, NavigationFrame>()
    private var passes=0
    private fun parentCoordinate(source:Source):Any?=source.parent.get()?.let(b::inner)
    private fun retire(source: Source) {
        source.layout.get()?.let { if (sources[it] === source) sources.remove(it) }
        source.ready = false
        // The native parent's current display list may still reference this
        // node. Let it replay until the parent replaces that list.
        if (source.view.get()?.isAttachedToWindow == true && b.placed(source.parent.get()))
            parentCoordinate(source)?.let { b.call("coordinate.invalidate", it) }
    }

    private fun request(source:Source){
        source.dirty=true
        if(source.pending)return
        val view=source.view.get()?:return
        if (!view.isAttachedToWindow) return
        source.pending = view.post {
            source.pending=false
            if(!view.isAttachedToWindow || consumers.values.none {it===source})return@post
            val parent = source.parent.get() ?: return@post
            if (!b.placed(parent) || b.read("layout.owner", parent) !== view) return@post
            parentCoordinate(source)?.let {b.call("coordinate.invalidate",it)}
            view.invalidate()
        }
    }

    private fun publish(source: Source) {
        // Live RenderNode children already propagate normal redraws. Wake the
        // cached Compose layers only on a new scene or a missed recording.
        source.publishNext = false
        source.revision++
        if (source.notifyPosted) return
        val view = source.view.get() ?: return
        source.notifyPosted = view.post {
            source.notifyPosted = false
            if (view.isAttachedToWindow && ready(source))
                invalidateConsumers(consumers.filterValues { it === source }.keys)
        }
    }
    fun installResolved(){
        val wrapper=b.type("canvas.type").getDeclaredConstructor().apply {isAccessible=true}
        val canvasField=b.field("canvas.native")
        val coordinateLayout=b.field("coordinate.layout")
        XposedBridge.hookMethod(b.method("coordinate.invalidate"),object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                if(sources.isEmpty())return
                sources[coordinateLayout.get(param.thisObject)]?.let {if(!it.dirty)request(it)}
            }
        })
        XposedBridge.hookMethod(b.method("layout.draw"),object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                if (ChatGptBottomBar.suppressesChrome(param.thisObject)) {
                    param.result = null
                    return
                }
                if (ChatGptBottomBar.capturesNativeLayout(param.thisObject)) {
                    val original = param.args[0]
                    val canvas = canvasField.get(original) as? Canvas ?: return
                    if (!canvas.isHardwareAccelerated) return
                    val replacement = runCatching { wrapper.newInstance() }.getOrNull()
                    val draw = if (replacement != null) runCatching {
                        ChatGptBottomBar.beginNativeDraw(param.thisObject, canvas)
                    }.getOrNull() else null
                    if (draw == null) {
                        if (ChatGptBottomBar.ownsNativeRowDrawing(param.thisObject)) param.result = null
                        return
                    }
                    try {
                        canvasField.set(replacement, draw.scope)
                        navigationFrames[param] = NavigationFrame(original, draw)
                        param.args[0] = replacement
                    } catch (error: Exception) {
                        draw.close(false)
                        if (ChatGptBottomBar.ownsNativeRowDrawing(param.thisObject)) param.result = null
                        else throw error
                    }
                    return
                }
                val source=sources[param.thisObject]?:return
                if(source.recording)return
                runCatching {
                    val view=source.view.get()?:return
                    val canvas=canvasField.get(param.args[0]) as Canvas
                    if(!canvas.isHardwareAccelerated)return
                    val coordinate=parentCoordinate(source)?:return
                    ChatGptComposeBackground.coordinateMatrix(coordinate,output=source.toScreen,values=source.matrixValues)
                    val packedSize = b.call("coordinate.size", coordinate) as Long
                    val width = maxOf(view.width, (packedSize ushr 32).toInt(), 1)
                    val height = maxOf(view.height, packedSize.toInt(), 1)
                    val replacement = source.wrapper ?: wrapper.newInstance().also { source.wrapper = it }
                    if (!source.node.hasDisplayList()) source.ready = false
                    if (source.node.width != width || source.node.height != height) source.publishNext = true
                    // A parent can redraw this branch without invalidating its own
                    // coordinator. Substitute the recording on every actual draw
                    // of the selected branch so the page and glass share its list.
                    source.node.setPosition(0, 0, width, height)
                    val recording=source.node.beginRecording(width,height)
                    try {
                        canvasField.set(replacement, recording)
                    } catch (error: Exception) {
                        source.node.endRecording()
                        source.ready = false
                        throw error
                    }
                    source.dirty=false;source.recording=true
                    frames[param]=Frame(source,param.args[0],canvas);param.args[0]=replacement
                }.onFailure {error->source.dirty=true;source.view.get()?.let {ChatGptDiagnostics.report(it.context,"pageSourceFailure",error.toString())}}
            }
            override fun afterHookedMethod(param:MethodHookParam){
                navigationFrames.remove(param)?.let {
                    param.args[0] = it.original
                    it.draw.close(!param.hasThrowable())
                    return
                }
                val frame=frames.remove(param)
                if(frame!=null){
                    param.args[0]=frame.original
                    try{
                        frame.source.node.endRecording()
                        if (param.hasThrowable()) {
                            frame.source.ready = false
                            return
                        }
                        frame.canvas.drawRenderNode(frame.source.node)
                        val source = frame.source
                        if (!source.ready || source.publishNext) {
                            source.ready = true
                            publish(source)
                        }
                    }finally{frame.source.recording=false}
                }
                param.args.firstOrNull()?.let {ChatGptControlShadow.drawForLayout(param.thisObject,it)}
            }
        })
    }
    private fun usable(source: Source, anchor: View): Boolean {
        val owner = source.view.get() ?: return false
        if (!owner.isAttachedToWindow || !owner.isShown || !anchor.isAttachedToWindow) return false
        val decor = ChatGptWindows.activity(anchor.context)?.window?.decorView ?: return false
        if (owner.rootView !== decor) return false
        if (owner !== anchor && (anchor.rootView === decor || !ChatGptWindows.sameActivity(owner, anchor))) return false
        val layout = source.layout.get() ?: return false
        val parent = source.parent.get() ?: return false
        if (!b.placed(layout) || !b.placed(parent) || b.parent(layout) !== parent ||
            b.read("layout.owner", layout) !== owner || b.read("layout.owner", parent) !== owner) return false
        // Give a dropped GPU display list the same opportunity to be re-recorded
        // as a newly mounted one, without throwing away verified ownership.
        return ready(source) || source.recording || SystemClock.uptimeMillis() - source.requestedAt < 250L
    }

    fun bindingsHealthy(nodes: Set<Any>, anchor: View): Boolean = nodes.all { node ->
        val source = consumers[node]
        owners[node]?.get() === anchor && (if (source != null) usable(source, anchor) else backingOff(anchor))
    }

    fun bindAll(nodes: Set<Any>, anchor: View): Boolean = resolveBindings(nodes, anchor, rescan = false)

    private fun resolveBindings(nodes: Set<Any>, anchor: View, rescan: Boolean): Boolean {
        val decor = ChatGptWindows.activity(anchor.context)?.window?.decorView ?: return false
        passes++
        val previous=consumers.toMap();nodes.forEach {owners[it]=WeakReference(anchor)}
        val live=owners.entries.toList().mapNotNull {(node,ref)->val view=ref.get()
            if(view==null||!view.isAttachedToWindow||!isPlaced(node)||
                layoutFor(node)?.let { b.read("layout.owner", it) } !== view){
                owners.remove(node);consumers.remove(node);transforms.remove(node);null
            }
            else if(ChatGptWindows.sameActivity(view,anchor))node to view else null
        }
        val groups = live.groupBy({ it.second }, { it.first })
        val main = linkedMapOf<View, Source>()
        for ((view, keys) in groups) {
            if (view.rootView !== decor || !view.isShown) continue
            val forbidden = keys.flatMap { listOfNotNull(layoutFor(it)) + navigationDecor[it].orEmpty() }
            val old = keys.mapNotNull { previous[it] }.distinct().singleOrNull()?.takeIf { source ->
                usable(source, view) && source.layout.get()?.let { layout ->
                    forbidden.none { b.contains(layout, it) }
                } == true
            }
            val inspect = old == null || (rescan && view === anchor) || keys.any { previous[it] !== old }
            val source = if (inspect) {
                val fingerprint = forbidden.mapTo(mutableSetOf(), System::identityHashCode)
                val miss = misses[view]?.takeIf { it.owners == fingerprint }
                val now = SystemClock.uptimeMillis()
                if (!rescan && old == null && miss != null && now < miss.until) null
                else findSource(keys, view, forbidden, old).also { resolved ->
                    if (resolved != null) misses.remove(view) else {
                        val attempts = (miss?.attempts ?: 0).coerceAtMost(5)
                        misses[view] = Miss(fingerprint, attempts + 1, now + (120L shl attempts))
                    }
                }
            } else old
            if (source != null) main[view] = source
        }
        // A popup has its own Compose tree. Never sample its own content or an
        // arbitrary same-activity view when more than one owner is present.
        val popupSource = main.values.singleOrNull() ?: main.entries.singleOrNull { (view, _) ->
            groups[view].orEmpty().any(navigationDecor::containsKey)
        }?.value
        for ((node, view) in live) {
            val source = if (view.rootView === decor) main[view] else popupSource
            if (source == null) consumers.remove(node) else consumers[node] = source
            if (previous[node] !== source) transforms.remove(node)
        }
        sources.values.toList().filter { source -> consumers.values.none { it === source } }.forEach(::retire)
        val changed=live.map {it.first}.filter {previous[it]!==consumers[it]}.toSet()
        invalidateConsumers(changed)
        ChatGptDiagnostics.report(anchor.context,"sourceLifecycle","bindingPasses=$passes; searches=$actualSearches; sources=${sources.size}; consumers=${consumers.size}")
        return changed.isNotEmpty()
    }
    private fun invalidateConsumers(keys: Set<Any>) {
        ChatGptComposeBackground.invalidate(keys.filterNot(navigationDecor::containsKey).toSet())
        keys.forEach(ChatGptDockMasks::invalidate)
        keys.filter(navigationDecor::containsKey).forEach(ChatGptBottomBar::onBackdropReady)
    }

    private fun findSource(keys: List<Any>, anchor: View, forbidden: List<Any>, old: Source?): Source? {
        actualSearches++
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val viewport = Rect(location[0], location[1], location[0] + anchor.width, location[1] + anchor.height)
        val visited = hashSetOf<Any>()
        val candidates = ArrayList<Pair<Any, Any>>()
        var bestArea = 0L
        for (key in keys) {
            var branch = layoutFor(key) ?: continue
            for (depth in 0 until 24) {
                val parent = b.parent(branch) ?: break
                if (!visited.add(parent) || !b.placed(parent) || b.read("layout.owner", parent) !== anchor) break
                val siblings = b.children(parent)
                if (siblings.size <= 96) for (sibling in siblings) {
                    if (sibling === branch || !b.placed(sibling) || b.read("layout.owner", sibling) !== anchor ||
                        forbidden.any { b.contains(sibling, it) }) continue
                    val rect = ChatGptComposeBackground.coordinateBounds(b.outer(sibling), anchor) ?: continue
                    if (rect.width() < anchor.width * .7f || !rect.intersect(viewport)) continue
                    val area = rect.width().toLong() * rect.height()
                    if (area > bestArea) {
                        bestArea = area
                        candidates.clear()
                    }
                    if (area == bestArea) candidates.add(sibling to parent)
                }
                branch = parent
            }
        }
        if (candidates.isEmpty()) return null
        val selected = candidates.singleOrNull() ?: run {
            val evidence = content[anchor]
            fun matches(ids: List<Int>): List<Pair<Any, Any>> {
                val nodes = ids.mapNotNull { b.semanticLayout(anchor, it) }.filter {
                    b.placed(it) && b.read("layout.owner", it) === anchor
                }
                return candidates.filter { (branch, _) ->
                    nodes.any { b.contains(branch, it, onLimit = false) }
                }
            }
            val scroll = matches(evidence?.scroll.orEmpty())
            val texts = matches(evidence?.text.orEmpty())
            val verified = if (texts.isNotEmpty() && scroll.isNotEmpty()) scroll.filter(texts::contains)
                else scroll.ifEmpty { texts }
            ChatGptDiagnostics.report(anchor.context, "pageOwnership",
                "branches=${candidates.size}; scroll=${scroll.size}; text=${texts.size}; verified=${verified.size}")
            verified.singleOrNull() ?: run {
                ChatGptDiagnostics.report(anchor.context, "pageSource", "ambiguous visible branches; area=$bestArea")
                return old.takeIf { prior -> candidates.any { it.first === prior?.layout?.get() } }
            }
        }
        if (selected.first === old?.layout?.get()) return old
        val source = Source(selected.first, selected.second, anchor)
        sources.put(selected.first, source)?.let(::retire)
        request(source)
        ChatGptDiagnostics.report(anchor.context,"pageSource","disjoint semantic branch; area=$bestArea; candidates=${candidates.size}")
        return source
    }
    fun unbind(consumer:Any){
        settling.remove(consumer)?.let { owners[consumer]?.get()?.removeCallbacks(it) }
        navigationDecor.remove(consumer)
        owners.remove(consumer);transforms.remove(consumer)
        val source=consumers.remove(consumer)?:return
        if (consumers.values.none { it === source }) retire(source)
    }
    fun hasBackdrop(consumer: Any): Boolean =
        consumers[consumer]?.let(::ready) == true

    private fun ready(source: Source): Boolean {
        if (!source.ready || source.recording || source.view.get()?.isAttachedToWindow != true) return false
        if (source.node.hasDisplayList()) return true
        // GPU resource eviction doesn't require replacing the native layout.
        // Request once, then let the existing binding timeout govern recovery.
        source.ready = false
        source.requestedAt = SystemClock.uptimeMillis()
        request(source)
        return false
    }

    fun sceneCurrent(consumer: Any, key: Long): Boolean {
        val state = transforms[consumer] ?: return false
        val source = consumers[consumer] ?: return false
        return state.revision == key && state.source === source && state.sourceRevision == source.revision &&
            ready(source) && state.translatedSource?.hasDisplayList() != false
    }

    fun recordingKey(consumer:Any, retainTranslation: Boolean = false):Long? {
        val source=consumers[consumer]?:return null
        val state=transforms.getOrPut(consumer){Sampling()}
        if (!ready(source)) {
            if (!state.waiting) {
                state.waiting = true
                source.publishNext = true
                if (!source.recording) request(source)
            }
            return null
        }
        val coordinate=b.read("node.coordinate",consumer)?:return null
        ChatGptComposeBackground.coordinateMatrix(coordinate,output=state.consumer,values=state.values)
        if(!state.consumer.invert(state.inverse))return null
        state.waiting = false
        state.transform.setConcat(state.inverse,source.toScreen);state.transform.getValues(state.values)
        val affine = retainTranslation && state.transform.isAffine
        val translationX = state.values[Matrix.MTRANS_X]
        val translationY = state.values[Matrix.MTRANS_Y]
        if (affine) {
            state.values[Matrix.MTRANS_X] = 0f
            state.values[Matrix.MTRANS_Y] = 0f
        }
        val previousNode = state.translatedSource
        val rebuild = state.source !== source || !state.values.contentEquals(state.previous) ||
            affine != (previousNode != null) || (previousNode != null &&
                (!previousNode.hasDisplayList() || previousNode.width != source.node.width ||
                    previousNode.height != source.node.height))
        if (rebuild) {
            if (affine) {
                val node = previousNode?.takeIf { state.source === source && it.hasDisplayList() }
                    ?: RenderNode("ChatGPT-composer-source-transform").apply { setClipToBounds(false) }
                node.setPosition(0, 0, source.node.width, source.node.height)
                val recording = node.beginRecording()
                try {
                    state.transform.setValues(state.values)
                    recording.concat(state.transform)
                    recording.drawRenderNode(source.node)
                } finally {
                    node.endRecording()
                }
                state.translatedSource = node
            } else state.translatedSource = null
            state.source = source
            state.values.copyInto(state.previous)
        }
        if (rebuild || state.sourceRevision != source.revision) {
            state.sourceRevision = source.revision
            state.revision = ++samplingRevision
        }
        state.translatedSource?.let {
            // The sampled scene follows IME translation through RenderNode
            // properties while the filtered consumer retains its display list.
            it.setTranslationX(translationX)
            it.setTranslationY(translationY)
        }
        return state.revision
    }
    // Already in consumer coordinates. Glasmio owns the destination bounds.
    fun canReplay(consumer: Any, scene: RenderNode?): Boolean {
        val state = transforms[consumer] ?: return false
        return scene != null && state.translatedSource === scene &&
            sceneCurrent(consumer, state.revision) && b.attached(consumer)
    }

    fun localScene(consumer: Any): RenderNode? = transforms[consumer]?.translatedSource

    fun draw(canvas:Canvas,consumer:Any,screen:Rect,width:Float,height:Float,pad:Int):Int {
        val source=consumers[consumer]?:return 0
        val sampling = transforms[consumer] ?: return 0
        if (!sceneCurrent(consumer, sampling.revision)) return 0
        val save = canvas.save()
        try {
            canvas.translate(pad.toFloat(), pad.toFloat())
            val translated = sampling.translatedSource
            if (translated != null) canvas.drawRenderNode(translated)
            else {
                canvas.concat(sampling.transform)
                canvas.drawRenderNode(source.node)
            }
        } finally {
            canvas.restoreToCount(save)
        }
        return 1
    }
}

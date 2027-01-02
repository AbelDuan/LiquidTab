package io.github.offlineglass.hook.adapters.systemui

import android.content.res.Configuration
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import io.github.offlineglass.config.ControlCenterLayout
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** The native editor is the main RecyclerView in EDIT mode. Keep its header,
 * tile query, available sections, click handlers, diff and save lifecycle. */
internal object SystemUiEditBridge {
    private val active = WeakHashMap<Any, Entry>()

    fun failed(session: SystemUiEditSession) {
        active.values.singleOrNull { it.session === session }?.end(refresh = true)
    }

    fun pageChanged(session: SystemUiEditSession) {
        active.values.singleOrNull { it.session === session }?.requestPage()
    }

    fun install(loader: ClassLoader, handles: MutableList<XC_MethodHook.Unhook>,
                palettes: Lazy<SystemUiPanelPalette.Palettes>) {
        val hooks = mutableListOf<XC_MethodHook.Unhook>()
        runCatching { Contract(loader, palettes).install(hooks) }.onSuccess {
            handles.addAll(hooks)
        }.onFailure { error ->
            hooks.asReversed().forEach { runCatching { it.unhook() } }
            SystemUiGlass.diagnostic("control editor contract: ${error.message}")
        }
    }

    fun configChanged() {
        if (SystemUiGlass.config?.controlsShade != true)
            active.values.toList().forEach { it.end(refresh = true) }
    }

    private data class Tiles(val keys: List<String>, val removable: Set<String>)

    private class Entry(
        val api: Contract, owner: Any, panel: Any, val marker: Any,
        val session: SystemUiEditSession, private var tiles: Tiles
    ) {
        private val owner = WeakReference(owner)
        val panel = WeakReference(panel)
        var container: FrameLayout? = null
        var filtered = false
        private var pending = false

        fun requestPage() {
            val controller = owner.get() ?: return
            val frame = container ?: return
            if (pending || filtered == session.presentingStack) return
            // A tap or a returning key can arrive during input dispatch. Coalesce
            // transitions, then use only the adapter that owns this marker.
            pending = true
            frame.context.mainExecutor.execute {
                pending = false
                if (active[controller] !== this || filtered == session.presentingStack) return@execute
                val host = container?.takeIf { it.isAttachedToWindow } ?: return@execute
                runCatching { api.refreshPage(controller, this, host) }.onFailure(api::report)
            }
        }

        fun sync(next: Tiles) {
            if (next == tiles) return
            session.tilesChanged(next.keys, next.removable)
            tiles = next
        }

        fun unbind() {
            val frame = container ?: return
            container = null
            session.unbind(frame)
        }

        fun end(refresh: Boolean = false) {
            val controller = owner.get() ?: return
            if (active[controller] !== this) return
            active.remove(controller)
            runCatching { unbind() }.onFailure { api.report(it) }
            runCatching { session.close() }.onFailure { api.report(it) }
            if (refresh) api.restoreList(controller)
        }
    }

    private class Contract(private val loader: ClassLoader, private val palettes: Lazy<SystemUiPanelPalette.Palettes>) {
        private val prefix = "miui.systemui.controlcenter.panel.main"
        private val list = loader.loadClass("$prefix.qs.QSListController")
        private val record = loader.loadClass("$prefix.qs.QSRecord")
        private val panel = loader.loadClass("$prefix.MainPanelController")
        private val mode = loader.loadClass("$prefix.MainPanelController\$Mode")
        private val style = loader.loadClass("$prefix.MainPanelController\$Style")
        private val distributor = loader.loadClass("$prefix.MainPanelContentDistributor")
        private val adapter = loader.loadClass("$prefix.recyclerview.MainPanelAdapter")
        private val holder = loader.loadClass("$prefix.recyclerview.MainPanelItemViewHolder")
        private val item = loader.loadClass("$prefix.recyclerview.MainPanelListItem")
        private val divider = loader.loadClass("$prefix.qs.QSListController\$EditModeDividerItem")
        private val dividerHolder = loader.loadClass("$prefix.qs.QSListController\$EditModeDividerHolder")
        private val bool = Boolean::class.javaPrimitiveType!!
        private val int = Int::class.javaPrimitiveType!!
        private val createDivider = divider.getConstructor(bool)
        private val hasLine = SystemUiMemberContract.unique(divider, "getHasLine", bool)
        private val span = SystemUiMemberContract.unique(divider, "getSpanSize", int)
        private val markerHolder = SystemUiMemberContract.unique(divider, "getHolder", holder)
        private val itemView = holder.getField("itemView")
        private val window = list.getMethod("getView")
        private val dispatcher = loader.loadClass("miui.systemui.controlcenter.windowview.GestureDispatcher")
        private val gestureHelper = loader.loadClass(dispatcher.name + "\$GestureHelper")
        private val panelGestures = panel.declaredFields.single { it.type === dispatcher }.apply { isAccessible = true }
        private val dispatchGesture = SystemUiMemberContract.unique(dispatcher, "dispatch", Void.TYPE,
            gestureHelper, MotionEvent::class.java)
        private val panelProvider = list.getDeclaredField("mainPanelController").apply { isAccessible = true }
        private val resolve = panelProvider.type.getMethod("get")
        private val getMode = SystemUiMemberContract.unique(panel, "getMode", mode)
        private val modeController = loader.loadClass("$prefix.MainPanelModeController")
        private val modes = SystemUiMemberContract.unique(panel, "getModeController", modeController)
        private val change = SystemUiMemberContract.unique(modeController, "changeMode", Void.TYPE, mode, int, bool)
        private val normal = requireNotNull(mode.enumConstants).single { (it as Enum<*>).name == "NORMAL" }
        private val getStyle = SystemUiMemberContract.unique(panel, "getStyle", style)
        private val top = SystemUiMemberContract.unique(panel, "scrollToTop", Void.TYPE)
        private val content = panel.declaredFields.single { it.type == distributor }.apply { isAccessible = true }
        private val getList = SystemUiMemberContract.unique(distributor, "getQsListController", list)
        private val refresh = SystemUiMemberContract.unique(distributor, "handleNotifyChanged", Void.TYPE, bool, bool)
        private val pageBinding by lazy(LazyThreadSafetyMode.NONE) {
            runCatching { PageBinding() }.onFailure(::report).getOrNull()
        }
        private inner class PageBinding {
            private val recycler = loader.loadClass("androidx.recyclerview.widget.RecyclerView")
            private val getAdapter = SystemUiMemberContract.unique(recycler, "getAdapter", adapter.superclass)
            private val owner = adapter.declaredFields.single { it.type === recycler }.apply { isAccessible = true }
            private val update = SystemUiMemberContract.unique(adapter, "notifyChanged", Void.TYPE, bool, bool)
            private val computing = SystemUiMemberContract.unique(recycler, "isComputingLayout", bool)

            fun apply(frame: FrameLayout) {
                val parent = frame.parent ?: return
                require(recycler.isInstance(parent))
                val target = getAdapter.invoke(parent)
                require(adapter.isInstance(target) && owner.get(target) === parent)
                check(computing.invoke(parent) == false)
                // Do not drain the distributor's pending tile callbacks or refresh the other column.
                update.invoke(target, false, false)
            }
        }

        fun refreshPage(controller: Any, entry: Entry, frame: FrameLayout) {
            val main = entry.panel.get() ?: return
            if (editing[controller] != true || !eligible(main, window.invoke(controller) as View)) return
            pageBinding?.apply(frame)
        }
        private val added = SystemUiMemberContract.unique(list, "getAddedTiles", List::class.java)
        private val cardLookup by lazy(LazyThreadSafetyMode.NONE) {
            runCatching {
                val cards = loader.loadClass("$prefix.qs.QSCardsController")
                val fromList = SystemUiMemberContract.unique(list, "getQsCardsController", cards)
                val bySpec = SystemUiMemberContract.unique(cards, "getTile", record, String::class.java)
                val lookup: (Any, String) -> Any? = { controller, key ->
                    val name = key.removePrefix("card:")
                    bySpec.invoke(fromList.invoke(controller), name)?.takeIf {
                        isCard.invoke(it) == true && spec.invoke(it) == name
                    }
                }
                lookup
            }.onFailure(::report).getOrNull()
        }
        private val headerHeight by lazy(LazyThreadSafetyMode.NONE) {
            runCatching {
                val type = loader.loadClass("$prefix.header.MainPanelHeaderController")
                val header = panel.declaredFields.single { it.type === type }.apply { isAccessible = true }
                val params = SystemUiMemberContract.unique(type, "getLayoutParams", FrameLayout.LayoutParams::class.java)
                val read: (Any) -> Int = { (params.invoke(header.get(it)) as FrameLayout.LayoutParams).height }
                read
            }.onFailure(::report).getOrNull()
        }
        private val spec = SystemUiMemberContract.unique(record, "getSpec", String::class.java)
        private val isCard = SystemUiMemberContract.unique(record, "isCard", bool)
        private val removable = SystemUiMemberContract.unique(record, "getRemovable", bool)
        private val removeTile = SystemUiMemberContract.unique(list, "removeTile", Void.TYPE, record)
        private val editing = WeakHashMap<Any, Boolean>()
        private val artwork by lazy(LazyThreadSafetyMode.NONE) {
            runCatching { SystemUiEditArtwork(record) }.onFailure(::report).getOrNull()
        }

        init {
            require(mode.isEnum && style.isEnum && window.declaringClass.isAssignableFrom(panel) &&
                window.declaringClass.isAssignableFrom(dispatcher))
            require(View::class.java.isAssignableFrom(window.returnType) && itemView.type == View::class.java)
            require(item.isAssignableFrom(record) && item.isAssignableFrom(divider) && holder.isAssignableFrom(dividerHolder))
        }

        fun report(error: Throwable) = SystemUiGlass.diagnostic("control editor: ${error.cause ?: error}")

        private fun mainPanel(controller: Any): Any {
            val main = requireNotNull(resolve.invoke(panelProvider.get(controller)))
            require(panel.isInstance(main) && window.invoke(controller) === window.invoke(main))
            require(getList.invoke(content.get(main)) === controller)
            return main
        }

        private fun eligible(main: Any, root: View): Boolean =
            SystemUiGlass.config?.controlsShade == true &&
                root.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                (getMode.invoke(main) as Enum<*>).name == "EDIT" &&
                (getStyle.invoke(main) as Enum<*>).name == "VERTICAL"

        // During holder binding the RecyclerView may be computing layout. Only
        // request a stock list on the next UI turn, never inside its layout pass.
        fun restoreList(owner: Any) {
            editing.remove(owner)
            val root = window.invoke(owner) as View
            root.post {
                runCatching {
                    if (root.isAttachedToWindow && !editing.containsKey(owner)) {
                        val main = mainPanel(owner)
                        if ((getMode.invoke(main) as Enum<*>).name == "EDIT")
                            refresh.invoke(content.get(main), false, false)
                    }
                }.onFailure(::report)
            }
        }

        private fun key(row: Any?): String {
            require(record.isInstance(row) && isCard.invoke(row) == false)
            val name = spec.invoke(row) as String
            require(name.isNotBlank())
            return ControlCenterLayout.canonicalControlKey("tile:$name")
        }

        private fun tiles(rows: List<*>): Tiles {
            val names = rows.map(::key)
            require(names.distinct().size == names.size) { "ambiguous tile specs" }
            val allowed = linkedSetOf<String>()
            rows.forEachIndexed { i, row -> if (removable.invoke(row) == true) allowed.add(names[i]) }
            return Tiles(names, allowed)
        }

        private fun remove(owner: Any, marker: Any, name: String): Boolean {
            val entry = active[owner]?.takeIf { it.marker === marker } ?: return false
            if (!eligible(entry.panel.get() ?: return false, window.invoke(owner) as View)) return false
            val row = (added.invoke(owner) as List<*>).singleOrNull { key(it) == name } ?: return false
            if (removable.invoke(row) != true) return false
            // Native guards include edit state and change throttling. Do not
            // update the preview optimistically when the request is rejected.
            removeTile.invoke(owner, row)
            return (added.invoke(owner) as List<*>).none { it === row }
        }

        private fun done(owner: Any, marker: Any): Boolean {
            val entry = active[owner]?.takeIf { it.marker === marker } ?: return false
            val main = entry.panel.get() ?: return false
            if (!eligible(main, window.invoke(owner) as View)) return false
            // Level zero is synchronous and respects the plugin's interaction
            // and lifecycle guards. Never queue a restart for a later dismissal.
            change.invoke(modes.invoke(main), normal, 0, false)
            return getMode.invoke(main) === normal && active[owner] == null
        }

        private fun rewrite(owner: Any, original: List<*>): List<*> {
            val root = window.invoke(owner) as View
            val main = mainPanel(owner)
            if (!eligible(main, root)) {
                finish(owner)
                return original
            }
            val rows = added.invoke(owner) as List<*>
            // NORMAL returns addedTiles itself. EDIT copies that prefix and
            // appends the native section dividers and all available records.
            require(original !== rows && original.size >= rows.size && rows.indices.all { original[it] === rows[it] })
            if (original.size > rows.size) {
                val first = original[rows.size]
                require(divider.isInstance(first) && hasLine.invoke(first) == true)
            }
            val next = tiles(rows)
            var entry = active[owner]
            if (entry == null) {
                val marker = createDivider.newInstance(false)
                require(span.invoke(marker) == 4 && hasLine.invoke(marker) == false)
                val ref = WeakReference(owner)
                val gestures = requireNotNull(panelGestures.get(main))
                require(window.invoke(gestures) === root)
                val session = SystemUiEditSession.create(root, gestures, next.keys, next.removable, palettes, chips = { app, members ->
                    val controller = ref.get()
                    if (controller == null || active[controller]?.marker !== marker) emptyMap()
                    else {
                        val rowsNow = added.invoke(controller) as List<*>
                        val records = LinkedHashMap<String, Any>()
                        for (row in rowsNow) {
                            val id = key(row)
                            if (id in members) require(records.put(id, requireNotNull(row)) == null)
                        }
                        for (id in members) if (ControlCenterLayout.isNetworkCard(id)) {
                            runCatching { cardLookup?.invoke(controller, id) }.onFailure(::report)
                                .getOrNull()?.let { records[id] = it }
                        }
                        val context = (window.invoke(controller) as View).context
                        artwork?.readChips(context, app, records).orEmpty()
                    }
                }, done = {
                    runCatching { ref.get()?.let { done(it, marker) } == true }.onFailure(::report).getOrDefault(false)
                }) { name ->
                    runCatching { ref.get()?.let { remove(it, marker, name) } == true }
                        .onFailure(::report).getOrDefault(false)
                } ?: return original.also { editing.remove(owner) }
                entry = Entry(this, owner, main, marker, session, next)
                active[owner] = entry
                // The snapshot reader validates this session's active marker.
                session.refreshBoardState()
            } else {
                require(entry.panel.get() === main)
                entry.sync(next)
            }
            // A tile far above the edit button may never have had a bound
            // holder. Read its QS state once, without starting another listener.
            val session = entry.session
            session.headerHeight = runCatching { headerHeight?.invoke(main) }.getOrNull()?.coerceAtLeast(0) ?: 0
            rows.forEachIndexed { i, row ->
                val key = next.keys[i]
                if (row != null && session.needsIcon(key)) session.fallbackIcon(key, artwork, row)
            }
            // DiffUtil uses object identity. Keep the full-span marker stable
            // across native add/remove notifications, even off screen.
            entry.filtered = session.presentingStack && pageBinding != null
            return SystemUiEditorPage.rows(entry.marker, original, rows.size, entry.filtered)
        }

        private fun finish(owner: Any) {
            editing.remove(owner)
            val entry = active[owner] ?: return
            // A tap followed immediately by Done may precede the queued diff.
            runCatching { entry.sync(tiles(added.invoke(owner) as List<*>)) }.onFailure(::report)
            entry.end()
        }

        private fun bound(holder: Any): Entry? {
            if (active.isEmpty() || !dividerHolder.isInstance(holder)) return null
            val frame = itemView.get(holder)
            return active.values.firstOrNull { it.container === frame }
        }

        private fun bind(entry: Entry, holder: Any) {
            try {
                require(dividerHolder.isInstance(holder) && markerHolder.invoke(entry.marker) === holder)
                val frame = itemView.get(holder) as FrameLayout
                if (frame !== entry.container) {
                    entry.unbind()
                    val line = frame.getChildAt(0)
                    require(frame.resources.getResourceEntryName(frame.id) == "divider_container" &&
                        frame.childCount == 1 && frame.resources.getResourceEntryName(line.id) == "divider" &&
                        line.visibility == View.GONE)
                    entry.container = frame
                }
                entry.session.bind(frame)
                entry.requestPage()
            } catch (error: Throwable) {
                report(error)
                entry.end(refresh = true)
            }
        }

        fun install(hooks: MutableList<XC_MethodHook.Unhook>) {
            fun hook(method: Method, callback: XC_MethodHook) {
                hooks += XposedBridge.hookMethod(method, callback)
            }
            // The window ignores disallowIntercept. Its GestureHelper can re-enable
            // interception on the RecyclerView after a successful Compose hold.
            // Leave DOWN, UP, CANCEL, normal scrolling and other windows untouched.
            val dispatch = XposedBridge.framework().hook(dispatchGesture)
                .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val event = chain.getArg(1) as MotionEvent
                    if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                        SystemUiEditorGesture.claimed(chain.thisObject, event.downTime)) null
                    else chain.proceed()
                }
            hooks += XC_MethodHook.Unhook { dispatch.unhook() }
            val begin = SystemUiMemberContract.unique(list, "onModeChangeBegin", Void.TYPE, mode)
            hook(begin, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    if ((p.args[0] as Enum<*>).name == "EDIT" && SystemUiGlass.config?.controlsShade == true)
                        editing[p.thisObject] = true
                    else finish(p.thisObject)
                }
            })
            hook(SystemUiMemberContract.unique(list, "getListItems", List::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable() || !Looper.getMainLooper().isCurrentThread || editing[p.thisObject] != true) return
                    val original = p.result as? List<*> ?: return
                    // A nested read while creating or refreshing the preview
                    // must never cause another session to be created.
                    editing[p.thisObject] = false
                    try {
                        p.result = rewrite(p.thisObject, original)
                    } catch (error: Throwable) {
                        report(error)
                        finish(p.thisObject)
                    } finally {
                        if (editing.containsKey(p.thisObject)) editing[p.thisObject] = true
                    }
                }
            })
            // The edit button can be several screens down. Reset once, after
            // the native mode diff, not on subsequent tile additions.
            hook(SystemUiMemberContract.unique(list, "onModeChanged", Void.TYPE), object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable()) active[p.thisObject]?.panel?.get()?.let { top.invoke(it) }
                }
            })
            // Target only the divider's bind. Normal QS tiles never run this hook.
            hook(SystemUiMemberContract.unique(divider, "onBindViewHolder", Void.TYPE), object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val holder = markerHolder.invoke(p.thisObject) ?: return
                    bound(holder)?.takeIf { it.marker !== p.thisObject }?.unbind()
                }
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.hasThrowable()) return
                    val entry = active.values.singleOrNull { it.marker === p.thisObject } ?: return
                    val holder = markerHolder.invoke(entry.marker) ?: return
                    bind(entry, holder)
                }
            })
            hook(SystemUiMemberContract.unique(dividerHolder, "onConfigurationChanged", Void.TYPE, int), object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable()) bound(p.thisObject)?.let { bind(it, p.thisObject) }
                }
            })
            hook(SystemUiMemberContract.unique(adapter, "onViewRecycled", Void.TYPE, holder), object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) { bound(p.args[0])?.unbind() }
            })
            hook(SystemUiMemberContract.unique(panel, "onKeyEvent", Boolean::class.javaObjectType, KeyEvent::class.java),
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(p: MethodHookParam) {
                        val event = p.args[0] as? KeyEvent ?: return
                        if (event.action != KeyEvent.ACTION_UP || event.isCanceled || event.keyCode != KeyEvent.KEYCODE_BACK) return
                        val entry = active.values.singleOrNull { it.panel.get() === p.thisObject } ?: return
                        if (entry.session.back()) p.result = true
                    }
                })
            for (name in listOf("onStop", "onDestroy")) {
                hook(SystemUiMemberContract.unique(list, name, Void.TYPE), object : XC_MethodHook() {
                    override fun beforeHookedMethod(p: MethodHookParam) { finish(p.thisObject) }
                })
            }
            hooks += XC_MethodHook.Unhook {
                active.values.filter { it.api === this }.forEach { it.end() }
                editing.clear()
            }
        }
    }
}

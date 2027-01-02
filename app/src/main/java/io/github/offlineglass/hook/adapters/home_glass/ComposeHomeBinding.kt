package io.github.offlineglass.hook.adapters.home_glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Field
import java.util.IdentityHashMap

/** Reads the app's Compose semantics directly; no accessibility service or invented page indices. */
internal open class ComposeHomeBinding(val header: ViewGroup, val strip: ViewGroup, private val spec: HomeSemanticSpec) {
    private val methods = IdentityHashMap<Class<*>, MutableMap<String, Method?>>()
    private val configFields = HashMap<Class<*>, Field?>()
    private val keyNames = IdentityHashMap<Any, String?>()
    private val callbackFields = HashMap<Class<*>, Field?>()
    private val owners = IdentityHashMap<ViewGroup, View>()
    private val propertyNames = setOf("Text", "ContentDescription", "Selected", "OnClick")
    private val updateDisplayList = runCatching {
        View::class.java.getDeclaredMethod("updateDisplayListIfDirty").apply { isAccessible = true }
    }.getOrNull()
    private val coordinatesApi by lazy { runCatching { header.javaClass.classLoader!!.loadClass("androidx.compose.ui.layout.LayoutCoordinates") }.getOrNull() }
    private val boundsMethod by lazy {
        coordinatesApi?.let { api -> runCatching { header.javaClass.classLoader!!.loadClass("androidx.compose.ui.layout.LayoutCoordinatesKt").getMethod("boundsInRoot", api) }.getOrNull() }
    }
    private val debug = StringBuilder()
    private inline fun lookup(type: Class<*>, role: String, discover: () -> Method?): Method? {
        // The same metadata class is visited for every semantics node. Cache
        // misses without allocating a Pair or enumerating methods on each node.
        val entries = methods[type] ?: HashMap<String, Method?>().also {
            if (methods.size >= 128) methods.clear()
            methods[type] = it
        }
        if (!entries.containsKey(role)) entries[role] = discover()?.apply { isAccessible = true }
        return entries[role]
    }
    private fun getter(type: Class<*>, name: String): Method? = lookup(type, name) {
        type.methods.firstOrNull { it.name == name && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) }
    }
    private fun structural(value: Any, role: String, accept: (Method) -> Boolean): Method? =
        lookup(value.javaClass, role) {
            value.javaClass.methods.singleOrNull { !Modifier.isStatic(it.modifiers) && accept(it) }
        }
    private fun configField(type: Class<*>): Field? {
        if (!configFields.containsKey(type)) configFields[type] = type.fields.singleOrNull {
            !Modifier.isStatic(it.modifiers) && Iterable::class.java.isAssignableFrom(it.type)
        }
        return configFields[type]
    }
    private fun config(raw: Any): Any? = call(raw, "getConfig") ?: configField(raw.javaClass)?.get(raw)
    private fun bounds(raw: Any): Any? {
        call(raw, "getBoundsInRoot")?.let { return it }
        val api = coordinatesApi ?: return null
        val getter = structural(raw, "coordinates") { it.parameterCount == 0 && api.isAssignableFrom(it.returnType) } ?: return null
        val coordinates = getter.invoke(raw) ?: return null
        return boundsMethod?.invoke(null, coordinates)
    }
    private fun call(value: Any, name: String): Any? = getter(value.javaClass, name)?.invoke(value)

    private fun callback(action: Any): Any? {
        call(action, "getAction")?.let { return it }
        val type = action.javaClass
        if (!callbackFields.containsKey(type)) callbackFields[type] = type.fields.singleOrNull {
            !Modifier.isStatic(it.modifiers) && it.type.name == "kotlin.Function"
        } ?: type.fields.singleOrNull { field ->
            !Modifier.isStatic(field.modifiers) && field.type.isInterface &&
                field.get(action)?.javaClass?.methods?.any { it.name == "invoke" && it.parameterCount == 0 } == true
        }
        return callbackFields[type]?.get(action)
    }

    private inner class Node(
        val region: ViewGroup, val source: View, bounds: () -> RectF, val properties: Map<String, Any?>, val parent: Node?,
    ) {
        val bounds by lazy(LazyThreadSafetyMode.NONE, bounds)
        fun lineage() = generateSequence(this) { it.parent }
        val text: String = (properties["Text"] as? List<*>)?.joinToString("") { it.toString() }.orEmpty()
        val description: String = (properties["ContentDescription"] as? List<*>)?.joinToString(" ").orEmpty()
        val selected: Boolean = properties["Selected"] == true || parent?.selected == true
        // Labels may contribute a descriptive OnClick with no callback. Keep looking for the native action.
        val action: Any? get() {
            var node: Node? = this
            while (node != null) {
                val value = node.properties["OnClick"]
                if (value != null && callback(value) != null) return value
                node = node.parent
            }
            return null
        }
    }
    data class Tab(val cell: View, val title: TextView)
    var tabs: List<Tab> = emptyList(); private set
    var avatar: View? = null; private set
    var message: View? = null; private set
    var game: View? = null; private set
    var category: View? = null; private set
    var search: View? = null; private set
    var diagnostic: String = ""; private set
    val searchText = TextView(header.context)
    private var lastRefresh = 0L
    private var bound = false
    private fun belongs(root: ViewGroup, view: View): Boolean {
        if (!view.isAttachedToWindow) return false
        var ancestor = view
        repeat(49) {
            if (ancestor === root) return true
            ancestor = ancestor.parent as? View ?: return false
        }
        return false
    }
    fun needsRefresh(now: Long): Boolean = now - lastRefresh >= 2000L ||
        (now - lastRefresh >= 300L && owners.any { (root, owner) ->
            owner.isDirty || owner.isLayoutRequested || !belongs(root, owner)
        })

    private fun nodes(root: ViewGroup): List<Node> {
        var remaining = 512
        var match: View? = null
        fun discover(view: View, depth: Int): Boolean {
            if (--remaining < 0 || depth > 48) return false
            if (view !== root && (view === strip || view === header)) return true
            if (getter(view.javaClass, "getSemanticsOwner") != null) {
                if (match != null) return false
                match = view
                return true // descendants belong to the outer Compose owner
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                if (!discover(view.getChildAt(i), depth + 1)) return false
            }
            return true
        }
        val unique = discover(root, 0)
        val host = match
        if (!unique || host == null) {
            owners.remove(root)
            debug.append("ownerMissingOrAmbiguous=${root.javaClass.name} children=${root.childCount};")
            return emptyList()
        }
        owners[root] = host
        val semantics = call(host, "getSemanticsOwner") ?: run { debug.append("ownerNull;"); return emptyList() }
        val first = call(semantics, "getUnmergedRootSemanticsNode")
            ?: call(semantics, "getRootSemanticsNode")
            ?: structural(semantics, "root") { it.parameterCount == 0 && configField(it.returnType) != null }?.invoke(semantics)
            ?: run { debug.append("noRoot=${semantics.javaClass.name};"); return emptyList() }
        val result = ArrayList<Node>()
        fun visit(raw: Any, parent: Node?, depth: Int) {
            if (depth > 32 || result.size >= 256) return
            val config = config(raw) ?: run { debug.append("noConfig=${raw.javaClass.name};"); return }
            val iterator = call(config, "iterator") as? Iterator<*> ?: run { debug.append("noIterator=${config.javaClass.name};"); return }
            val props = HashMap<String, Any?>()
            while (iterator.hasNext()) {
                val entry = iterator.next() as? Map.Entry<*, *> ?: continue
                val key = entry.key ?: continue
                if (keyNames.size >= 128 && !keyNames.containsKey(key)) keyNames.clear()
                if (!keyNames.containsKey(key)) keyNames[key] = call(key, "getName") as? String ?: key.javaClass.declaredFields.asSequence()
                    .filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
                    .mapNotNull { field -> runCatching { field.isAccessible = true; field.get(key) as? String }.getOrNull() }
                    .firstOrNull { it in propertyNames }
                    ?: propertyNames.firstOrNull { key.toString().endsWith(": $it") }
                if (keyNames[key] == null && debug.length < 1000) debug.append("key=${key.javaClass.name}:$key;")
                val name = keyNames[key] ?: continue
                if (name !in propertyNames) continue
                props[name] = entry.value
            }
            val node = Node(root, host, {
                val rawBounds = bounds(raw)
                if (rawBounds != null) {
                    fun edge(name: String) = (call(rawBounds, name) as? Number)?.toFloat() ?: 0f
                    RectF(edge("getLeft"), edge("getTop"), edge("getRight"), edge("getBottom"))
                } else {
                    // Older/minified Compose may rename the coordinate ABI; Android's provider is stable.
                    val id = (call(raw, "getId") as? Int) ?: raw.javaClass.fields.singleOrNull {
                        !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType
                    }?.getInt(raw)
                    val info = id?.let { host.accessibilityNodeProvider?.createAccessibilityNodeInfo(it) }
                    val rect = android.graphics.Rect()
                    info?.getBoundsInScreen(rect)
                    val screen = IntArray(2); host.getLocationOnScreen(screen)
                    rect.offset(-screen[0], -screen[1])
                    info?.recycle()
                    RectF(rect)
                }
            }, props, parent)
            result += node
            // Compose's public replacedChildren keeps semantics independent of R8 names in Bili.
            val children = call(raw, "getReplacedChildren") ?: call(raw, "getChildren")
                ?: structural(raw, "children") {
                    List::class.java.isAssignableFrom(it.returnType) && it.parameterCount in 2..3 &&
                        it.parameterTypes.all { type -> type == Boolean::class.javaPrimitiveType }
                }?.let { method -> method.invoke(raw, *Array<Any>(method.parameterCount) { false }) }
                ?: structural(raw, "replacedChildren") { List::class.java.isAssignableFrom(it.returnType) && it.parameterCount == 0 }?.invoke(raw)
            (children as? List<*>)?.forEach { if (it != null) visit(it, node, depth + 1) }
        }
        visit(first, null, 0)
        return result
    }

    private inner class NativePart(context: Context, var node: Node, var actionNode: Node = node, private val artwork: Boolean) : View(context) {
        init { update(node, actionNode) }
        fun update(value: Node, target: Node = value) {
            node = value; actionNode = target
            if (artwork) {
                val w = value.bounds.width().toInt().coerceAtLeast(1)
                val h = value.bounds.height().toInt().coerceAtLeast(1)
                if (width != w || height != h) layout(0, 0, w, h)
            }
            isSelected = target.selected
            contentDescription = target.description.ifBlank { target.text }
        }
        override fun performClick(): Boolean {
            lastRefresh = 0L
            if (!bound || owners[actionNode.region] !== actionNode.source ||
                !belongs(actionNode.region, actionNode.source)) return false
            // Invoke the native AccessibilityAction's real callback, even while its source is hidden.
            val action = actionNode.action ?: return false
            val function = callback(action) ?: return false
            val result = call(function, "invoke")
            return result != false
        }
        override fun draw(canvas: Canvas) {
            if (!artwork || !node.source.isAttachedToWindow || node.bounds.isEmpty) return
            val saved = canvas.save()
            canvas.clipRect(0, 0, width, height)
            canvas.translate(-node.bounds.left, -node.bounds.top)
            // Reuse the app's live display list. Re-record only when the native source is dirty.
            val recorded = if (canvas.isHardwareAccelerated) runCatching {
                updateDisplayList?.invoke(node.source) as? RenderNode
            }.getOrNull() else null
            if (recorded?.hasDisplayList() == true) canvas.drawRenderNode(recorded) else node.source.draw(canvas)
            canvas.restoreToCount(saved)
        }
    }

    fun refresh(dark: Boolean): Boolean {
        lastRefresh = android.os.SystemClock.uptimeMillis()
        bound = false
        debug.setLength(0)
        val top = nodes(header)
        val row = nodes(strip)
        fun sameAction(first: Node, second: Node): Boolean {
            val action = first.action ?: return false
            val other = second.action ?: return false
            return action === other || callback(action)?.let { it === callback(other) } == true
        }
        val byTitle = LinkedHashMap<String, Node>()
        for (node in row) {
            if (node.text.isBlank() || node.action == null) continue
            val previous = byTitle[node.text]
            if (previous != null && !sameAction(previous, node)) {
                diagnostic = "ambiguous channel"
                return false
            }
            if (previous == null || (!previous.selected && node.selected)) byTitle[node.text] = node
        }
        val candidates = byTitle.values
        diagnostic = "top=${top.size} row=${row.size} tabs=${candidates.map { it.text }} actions=${top.filter { it.action != null }.map { it.description }} debug=$debug" +
            if (candidates.isEmpty()) " noSelectableTabs" else ""
        if (spec.channels.isEmpty()) {
            // A native, variable set of tabs must map one-to-one to actions.
            if (candidates.size !in 2..7) return false
            val actions = IdentityHashMap<Any, Boolean>()
            for (candidate in candidates) {
                val action = candidate.action?.let(::callback) ?: return false
                if (actions.put(action, true) != null) return false
            }
        } else if (!spec.channels.all { label -> candidates.any { it.text == label } }) return false
        var ambiguous = false
        fun topNode(labels: List<String>): Node? {
            if (labels.isEmpty()) return null
            var result: Node? = null
            for (node in top) {
                if (labels.none { node.description.contains(it, true) }) continue
                val previous = result
                if (previous == null) result = node
                else if (previous.action != null && node.action != null && !sameAction(previous, node)) {
                    ambiguous = true
                    return null
                } else if (previous.action == null && node.action != null) result = node
            }
            return result
        }
        val face = topNode(spec.avatar) ?: topNode(spec.account) ?: return false
        val faceAction = topNode(spec.account)?.takeIf { it.action != null } ?: face
        val searchImage = topNode(spec.searchIcon)
        val searchAction = searchImage?.lineage()?.firstOrNull { it.action != null }
            ?: topNode(spec.search)?.takeIf { it.action != null } ?: return false
        val mail = topNode(spec.message)?.takeIf { it.action != null }
        val gameNode = topNode(spec.game)
        if (ambiguous || (spec.requireMessage && mail == null)) return false
        fun part(old: View?, node: Node?, action: Node? = node, artwork: Boolean = false): View? {
            if (node == null || action == null) return null
            return (old as? NativePart)?.apply { update(node, action) } ?: NativePart(header.context, node, action, artwork)
        }
        avatar = part(avatar, face, faceAction, artwork = true)
        message = part(message, mail, artwork = true)
        game = part(game, gameNode)
        search = part(search, searchAction)
        val oldTabs = tabs.associateBy { it.title.text.toString() }
        tabs = candidates.map { node ->
            val old = oldTabs[node.text]
            val title = old?.title ?: TextView(header.context)
            if (title.text.toString() != node.text) title.text = node.text
            if (title.isSelected != node.selected) title.isSelected = node.selected
            val color = if (dark) Color.WHITE else Color.BLACK
            if (old == null || title.currentTextColor != color) title.setTextColor(color)
            Tab(part(old?.cell, node)!!, title)
        }
        val word = top.firstOrNull { it.text.isNotBlank() }?.text ?: "搜索"
        if (searchText.text.toString() != word) searchText.text = word
        searchText.textSize = 14f
        val searchInk = if (dark) 0xFFBBBBBB.toInt() else 0xFF777777.toInt()
        if (searchText.currentTextColor != searchInk) searchText.setTextColor(searchInk)
        bound = true
        return true
    }
}

package io.github.offlineglass.hook.adapters.mi_settings

import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.SearchView
import android.widget.TextView
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.adapters.mi_settings.SettingsCardLayout.Edge
import java.util.IdentityHashMap
import kotlin.math.roundToInt

private const val TAG = "LiquidTabSettings"
private const val MAX_CHILDREN = 64

/** MIUIX preference contract. Nothing here depends on the names of adapter classes. */
private class ListBinding(private val root: ViewGroup) {
    private val names = HashMap<Int, String>()
    private var waitingHeader: ViewGroup? = null
    private var waitingCount = 0

    // The launcher may attach an empty RecyclerView and submit its first rows
    // later. Its readiness is a wake-up hint only; find() still proves ownership.
    fun rowsArrived(): Boolean {
        val header = waitingHeader ?: return false
        return !header.isAttachedToWindow || (header.isShown && header.width > 0 &&
            header.childCount in 2..MAX_CHILDREN && header.childCount != waitingCount)
    }

    fun clearHint() { waitingHeader = null }
    private fun name(view: View): String {
        if (view.id <= 0) return ""
        return names.getOrPut(view.id) {
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")
        }
    }

    data class Row(val view: View, val title: TextView?, val summary: Boolean,
                   val spacer: Boolean = false, val surface: View = view, val arrow: ImageView? = null)

    class Home(val list: ViewGroup, val anchor: SettingsSearch.Anchor?)

    private inline fun ViewGroup.onlyChild(matches: (View) -> Boolean): View? {
        if (childCount !in 1..MAX_CHILDREN) return null
        var found: View? = null
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!matches(child)) continue
            if (found != null) return null
            found = child
        }
        return found
    }

    private fun headerFor(list: ViewGroup): ViewGroup? {
        if (name(list) != "scroll_headers") return null
        val spring = list.parent as? ViewGroup ?: return null
        val host = spring.parent as? ViewGroup ?: return null
        val header = host.onlyChild { name(it) == "header_view" } as? ViewGroup ?: return null
        if (!SettingsCardLayout.homeContainer(name(list), name(spring), name(host), true) ||
            host.onlyChild { name(it) == "springbacklayout" } !== spring ||
            spring.onlyChild { name(it) == "scroll_headers" } !== list) return null
        return header
    }

    fun isHeaderList(view: ViewGroup) = headerFor(view) != null

    fun search(list: ViewGroup): SettingsSearch.Anchor? {
        val header = headerFor(list) ?: return null
        if (!header.hasOnClickListeners() || header.childCount != 1) return null
        val stub = header.getChildAt(0) as? ViewGroup ?: return null
        if (name(stub) != "search_mode_stub") return null
        val area = stub.onlyChild { it.id == android.R.id.inputArea } as? ViewGroup ?: return null
        val input = area.onlyChild { it.id == android.R.id.input } as? TextView ?: return null
        if (input is EditText) return null
        return SettingsSearch.Anchor(header, input, SettingsSearchMode.find(header, ::name))
    }

    // Settings has two nested action bar layouts. Only the immediate content
    // sibling owns the home list's title. Never fall through to the outer bar.
    fun homeBar(list: ViewGroup): ViewGroup? {
        // update() already validated the same header in this traversal.
        var branch = list
        repeat(10) {
            val parent = branch.parent as? ViewGroup ?: return null
            if (name(parent) == "action_bar_overlay_layout") {
                if (branch.id != android.R.id.content || parent.childCount !in 2..MAX_CHILDREN) return null
                var contentCount = 0
                val bars = ArrayList<View>(1)
                for (i in 0 until parent.childCount) {
                    val child = parent.getChildAt(i)
                    if (child.id == android.R.id.content) contentCount++
                    if (name(child) == "action_bar_container") bars.add(child)
                }
                return SettingsCardLayout.homeBar(contentCount, bars) { bar ->
                    if (bar !is ViewGroup || bar.childCount !in 1..MAX_CHILDREN) 0
                    else (0 until bar.childCount).count { name(bar.getChildAt(it)) == "action_bar" }
                } as? ViewGroup
            }
            branch = parent
        }
        return null
    }

    fun inspect(view: View): Row? {
        if (view !is ViewGroup || view.visibility != View.VISIBLE || view.width <= 0) return null
        var title: TextView? = null
        var icon = false
        var summary = false
        var accessory = false
        var arrow: ImageView? = null
        var arrows = 0
        var search = false
        var budget = 72
        fun visit(node: View, depth: Int) {
            if (budget-- <= 0 || depth > 8 || search) return
            if (node is EditText || node is SearchView || name(node).contains("search", true)) {
                search = true
                return
            }
            when (node.id) {
                android.R.id.title -> if (node is TextView) title = node
                android.R.id.icon -> icon = node is ImageView && node.visibility == View.VISIBLE
                android.R.id.summary -> {
                    accessory = true
                    summary = node is TextView && node.visibility == View.VISIBLE && !node.text.isNullOrBlank()
                }
                android.R.id.widget_frame -> accessory = true
                else -> if (name(node) == "arrow_right" && node is ImageView) {
                    accessory = true
                    if (node.visibility == View.VISIBLE) { arrow = node; arrows++ }
                }
            }
            if (node is ViewGroup) for (i in 0 until node.childCount) {
                if (budget <= 0 || search) break
                visit(node.getChildAt(i), depth + 1)
            }
        }
        visit(view, 0)
        if (budget <= 0 || search) return null
        val label = title
        val clickable = view.isClickable || view.hasOnClickListeners() || view.parent is ListView
        if (!clickable && view.childCount == 1 && label === view.getChildAt(0) &&
            label.text.isNullOrBlank() && !icon &&
            view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO) {
            return Row(view, null, false, spacer = true)
        }
        val evidence = SettingsCardLayout.Evidence(
            label?.visibility == View.VISIBLE && !label.text.isNullOrBlank(), icon, accessory, clickable, search)
        if (!evidence.preference) return null
        // The removable hint is clickable on the wrapper, but its background
        // and content insets belong to its only child.
        val content = if (view.childCount == 1) view.getChildAt(0) else null
        val surface = if (content is ViewGroup && name(content) == "settings_banner_card") content else view
        return Row(view, label, summary, surface = surface, arrow = arrow.takeIf { arrows == 1 })
    }

    // Search belongs to the fragment, not its adapter. The complete home and
    // results structure identifies it even before the first preference exists.
    fun find(preparing: Boolean = false): Home? {
        clearHint()
        var budget = 380
        val possible = mutableListOf<Pair<ViewGroup, Int>>()
        var home: Home? = null
        var ambiguous = false
        fun visit(view: View, depth: Int) {
            if (budget-- <= 0 || view !is ViewGroup || view is SettingsSearch || ambiguous) return
            if (depth > 22) { budget = 0; return }
            if (view is SearchView || name(view).contains("search", true)) return
            val header = name(view) == "scroll_headers"
            val hidden = view !== root && view.visibility != View.VISIBLE
            if (hidden && (!header || preparing)) return
            if (header) {
                val anchor = search(view)
                if (hidden && anchor?.mode?.hasPanel() != true) return
                if (anchor?.mode != null) {
                    if (home != null) ambiguous = true
                    else home = Home(view, anchor)
                    return
                }
                if (!isHeaderList(view)) return
                waitingHeader = view
                waitingCount = if (view.width > 0) view.childCount else 0
            }
            // Earlier ROMs without a complete home search contract still need
            // the original two-row proof. Never walk inside a preference list.
            if (header || view.id == android.R.id.list || name(view) == "recycler_view" ||
                (view.parent as? View)?.id == android.R.id.list_container) {
                if (preparing || view.childCount !in 2..MAX_CHILDREN || view.width <= 0) return
                var count = 0
                for (i in 0 until view.childCount) {
                    if (inspect(view.getChildAt(i))?.title != null && ++count == 2) break
                }
                if (count >= 2) possible.add(view to count)
                return
            }
            for (i in 0 until view.childCount) {
                if (budget <= 0 || ambiguous) return
                visit(view.getChildAt(i), depth + 1)
            }
        }
        visit(root, 0)
        if (budget <= 0 || ambiguous || (home != null && possible.isNotEmpty())) return null
        home?.let { return it }
        return SettingsCardLayout.uniqueHomeList(possible)?.let { Home(it, search(it)) }
    }
}

/** Bound only while enabled. Re-check children after layout or recycling, never poll a frame loop. */
internal class SettingsPage(private val root: ViewGroup) {
    private val binding = ListBinding(root)
    private var list: ViewGroup? = null
    private var homeHeader = false
    private var cardsReady = false
    private var groups: SettingsGroups? = null
    private var groupAttempted = false
    private val rows = IdentityHashMap<View, SettingsRow>()
    private var search: SettingsSearch? = null
    private var topBlur: SettingsTopBlur? = null
    private var barOwner: ViewGroup? = null
    private lateinit var config: GlassConfig
    private var dirty = true
    private var visibleLastFrame = false
    private var observer: ViewTreeObserver? = null
    private var active = false
    private var pending = false
    private var attempts = 0
    private var nextDiscovery = 0L
    private var colors: CardColors? = null
    private val refresh = Runnable { pending = false; dirty = true; root.invalidate() }
    private val observeLayout = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }
    // Only inspect the cached direct children here. Discover descendants on layout,
    // replacement or recycling, before their first draw. Never block the window.
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        if (active && root.isShown && root.width > 0 && root.height > 0) runCatching {
            val group = list
            val visible = group?.isShown == true
            val rebound = !dirty && group != null && (!group.isAttachedToWindow || search?.valid() == false || visible &&
                (group.childCount != attached.size || attached.indices.any { i ->
                    val row = attached[i]
                    group.getChildAt(i) !== row || rows[row]?.current() == false
                }))
            val ready = group == null && binding.rowsArrived()
            val layout = dirty || ready || visible != visibleLastFrame || rebound
            if (layout) {
                dirty = false
                if (group != null || ready || android.os.SystemClock.uptimeMillis() >= nextDiscovery) update()
                else schedule()
                visibleLastFrame = list?.isShown == true
            }
            search?.sync(config, layout)
            topBlur?.sync()
        }.onFailure {
            Log.w(TAG, "Settings binding changed, retrying without restoring native rows", it)
            if (!pending) schedule(150L)
        }
        true
    }
    private val attached = ArrayList<View>()
    private val byTop = compareBy<View> { it.top }
    private val visibleRows = ArrayList<View>()
    private val inspectedRows = ArrayList<ListBinding.Row?>()
    private val nativeEdges = ArrayList<Edge?>()
    private val eligible = IdentityHashMap<View, Boolean>()
    private val obsolete = ArrayList<View>()
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            // A recycled view must return to the pool with its native drawable and metrics.
            release(v)
            attached.clear()
            dirty = true
        }
    }

    private val window = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { observe(); dirty = true; prepareSearch() }
        override fun onViewDetachedFromWindow(v: View) {
            unobserve()
            root.removeCallbacks(refresh)
            pending = false
        }
    }

    private fun observe() {
        if (observer === root.viewTreeObserver && observer?.isAlive == true) return
        unobserve()
        observer = root.viewTreeObserver.also {
            it.addOnGlobalLayoutListener(observeLayout)
            it.addOnPreDrawListener(beforeDraw)
        }
    }

    private fun unobserve() {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(observeLayout)
            it.removeOnPreDrawListener(beforeDraw)
        }
        observer = null
    }

    fun start(next: GlassConfig) {
        config = next
        attempts = 0
        nextDiscovery = 0L
        if (!active) {
            active = true
            root.addOnAttachStateChangeListener(window)
        }
        if (root.isAttachedToWindow) {
            observe()
            prepareSearch()
        }
        dirty = true
        root.invalidate()
    }

    // Decor attaches before its descendants. Only use hierarchy and listener
    // evidence here; the search view validates real dimensions in onMeasure.
    private fun prepareSearch() {
        if (!active || list != null || root.isLaidOut || root.isInLayout) return
        runCatching {
            val home = binding.find(preparing = true) ?: return
            val anchor = home.anchor ?: return
            val control = SettingsSearch(root, home.list, anchor)
            list = home.list
            homeHeader = true
            search = control
            binding.clearHint()
            control.prepare(config)
        }.onFailure { Log.w(TAG, "Deferring Settings search to the first usable layout", it) }
    }

    private fun schedule(wait: Long = 0L) {
        if (!active || pending) return
        // Search can hide the list for a long time without pausing its Activity.
        // Allow a later layout to wake discovery, but do not poll an idle window.
        val delay = maxOf(wait, nextDiscovery - android.os.SystemClock.uptimeMillis())
        pending = true
        if (delay == 0L) root.postOnAnimation(refresh) else root.postDelayed(refresh, delay)
    }

    private fun update() {
        if (!root.isAttachedToWindow) return
        if (list?.let { !it.isAttachedToWindow || it.rootView !== root.rootView ||
                (homeHeader && !binding.isHeaderList(it)) } == true) {
            releaseList()
            attempts = 0
        }
        if (list == null) {
            val home = binding.find()
            if (home == null) {
                // Several bootstrap layouts can share one scheduled probe. Count
                // only distinct probes towards the budget, never animation frames.
                if (pending) return
                attempts++
                if (attempts < 5) schedule(70L * attempts)
                else {
                    nextDiscovery = android.os.SystemClock.uptimeMillis() + 1_000L
                    if (attempts == 5) Log.i(TAG, "No unique native Settings preference list with icon, title and action")
                }
                return
            }
            list = home.list
            homeHeader = home.anchor != null || binding.isHeaderList(home.list)
            search = home.anchor?.let { SettingsSearch(root, home.list, it) }
            binding.clearHint()
            if (pending) {
                root.removeCallbacks(refresh)
                pending = false
            }
            nextDiscovery = 0L
        }
        val group = list ?: return
        val bar = if (homeHeader && config.topGradientBlurEnabled) binding.homeBar(group) else null
        if (bar !== barOwner) {
            releaseBar()
            barOwner = bar
            if (bar != null) topBlur = runCatching { SettingsTopBlur(bar, group) }
                .onFailure { Log.w(TAG, "Keeping native title mask", it) }.getOrNull()
        }
        if (search?.valid() == false) {
            search?.close()
            search = null
        }
        if (homeHeader && search == null) {
            binding.search(group)?.let { anchor ->
                search = SettingsSearch(root, group, anchor)
            }
        }
        if (!group.isShown || group.childCount > MAX_CHILDREN) return
        attached.clear()
        for (i in 0 until group.childCount) attached.add(group.getChildAt(i))
        if (attached.isEmpty() || group.width <= 0) return
        val resources = group.resources
        if (groups?.let { runCatching { it.current() }.getOrDefault(false) } == false) {
            groups?.close()
            groups = null
            groupAttempted = false
            cardsReady = false
        }
        // A valid search host may precede populated rows by several layouts.
        // Never let that proof alone authorize card decoration or row changes.
        if (!cardsReady && attached.size < 2) return
        // Retain bounded scratch capacity, not recycled Views or their descendants.
        try {
            bindVisibleRows(group, resources)
        } finally {
            visibleRows.clear()
            inspectedRows.clear()
            nativeEdges.clear()
            eligible.clear()
            obsolete.clear()
        }
    }

    private fun bindVisibleRows(group: ViewGroup, resources: android.content.res.Resources) {
        val visible = attached.filterTo(visibleRows) { it.visibility == View.VISIBLE }
        visible.sortWith(byTop)
        val items = visible.mapTo(inspectedRows) { binding.inspect(it) }
        if (!cardsReady) {
            if (items.count { it?.title != null } < 2) return
            cardsReady = true
            Log.i(TAG, "Bound native Settings preference list")
        }
        if (!groupAttempted && homeHeader) {
            groupAttempted = true
            groups = runCatching { SettingsGroups(group) }.onFailure {
                Log.w(TAG, "Native group or decoration contract missing, keeping native offsets", it)
            }.getOrNull()
        }
        val density = resources.displayMetrics.density
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val palette = colors?.takeIf { it.dark == dark } ?: CardColors(dark).also { colors = it }
        for (item in items) if (item != null) eligible[item.view] = true
        rows.keys.filterNotTo(obsolete) { it in eligible }
        obsolete.forEach(::release)
        groups?.beginLayout()
        val native = items.mapTo(nativeEdges) { item ->
            item?.view?.let { view ->
                groups?.edge(view) ?: nativeEdge(rows[view]?.originalFor(view) ?: view.background)
            }
        }
        val tolerance = (density * 1.5f).roundToInt()
        fun boundary(index: Int): Boolean? {
            if (index < 0 || index + 1 >= visible.size) return null
            if (items[index]?.title == null || items[index + 1]?.title == null) return true
            return SettingsCardLayout.boundary(native[index], native[index + 1],
                visible[index + 1].top - visible[index].bottom, tolerance)
        }
        val top = !group.canScrollVertically(-1)
        val bottom = !group.canScrollVertically(1)
        items.forEachIndexed { i, item ->
            if (item == null) return@forEachIndexed
            val view = item.view
            val knownGap = item.spacer && rows[view]?.matches(view, true) == true
            val innerGap = item.spacer && SettingsCardLayout.groupSpacer(knownGap,
                if (i == 0 && !top) null else items.getOrNull(i - 1)?.title != null,
                if (i == items.lastIndex && !bottom) null else items.getOrNull(i + 1)?.title != null)
            if (item.spacer && !innerGap) {
                release(view)
                return@forEachIndexed
            }
            val edge = SettingsCardLayout.edge(native[i], boundary(i - 1), boundary(i), top, bottom)
            if (rows[view]?.matches(item.surface, item.spacer) == false) release(view)
            val state = rows.getOrPut(view) {
                view.addOnAttachStateChangeListener(detach)
                SettingsRow(item.surface, item.spacer)
            }
            state.bind(group, view, item.title, item.arrow, item.summary, edge, palette, density)
        }
        val decoration = groups ?: return
        runCatching { decoration.apply(palette, density) }.onFailure {
            decoration.close()
            groups = null
            Log.w(TAG, "Could not apply Settings group layout, keeping native offsets", it)
        }
    }

    private fun nativeEdge(drawable: Drawable?): Edge? {
        val state = drawable?.current?.state ?: return null
        return when {
            android.R.attr.state_single in state -> Edge.SINGLE
            android.R.attr.state_first in state -> Edge.FIRST
            android.R.attr.state_last in state -> Edge.LAST
            android.R.attr.state_middle in state -> Edge.MIDDLE
            else -> null
        }
    }

    private fun release(view: View) {
        view.removeOnAttachStateChangeListener(detach)
        runCatching { rows.remove(view)?.restore() }
            .onFailure { Log.w(TAG, "Native preference restoration failed", it) }
    }

    private fun releaseBar() {
        topBlur?.close()
        topBlur = null
        barOwner = null
    }

    private fun releaseList() {
        binding.clearHint()
        releaseBar()
        search?.close()
        search = null
        groups?.close()
        groups = null
        groupAttempted = false
        homeHeader = false
        cardsReady = false
        rows.keys.toList().forEach(::release)
        attached.clear()
        list = null
    }

    fun close() {
        active = false
        pending = false
        root.removeCallbacks(refresh)
        root.removeOnAttachStateChangeListener(window)
        unobserve()
        releaseList()
    }
}

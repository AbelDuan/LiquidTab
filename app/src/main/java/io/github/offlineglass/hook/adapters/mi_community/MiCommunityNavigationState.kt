package io.github.offlineglass.hook.adapters.mi_community

import android.content.Context
import android.os.SystemClock
import android.webkit.WebView
import io.github.offlineglass.hook.compat.XposedBridge
import kotlin.math.abs
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import io.github.offlineglass.hook.compat.XposedHelpers
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import kotlin.math.roundToInt

/** Per-host Xiaomi Community artwork and native item access. */
internal class MiCommunityNavigationState(private val context: Context) : AppNavigationState {
    private val miCommunityFloatingActionBaseTranslations = java.util.WeakHashMap<View, Float>()
    private var lastMiCommunityFabProbe = 0L
    private var miCommunityFabFastUntil = 0L
    private var source: ViewGroup? = null
    private val iconDestination = RectF()
    private val iconLayer = RectF()
    private val iconOriginal = Rect()
    private val textMetrics = Paint.FontMetrics()
    private var selectedTint: BlendModeColorFilter? = null
    private var normalTint: BlendModeColorFilter? = null
    private val fieldCache = HashMap<Class<*>, MutableMap<String, java.lang.reflect.Field?>>()
    private val resourceNames = android.util.SparseArray<String>()
    private val fabLocation = IntArray(2)
    private val compactActions = ArrayList<View>()
    private val webViews = ArrayList<WebView>()
    private val touched = HashSet<View>()
    private var actionRoot: ViewGroup? = null
    private var actionRow: ViewGroup? = null
    private var boundItems = emptyList<View>()
    private val miCommunityIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val miCommunityLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }
    override fun prepare(source: ViewGroup?, schedule: (Long, () -> Unit) -> Unit) {
        this.source = source
    }
    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        this.source = source
        val bottomNav = bottomNav() ?: return false
        if (slotCount != 5) return false
        val item = navItems(bottomNav).getOrNull(index) ?: return false
        if (!item.isAttachedToWindow || !item.isEnabled) return false
        if (item.performClick()) return true
        return bottomNav.let { nav ->
            runCatching {
                XposedHelpers.callMethod(nav, "setCurrentItem", index)
                readInstanceField(nav, "selectedListener")?.let { listener ->
                    XposedHelpers.callMethod(listener, "onNavigationItemSelected", index)
                }
                true
            }.getOrDefault(false)
        }
    }
    override fun onTapSucceeded(requestRefresh: (Long) -> Unit) {
        requestRefresh(0L)
        requestRefresh(80L)
    }
    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int? {
        this.source = source
        val selected = bottomNav()?.let { nav ->
            runCatching { (XposedHelpers.callMethod(nav, "getSelectPosition") as? Number)?.toInt() }
                .getOrNull()
        }
        return selected?.takeIf { it in 0 until slotCount }
    }
    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame): Unit = with(frame) {

        if (slotCount != 5 || width <= 0 || height <= 0) return

        val liveItems = navItems()

        val slotWidth = slotWidth

        val horizontalPadding = 4f * density

        val iconSize = MI_COMMUNITY_ICON_SIZE_DP * density

        val dark = darkGlass

        val selectedColor = if (dark) Color.WHITE else MI_COMMUNITY_SELECTED_LIGHT

        val normalColor = if (dark) MI_COMMUNITY_NORMAL_DARK else MI_COMMUNITY_NORMAL_LIGHT

        val itemScale = iconScale * extraScale

        miCommunityLabelPaint.textSize =

            MI_COMMUNITY_LABEL_TEXT_SP * scaledDensity

        // Build one measured icon-gap-label silhouette and centre that whole

        // group. This mirrors Bilibili while guaranteeing that an enlarged

        // live icon can never consume the label's reserved gap.

        val labelMetrics = textMetrics
        miCommunityLabelPaint.getFontMetrics(labelMetrics)
        if (selectedTint?.color != selectedColor) selectedTint = BlendModeColorFilter(selectedColor, BlendMode.SRC_IN)
        if (normalTint?.color != normalColor) normalTint = BlendModeColorFilter(normalColor, BlendMode.SRC_IN)

        val labelHeight = labelMetrics.bottom - labelMetrics.top

        val contentGap = MI_COMMUNITY_ICON_LABEL_GAP_DP * density

        val groupHeight = iconSize + contentGap + labelHeight

        // A small optical lift matches the perceived centre used by the

        // Bilibili tabs; keep the measured icon/label geometry intact.

        val groupTop = (height - groupHeight) / 2f - MI_COMMUNITY_CONTENT_LIFT_DP * density

        val iconCenterY = if (iconOnly) height / 2f else groupTop + iconSize / 2f

        val labelBaseline = groupTop + iconSize + contentGap - labelMetrics.top



        for ((visualIndex, index) in enabledIndices.withIndex()) {

            val selected = index == selectedIndex

            val centerX = horizontalPadding + (visualIndex + 0.5f) * slotWidth

            val color = if (selected) selectedColor else normalColor

            canvas.save()

            canvas.scale(itemScale, itemScale, centerX, height / 2f)



            val liveIcon = liveItems.getOrNull(index)?.let(::findMiCommunityIconView)

            val drawable = liveIcon?.drawable

            if (drawable != null) {

                // Server-delivered menu artwork can differ from the APK's

                // fallback vectors. Draw that exact ImageView drawable into

                // our fixed slot and tint only its alpha, never its layout.

                // The outer drawable is scaled separately because its nested

                // child keeps an intrinsic size. Pre-compensate its lower edge

                // so the scaled result still ends at the measured icon bound.

                val boxBottom = iconCenterY + iconSize / (2f * MI_COMMUNITY_LIVE_ICON_SCALE)

                val boxSize = MI_COMMUNITY_SOURCE_ICON_BOX_DP * density

                val destination = iconDestination
                destination.set(

                    centerX - boxSize / 2f,

                    boxBottom - boxSize,

                    centerX + boxSize / 2f,

                    boxBottom,

                )

                val layerPaint = miCommunityIconPaint

                layerPaint.colorFilter = if (selected) selectedTint else normalTint

                val layerBounds = iconLayer
                layerBounds.set(

                    centerX + (destination.left - centerX) * MI_COMMUNITY_LIVE_ICON_SCALE,

                    iconCenterY + (destination.top - iconCenterY) * MI_COMMUNITY_LIVE_ICON_SCALE,

                    centerX + (destination.right - centerX) * MI_COMMUNITY_LIVE_ICON_SCALE,

                    iconCenterY + (destination.bottom - iconCenterY) * MI_COMMUNITY_LIVE_ICON_SCALE,

                )

                val layer = canvas.saveLayer(layerBounds, layerPaint)

                val scaledContent = canvas.save()

                // Some server drawables keep an intrinsic-size child inside

                // their bounds. Scaling only the bounds therefore changes no

                // visible pixels; scale the rendered content itself instead.

                canvas.scale(

                    MI_COMMUNITY_LIVE_ICON_SCALE,

                    MI_COMMUNITY_LIVE_ICON_SCALE,

                    centerX,

                    iconCenterY,

                )

                val oldBounds = iconOriginal
                drawable.copyBounds(oldBounds)

                drawable.setBounds(

                    destination.left.roundToInt(),

                    destination.top.roundToInt(),

                    destination.right.roundToInt(),

                    destination.bottom.roundToInt(),

                )

                try { drawable.draw(canvas) } finally { drawable.bounds = oldBounds }

                canvas.restoreToCount(scaledContent)

                canvas.restoreToCount(layer)

                layerPaint.colorFilter = null

            } else {

                miCommunityIconPaint.color = color

                miCommunityIconPaint.alpha = 255

                canvas.save()

                canvas.translate(centerX - iconSize / 2f, iconCenterY - iconSize / 2f)

                val vectorScale = iconSize / MI_COMMUNITY_ICON_VIEWPORT

                canvas.scale(vectorScale, vectorScale)

                canvas.drawPath(MiCommunityArtwork.paths[index], miCommunityIconPaint)

                canvas.restore()

            }



            miCommunityLabelPaint.color = color

            miCommunityLabelPaint.alpha = 255

            if (!iconOnly) canvas.drawText(

                MiCommunityArtwork.labels[index],

                centerX,

                labelBaseline,

                miCommunityLabelPaint,

            )

            canvas.restore()

        }

        miCommunityIconPaint.colorFilter = null

    }




    /** Keep Xiaomi Community's controller alive while removing its complete shell. */

    override fun suppressNativeChrome(source: ViewGroup?) {
        this.source = source

        if (source == null) return

        val bottomNav = bottomNav() ?: source

        if (source.alpha != 0f) source.alpha = 0f

        if (bottomNav.alpha != 0f) bottomNav.alpha = 0f

        if (source.background != null) source.background = null

        if (bottomNav.background != null) bottomNav.background = null

        if (bottomNav.clipChildren) bottomNav.clipChildren = false

        if (bottomNav.clipToPadding) bottomNav.clipToPadding = false



        // HomeFrameActivity deliberately leaves 56 dp below its ViewPager for

        // the stock navigation. Once the stock shell is transparent that

        // reserved strip becomes the solid rectangle visible below the glass.

        // Extend only Xiaomi Community's pager into that strip; the retained

        // BottomNavView still owns selection and lifecycle callbacks.

        (bottomNav.parent as? ViewGroup)?.let { container ->

            if (container.clipChildren) container.clipChildren = false

            if (container.clipToPadding) container.clipToPadding = false

            for (index in 0 until container.childCount) {

                val sibling = container.getChildAt(index)

                if (resourceEntryName(sibling) == "pager") {

                    val params = sibling.layoutParams as? ViewGroup.MarginLayoutParams

                    if (params != null && params.bottomMargin != 0) {

                        params.bottomMargin = 0

                        sibling.layoutParams = params

                        sibling.requestLayout()

                    }

                }

            }

        }



        // The pager's own margin is only half the story: content_layout (the

        // pager's parent, direct child of android:id/content) is itself inset

        // by the navigation-bar band and ends ~65 px above the window bottom.

        // With the feed cut there, the window background shows through as the

        // solid block under the floating glass bar (the "elevated pill" band).

        // Restore full-bleed height the same way Meituan Takeout's

        // pager_container is treated. The glass host is a content sibling

        // anchored by a screen-relative margin, so the bar's position is

        // untouched; the suppressed BottomNavView slides down with the layout

        // but painting, clicks (performClick) and selection

        // (getSelectPosition) are all position-independent.

        var extender = bottomNav.parent as? ViewGroup

        var extenderGuard = 0

        while (extender != null && extender.id != android.R.id.content && extenderGuard++ < 6) {

            val extenderParent = extender.parent as? ViewGroup

            if (extenderParent != null && extenderParent.id == android.R.id.content) {

                val params = extender.layoutParams as? ViewGroup.MarginLayoutParams

                if (params != null) {

                    var changed = false

                    if (params.height != ViewGroup.LayoutParams.MATCH_PARENT) {

                        params.height = ViewGroup.LayoutParams.MATCH_PARENT

                        changed = true

                    }

                    if (params.bottomMargin != 0) {

                        params.bottomMargin = 0

                        changed = true

                    }

                    if (changed) {

                        extender.layoutParams = params

                        extender.requestLayout()

                        extenderParent.requestLayout()

                        android.util.Log.i(

                            "McGlassDiag",

                            "contentLayout full-bleed applied h=" + params.height +

                                " bottomMargin=" + params.bottomMargin,

                        )

                    }

                }

            }

            extender = extender.parent as? ViewGroup

        }



        fun clearDecor(view: View, depth: Int) {
            if (resourceEntryName(view) == "bg") {
                if (view.visibility != View.INVISIBLE) view.visibility = View.INVISIBLE
                if (view.background != null) view.background = null
            }
            if (view is ViewGroup && depth < 4) {
                if (view.clipChildren) view.clipChildren = false
                if (view.clipToPadding) view.clipToPadding = false
                for (index in 0 until view.childCount) clearDecor(view.getChildAt(index), depth + 1)
            }
        }
        clearDecor(bottomNav, 0)
        var parent = bottomNav.parent as? ViewGroup
        for (level in 0 until 3) {
            val group = parent ?: break
            if (group.clipChildren) group.clipChildren = false
            if (group.clipToPadding) group.clipToPadding = false
            parent = group.parent as? ViewGroup
        }
    }

    private fun resourceEntryName(view: View): String? {
        val id = view.id
        if (id <= 0) return null
        resourceNames[id]?.let { return it }
        val name = runCatching { view.resources.getResourceEntryName(id) }.getOrDefault("")
        if (resourceNames.size() >= 256) resourceNames.clear()
        resourceNames.put(id, name)
        return name
    }

    private fun readInstanceField(instance: Any, name: String): Any? {
        val members = fieldCache.getOrPut(instance.javaClass) { HashMap() }
        if (!members.containsKey(name)) {
            var type: Class<*>? = instance.javaClass
            while (type != null) {
                val field = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
                if (field != null) {
                    members[name] = field
                    break
                }
                type = type.superclass
            }
            if (!members.containsKey(name)) members[name] = null
        }
        return runCatching { members[name]?.get(instance) }.getOrNull()
    }
    private fun bottomNav(): ViewGroup? {
        var ancestor: View? = source
        repeat(8) {
            if (ancestor?.javaClass?.name == BOTTOM_NAV_CLASS ||
                ancestor?.let(::resourceEntryName) == "tab_indicator") return ancestor as? ViewGroup
            ancestor = ancestor?.parent as? View
        }
        val root = source ?: return null
        val stack = ArrayDeque<Pair<View, Int>>()
        stack += root to 0
        while (stack.isNotEmpty()) {
            val (view, depth) = stack.removeLast()
            if (view.javaClass.name == BOTTOM_NAV_CLASS || resourceEntryName(view) == "tab_indicator")
                return view as? ViewGroup
            if (view is ViewGroup && depth < 7) {
                for (index in view.childCount - 1 downTo 0) stack += view.getChildAt(index) to (depth + 1)
            }
        }
        return null
    }
    private fun navItems(owner: ViewGroup? = bottomNav()): List<View> {
        val bottomNav = owner ?: return emptyList()
        val direct = readInstanceField(bottomNav, "navItems") as? List<*>
        if (direct != null && direct.size == 5) {
            if (boundItems.size == 5 && boundItems.indices.all {
                    direct[it] === boundItems[it] && belongsTo(boundItems[it], bottomNav)
                }) return boundItems
            val views = direct.filterIsInstance<View>()
            if (views.size == 5 && views.distinct().size == 5 && views.all { belongsTo(it, bottomNav) })
                return views.also { boundItems = it }
        }
        // Validate fallback rows in place. The host can replace a single
        // item without changing the number of children.
        var matched = 0
        var reuse = boundItems.size == 5
        for (index in 0 until bottomNav.childCount) {
            val child = bottomNav.getChildAt(index)
            if (child.javaClass.name != NAV_ITEM_CLASS) continue
            if (matched >= 5) return emptyList()
            if (reuse && child !== boundItems[matched]) reuse = false
            matched++
        }
        if (matched != 5) return emptyList()
        if (reuse) return boundItems
        val children = ArrayList<View>(5)
        for (index in 0 until bottomNav.childCount) {
            val child = bottomNav.getChildAt(index)
            if (child.javaClass.name == NAV_ITEM_CLASS) children += child
        }
        boundItems = children
        return children
    }

    private fun belongsTo(item: View, row: ViewGroup): Boolean {
        var parent = item.parent
        for (depth in 0 until 8) {
            if (parent === row) return true
            parent = parent?.parent ?: return false
        }
        return false
    }
    private fun findMiCommunityIconView(item: View): ImageView? {
        var remaining = 64
        var result: ImageView? = null
        fun find(view: View, depth: Int): Boolean {
            if (--remaining < 0) return false
            if (view is ImageView && resourceEntryName(view) == "nav_item_icon") {
                if (result != null) return false
                result = view
            }
            if (view is ViewGroup && depth < 4) for (index in 0 until view.childCount) {
                if (!find(view.getChildAt(index), depth + 1)) return false
            }
            return true
        }
        return if (find(item, 0)) result else null
    }

    override fun onHostDetached() {
        miCommunityFloatingActionBaseTranslations.forEach { (view, base) ->
            if (view.translationY != base) view.translationY = base
        }
        miCommunityFloatingActionBaseTranslations.clear()
        compactActions.clear()
        webViews.clear()
        touched.clear()
        actionRoot = null
        actionRow = null
        source = null
        boundItems = emptyList()
        lastMiCommunityFabProbe = 0L
        miCommunityFabFastUntil = 0L
    }

    override fun dispose() {
        onHostDetached()
        fieldCache.clear()
        resourceNames.clear()
    }

    override fun adjustFloatingActions(host: View, source: ViewGroup?) {
        this.source = source
        if (!host.isAttachedToWindow || host.width <= 0 || host.height <= 0) return
        val root = host.rootView as? ViewGroup ?: return
        val now = SystemClock.uptimeMillis()
        val throttledProbeDue = root !== actionRoot || source !== actionRow ||
            now - lastMiCommunityFabProbe >= MI_COMMUNITY_FAB_PROBE_INTERVAL_MS
        if (!throttledProbeDue && now >= miCommunityFabFastUntil) return
        host.getLocationOnScreen(fabLocation)
        val hostTop = fabLocation[1]
        if (hostTop <= 0) return
        val density = host.resources.displayMetrics.density
        val bottomGap = ((host.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
            .coerceAtLeast((12f * density).roundToInt())
        val desiredBottom = hostTop - bottomGap
        val minimumSize = (32f * density).roundToInt()
        val maximumSize = (80f * density).roundToInt()
        val rightEdge = root.width * .68f

        // The settle window needs frame-accurate coordinates, not a new tree
        // discovery on every frame. Keep the original H5 sampling interval.
        if (throttledProbeDue) {
            lastMiCommunityFabProbe = now
            actionRoot = root
            actionRow = source
            compactActions.clear()
            webViews.clear()
            var remaining = 2048
            fun collect(view: View, depth: Int) {
                if (--remaining < 0 || view === host || view === source || view.visibility == View.GONE) return
                if (view is WebView) webViews += view
                if (view.isClickable && view.width in minimumSize..maximumSize &&
                    view.height in minimumSize..maximumSize) compactActions += view
                if (view is ViewGroup && depth < 40) for (i in 0 until view.childCount) {
                    if (remaining <= 0) break
                    collect(view.getChildAt(i), depth + 1)
                }
            }
            collect(root, 0)
        }
        touched.clear()
        for (view in compactActions) {
            if (!view.isAttachedToWindow || !view.isShown || view.rootView !== root ||
                !view.isClickable || view.width !in minimumSize..maximumSize ||
                view.height !in minimumSize..maximumSize) continue
            var node: View? = view
            while (node != null && node !== root && node.alpha > 0f) node = node.parent as? View
            if (node !== root || root.alpha <= 0f) continue
            view.getLocationOnScreen(fabLocation)
            if (fabLocation[0] + view.width / 2f < rightEdge) continue
            val base = miCommunityFloatingActionBaseTranslations[view] ?: view.translationY
            val originalBottom = fabLocation[1] + view.height - (view.translationY - base)
            if (originalBottom <= desiredBottom || originalBottom - view.height >= hostTop + host.height) continue
            val wantedTranslation = base - (originalBottom - desiredBottom)
            if (abs(view.translationY - wantedTranslation) > .5f) {
                miCommunityFloatingActionBaseTranslations[view] = base
                view.translationY = wantedTranslation
                miCommunityFabFastUntil = now + 1500L
            }
            touched += view
            var ancestor = view.parent as? ViewGroup
            for (level in 0 until 4) {
                val group = ancestor ?: break
                if (group.clipChildren) group.clipChildren = false
                if (group.clipToPadding) group.clipToPadding = false
                ancestor = group.parent as? ViewGroup
            }
        }
        miCommunityFloatingActionBaseTranslations.entries.removeAll { (view, base) ->
            if (view in touched) false else {
                if (view.translationY != base) view.translationY = base
                true
            }
        }



        // H5 sub-pages (every forum board page except the native 热搜/推荐

        // feeds) render the compose button inside the WebView DOM �?there is

        // no Android view to translate. All of them share the mifans

        // framework's #addPost id, so one script covers every current and

        // future sub-page. v197 rewrote the element's inline transform every

        // probe with the residual offset; on returning from the compose page

        // the framework re-runs its entrance animation (inline transform

        // writes each frame), so the two writers fought at probe cadence and

        // the residual math �?which assumed no pre-existing transform �?        // converged to a wrong target: the button bounced and ended

        // un-lifted. Now the script derives the transform-free layout bottom

        // by subtracting the current computed transform, computes the

        // absolute target once, and publishes it as a document-level

        // stylesheet rule. A static !important rule beats the framework's

        // per-frame inline writes (nothing to fight over) and survives

        // element re-mounts: an SPA route back re-applies the lift from the

        // first paint, before the next probe even runs. Run only on

        // throttled probes so the post-lift fast window stays native-only.

        if (!throttledProbeDue) return

        for (webView in webViews) {
            if (!webView.isShown || webView.alpha <= 0f || webView.rootView !== root) continue

            val rect = Rect()

            if (!webView.getGlobalVisibleRect(rect) || rect.height() <= 0) continue

            if (rect.bottom <= desiredBottom) continue

            val script = "(function(){try{var el=document.getElementById('addPost');" +

                "if(!el)return 'no-el';var vh=window.innerHeight;if(!vh)return 'no-vh';" +

                "var k=vh/${rect.height()},want=(${desiredBottom - rect.top})*k," +

                "r=el.getBoundingClientRect();if(r.height<=0)return 'hidden';" +

                "var cur=0;try{var t=getComputedStyle(el).transform;" +

                "if(t&&t!=='none'){if(t.indexOf('matrix3d')===0)" +

                "cur=parseFloat(t.slice(9,-1).split(',')[13]);" +

                "else if(t.indexOf('matrix')===0)" +

                "cur=parseFloat(t.slice(7,-1).split(',')[5]);}}catch(e){}" +

                "var need=want-(r.bottom-cur);" +

                "if(!isFinite(need)||need>-1){" +

                "var s0=document.getElementById('liquidtab-lift');" +

                "if(s0&&need>4){s0.parentNode.removeChild(s0);" +

                "el.style.removeProperty('transform');return 'reset'}return 'ok'}" +

                "var v=Math.round(need*10)/10," +

                "rule='#addPost{transform:translateY('+v+'px)!important}'," +

                "s=document.getElementById('liquidtab-lift');" +

                "if(!s){s=document.createElement('style');s.id='liquidtab-lift';" +

                "(document.head||document.documentElement).appendChild(s);" +

                "s.textContent=rule;el.style.removeProperty('transform');" +

                "return 'lift:'+Math.round(-need);}" +

                "if(s.textContent!==rule){s.textContent=rule;" +

                "el.style.removeProperty('transform');return 'lift:'+Math.round(-need);}" +

                "return 'ok';}catch(e){return 'err';}})()"

            runCatching {

                webView.evaluateJavascript(script) { result ->

                    if (result != null && result.startsWith("\"lift:")) {

                        XposedBridge.log("[McFabH5] addPost $result")

                    }

                }

            }

        }

    }




    private companion object {
        const val MI_COMMUNITY_FAB_PROBE_INTERVAL_MS = 160L
        const val BOTTOM_NAV_CLASS = "com.xiaomi.vipaccount.ui.widget.tab.BottomNavView"
        const val NAV_ITEM_CLASS = "com.xiaomi.vipaccount.ui.widget.tab.NavItemView"
        const val MI_COMMUNITY_ICON_SIZE_DP = 32f
        const val MI_COMMUNITY_ICON_LABEL_GAP_DP = 3f
        const val MI_COMMUNITY_CONTENT_LIFT_DP = 1.5f
        const val MI_COMMUNITY_LABEL_TEXT_SP = 11f
        const val MI_COMMUNITY_ICON_VIEWPORT = 24f
        const val MI_COMMUNITY_SOURCE_ICON_BOX_DP = 48f
        const val MI_COMMUNITY_LIVE_ICON_SCALE = 1.35f
        const val MI_COMMUNITY_SELECTED_LIGHT = 0xFF0E151C.toInt()
        const val MI_COMMUNITY_NORMAL_LIGHT = 0xFF6F7377.toInt()
        const val MI_COMMUNITY_NORMAL_DARK = 0xFFD9D9D9.toInt()
    }
}

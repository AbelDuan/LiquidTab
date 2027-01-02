package io.github.offlineglass.hook.adapters.mi_file_manager

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem as Item
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch.resourceEntryName
import io.github.offlineglass.hook.adapters.mi_navigation.onlyChild
import io.github.offlineglass.hook.adapters.mi_navigation.ready
import io.github.offlineglass.hook.glasmio.CascadingPopup
import io.github.offlineglass.hook.glasmio.CascadingPrograms
import java.lang.reflect.Modifier

internal class FileActions {
    private var window: FileWindow? = null
    private var nextProbe = 0L
    fun update(host: GlassHostLayout) {
        runCatching {
            if (window?.valid() == false) release()
            if (window == null) {
                val content = host.parent as? FrameLayout ?: return
                if (!content.ready() || !content.isShown) return
                val now = SystemClock.uptimeMillis()
                if (now < nextProbe) return
                nextProbe = now + 300
                window = FileWindow.find(host) ?: return
            }
            window?.sync()
        }.onFailure {
            release()
            nextProbe = SystemClock.uptimeMillis() + 1000
            android.util.Log.w("LiquidTabFiles", "Files window binding unavailable", it)
        }
    }
    fun release() { window?.release(); window = null; nextProbe = 0L }
}

internal class FileWindow private constructor(
    val host: GlassHostLayout, val content: FrameLayout, val page: View, val pager: ViewGroup,
    private val overlay: ViewGroup, private val header: ViewGroup, private val bar: ViewGroup,
) {
    private val contextual = id("action_context_bar")
    private val splitId = id("split_action_bar")
    private var selectionBar: ViewGroup? = null
    private var split: ViewGroup? = null
    private val selection = FileSelection(this)
    private val blur = FileTopBlur(header, pager)
    private val programs = CascadingPrograms()
    // The display-menu hooks do not participate in drawing either toolbar.
    // Install once after the first traversal, or synchronously on an earlier tap.
    private val display = lazy(LazyThreadSafetyMode.NONE) {
        runCatching { FileDisplayMenu(content.context.classLoader) }
            .onFailure { android.util.Log.w("LiquidTabFiles", "Native display menu retained", it) }.getOrNull()
    }
    private val prepareDisplay = Runnable {
        if (valid() && host.config.enabled && actions?.valid() == true) display.value
    }
    private var actions: FilePair? = null
    private var popup: CascadingPopup? = null
    private fun id(name: String) = content.resources.getIdentifier(name, "id", content.context.packageName)
    fun valid() = page.parent === content && host.parent === content && bar.parent === header && header.parent === overlay &&
        pager.isAttachedToWindow && overlay.isAttachedToWindow && header.isAttachedToWindow

    fun sync() {
        val visible = pager.isShown && header.isShown && header.ready()
        blur.sync(visible)
        if (selectionBar?.parent !== header)
            selectionBar = header.onlyChild<ViewGroup> { it.id == contextual }
        val active = selectionBar?.takeIf { visible && it.isShown && it.ready() }
        if (active != null) {
            removePair()
            if (split?.parent !== overlay) split = overlay.onlyChild<ViewGroup> { it.id == splitId }
            selection.update(active, split)
            return
        }
        selection.release()
        if (!visible || !bar.isShown || !bar.ready()) { removePair(); return }
        if (actions?.valid() == false) removePair()
        if (actions == null) {
            actions = FilePair.find(this, bar) ?: return
            programs.prepare()
            if (!display.isInitialized()) content.post(prepareDisplay)
        }
        actions?.update()
    }

    fun open(pair: FilePair, anchor: View, native: View, settings: Boolean) {
        fun current() = actions === pair && pair.valid() && native.isEnabled && host.config.enabled && valid()
        if (!current() || popup != null) return
        fun present(items: List<Item>): Boolean {
            if (items.isEmpty() || !current() || popup != null || !anchor.isAttachedToWindow) return false
            return runCatching {
                val menu = CascadingPopup(content, anchor, anchor.contentDescription.toString())
                popup = menu
                menu.show(page, pager, programs, host.isDarkGlass(), items) { if (popup === menu) close() }
                true
            }.getOrElse {
                close()
                android.util.Log.w("LiquidTabFiles", "Glasmio menu unavailable", it)
                false
            }
        }
        if (settings) {
            // The native click creates the page-specific DisplaySettingMenu.
            val controller = display.value
            if (controller != null) controller.open(native, ::current, ::present) else native.performClick()
        } else {
            if (display.isInitialized()) display.value?.cancel()
            val items = runCatching { pair.overflow(::current) }
                .onFailure { android.util.Log.w("LiquidTabFiles", "Overflow menu contract", it) }.getOrNull()
            if (items == null || !present(items)) native.performClick()
        }
    }

    private fun close() { val old = popup; popup = null; old?.dispose() }
    private fun removePair() {
        val old = actions ?: return
        actions = null
        content.removeCallbacks(prepareDisplay)
        if (display.isInitialized()) display.value?.cancel()
        close()
        old.release()
    }
    fun release() {
        removePair()
        selection.release()
        blur.release()
        if (display.isInitialized()) display.value?.release()
    }

    companion object {
        fun find(host: GlassHostLayout): FileWindow? {
            val content = host.parent as? FrameLayout ?: return null
            fun id(name: String) = content.resources.getIdentifier(name, "id", content.context.packageName)
            val main = content.findViewById<ViewGroup>(id("file_explorer_main")) ?: return null
            val pager = main.findViewById<ViewGroup>(id("vp_fragments")) ?: return null
            val overlay = main.parent?.parent as? ViewGroup ?: return null
            val header = overlay.findViewById<ViewGroup>(id("action_bar_container")) ?: return null
            val bar = header.findViewById<ViewGroup>(id("action_bar")) ?: return null
            if (header.parent !== overlay || bar.parent !== header) return null
            var page: View = overlay
            while (page.parent !== content) page = page.parent as? View ?: return null
            return FileWindow(host, content, page, pager, overlay, header, bar)
        }
    }
}

/** One optical surface, two independent anchors. Neither icon opens a chooser. */
internal class FilePair private constructor(
    page: FileWindow, private val row: ViewGroup, private val primary: ViewGroup,
    private val more: ViewGroup, private val image: ImageView,
) : FilePlate(page, row) {
    private val accessibility = row.importantForAccessibility
    private val primaryLabel = primary.contentDescription?.takeIf { it.isNotBlank() } ?: "功能设置"
    // The MIUIX item may supply a drawable without ConstantState. Draw the
    // bound ImageView at its native size, retaining its matrix, tint and
    // callback. Only the ancestor menu row is transparent, not the icon.
    private val first = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            if (image.parent !== primary || !image.ready()) return
            val saved = canvas.save()
            try {
                canvas.translate((width - image.width) * .5f, (height - image.height) * .5f)
                image.draw(canvas)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }.apply {
        contentDescription = primaryLabel
        isFocusable = true
        setOnClickListener { page.open(this@FilePair, this, primary, true) }
    }
    private val dots = object : View(context) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            paint.color = if (page.host.isDarkGlass()) Color.WHITE else Color.BLACK
            paint.alpha = if (isPressed) 120 else 235
            for (i in -1..1) canvas.drawCircle(width * (.5f + i * .146f), height * .5f, height * .04f, paint)
        }
    }.apply {
        contentDescription = more.contentDescription?.takeIf { it.isNotBlank() } ?: "更多"
        isFocusable = true
        setOnClickListener { page.open(this@FilePair, this, more, false) }
    }
    private var original: android.graphics.drawable.Drawable? = null
    private var iconState = 0
    private var night: Boolean? = null
    private val menuField by lazy {
        generateSequence<Class<*>>(row.javaClass) { it.superclass }.take(5)
            .flatMap { it.declaredFields.asSequence() }
            .singleOrNull { !Modifier.isStatic(it.modifiers) && Menu::class.java.isAssignableFrom(it.type) }
            ?.apply { isAccessible = true }
    }

    init {
        addView(first, LayoutParams(1, 1))
        addView(dots, LayoutParams(1, 1))
    }
    fun valid() = row.isShown && row.ready() && row.childCount == 2 && image.parent === primary &&
        primary.parent === row && more.parent === row && primary.ready() && more.ready() &&
        image.ready() && image.drawable != null

    fun update() {
        val dark = page.host.isDarkGlass()
        val drawable = image.drawable
        val state = ((image.drawableState.contentHashCode() * 31 + (drawable?.level ?: 0)) * 31 +
            image.width) * 31 + image.height
        if (night != dark || original !== drawable || iconState != state) {
            night = dark
            original = drawable
            iconState = state
            first.invalidate()
            dots.invalidate()
        }
        fun slot(button: View, native: View, left: Int, right: Int) {
            val params = button.layoutParams as LayoutParams
            if (params.width != right - left || params.height != row.height || params.leftMargin != left) {
                params.width = right - left
                params.height = row.height
                params.leftMargin = left
                params.gravity = android.view.Gravity.LEFT
                button.layoutParams = params
            }
            button.isEnabled = native.isEnabled
        }
        val mid = row.width / 2
        val reversed = primary.left > more.left
        slot(first, primary, if (reversed) mid else 0, if (reversed) row.width else mid)
        slot(dots, more, if (reversed) 0 else mid, if (reversed) mid else row.width)
        if (row.importantForAccessibility != IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            row.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        sync()
    }
    override fun release() {
        row.importantForAccessibility = accessibility
        super.release()
    }

    fun overflow(current: () -> Boolean): List<Item>? {
        val menu = menuField?.get(row) as? Menu ?: return null
        val entries = menu.javaClass.getMethod("getNonActionItems").invoke(menu) as? List<*> ?: return null
        if (entries.size !in 1..32) return null
        val shown = entries.filterIsInstance<MenuItem>().filter { it.isVisible }
        if (shown.isEmpty() || shown.any { it.title.isNullOrBlank() || it.itemId <= 0 ||
                it.hasSubMenu() || menu.findItem(it.itemId) !== it }) return null
        return shown.map { item ->
            val id = item.itemId
            Item(item.title.toString(), enabled = item.isEnabled, checked = if (item.isCheckable) item.isChecked else null,
                onClick = {
                    if (current() && menuField?.get(row) === menu && menu.findItem(id) === item &&
                        item.isEnabled && item.isVisible) menu.performIdentifierAction(id, 0)
                })
        }
    }
    companion object {
        fun find(page: FileWindow, bar: ViewGroup): FilePair? {
            val row = bar.onlyChild<ViewGroup> { child ->
                child.ready() && child.childCount == 2 &&
                    child.onlyChild<ViewGroup> { resourceEntryName(it) == "more" } != null
            } ?: return null
            val more = row.onlyChild<ViewGroup> { resourceEntryName(it) == "more" } ?: return null
            val first = row.onlyChild<ViewGroup> { it !== more } ?: return null
            fun icon(v: ViewGroup) = v.onlyChild<ImageView> {
                resourceEntryName(it) == "action_menu_item_child_icon" && it.drawable != null
            }
            if (!first.isClickable || !more.isClickable || icon(more) == null) return null
            return FilePair(page, row, first, more, icon(first) ?: return null).takeIf { it.valid() }
        }
    }
}

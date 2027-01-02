package io.github.offlineglass.hook.adapters.douyin

import android.app.Activity
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** The photo detail has its own window. Do not run the IM or homepage bar logic on it. */
internal object DouyinPhotoPage {
    private val owners = WeakHashMap<View, WeakReference<Session>>()

    fun watch(activity: Activity, root: View): Boolean {
        if (!activity.javaClass.name.contains(".photos.detail.")) return false
        if (owners[root]?.get() == null) {
            val session = Session(activity.window, root)
            owners[root] = WeakReference(session)
            root.addOnAttachStateChangeListener(session)
            session.start()
        }
        return true
    }

    fun touch(root: View, event: MotionEvent) = owners[root]?.get()?.chrome?.touch(event)

    fun firstLayout(root: View) {
        owners[root]?.get()?.let { session ->
            session.start()
            if (session.chrome == null) session.onPreDraw()
        }
    }

    @Suppress("DEPRECATION")
    private class Session(val window: Window, val root: View) :
        ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        var chrome: DouyinPhotoChrome? = null
        private var binding: PhotoBinding? = null
        private var observer: ViewTreeObserver? = null
        private var original: WindowState? = null
        private var lastProbe = 0L
        private var lastDescription = 0L
        private var layout = true
        private var retryAfter = 0L
        private var lastStatus = ""
        private var reports = 0
        private var stage = "attach"
        private fun status(value: String) {
            if (value == lastStatus || reports >= 8) return
            reports++
            lastStatus = value
            val message = "pid=${android.os.Process.myPid()} time=${System.currentTimeMillis()} stage=$value"
            val app = root.context.applicationContext
            HookConfigReader.onStartupWorker {
                runCatching {
                    java.io.File(app.getExternalFilesDir(null), "dy_photo_binding_status.txt").writeText(message)
                }
            }
        }
        private val pkg = root.context.packageName
        private var config = HookConfigReader.cachedSnapshot(pkg) ?: HookConfigReader.read(root.context, pkg)

        private class WindowState(window: Window, root: View) {
            val flags = root.systemUiVisibility
            val nav = window.navigationBarColor
            val status = window.statusBarColor
            val contrast = window.isNavigationBarContrastEnforced
            val divider = window.navigationBarDividerColor
        }

        fun start() {
            if (!root.isAttachedToWindow || observer === root.viewTreeObserver) return
            observer = root.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(this)
                it.addOnPreDrawListener(this)
            }
            status("observing")
        }

        private fun edge() {
            if (original == null) original = WindowState(window, root)
            val flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (root.systemUiVisibility and flags != flags) root.systemUiVisibility = root.systemUiVisibility or flags
            if (window.navigationBarColor != Color.TRANSPARENT) window.navigationBarColor = Color.TRANSPARENT
            if (window.statusBarColor != Color.TRANSPARENT) window.statusBarColor = Color.TRANSPARENT
            if (window.isNavigationBarContrastEnforced) window.isNavigationBarContrastEnforced = false
            if (window.navigationBarDividerColor != Color.TRANSPARENT) window.navigationBarDividerColor = Color.TRANSPARENT
        }

        private fun restore() {
            chrome?.close()
            chrome = null
            binding = null
            original?.let {
                val mask = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                root.systemUiVisibility = (root.systemUiVisibility and mask.inv()) or (it.flags and mask)
                window.navigationBarColor = it.nav
                window.statusBarColor = it.status
                window.isNavigationBarContrastEnforced = it.contrast
                window.navigationBarDividerColor = it.divider
            }
            original = null
        }

        override fun onGlobalLayout() { layout = true }

        override fun onPreDraw(): Boolean {
            if (!root.isShown || root.width == 0 || android.os.SystemClock.uptimeMillis() < retryAfter) return true
            try {
                stage = "config"
                val next = HookConfigReader.cachedSnapshot(pkg)
                if (next != null && config !== next) {
                    config = next
                    layout = true
                }
                if (!config.enabled) {
                    if (original != null) restore()
                    status("disabled")
                    return true
                }
                if (binding?.valid() == false) {
                    chrome?.close()
                    chrome = null
                    binding = null
                    lastProbe = 0L
                    layout = true
                }
                if (binding == null) {
                    if (!layout && root.drawingTime - lastProbe < 400L) return true
                    lastProbe = root.drawingTime
                    layout = false
                    stage = "discover"
                    val b = PhotoBinding.find(root) ?: run {
                        if (lastDescription == 0L || lastProbe - lastDescription >= 2000L) {
                            lastDescription = lastProbe
                            status("missing " + PhotoBinding.describe(root))
                        }
                        return true
                    }
                    binding = b
                    stage = "window"
                    edge()
                    stage = "construct"
                    chrome = DouyinPhotoChrome(b, config)
                    layout = true
                }
                if (layout) edge()
                val changed = layout
                layout = false
                stage = "layout"
                chrome?.update(config, changed)
                if (changed) status("bound " + chrome?.bounds())
            } catch (e: Exception) {
                status("error $stage ${e.javaClass.simpleName} " +
                    e.stackTrace.filter { it.className.contains("DouyinPhoto") }.take(3).joinToString())
                retryAfter = android.os.SystemClock.uptimeMillis() + 3000L
                runCatching { restore() }
                android.util.Log.w("OfflineGlassDouyin", "Photo chrome unavailable", e)
            }
            return true
        }

        override fun onViewAttachedToWindow(v: View) = start()
        override fun onViewDetachedFromWindow(v: View) {
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(this)
                it.removeOnPreDrawListener(this)
            }
            observer = null
            // ViewGroup is still traversing its children during detach.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!root.isAttachedToWindow) {
                    root.removeOnAttachStateChangeListener(this)
                    owners.remove(root)
                    chrome?.close()
                    chrome = null
                    binding = null
                }
            }
        }
    }
}

internal fun ViewGroup.photoChildren() = (0 until childCount).asSequence().map { getChildAt(it) }
    .filterNot { it is AdapterOwnedOverlay }

private fun View.branch(depth: Int, limit: Int): Sequence<View> = sequence {
    val queue = ArrayDeque<View>()
    queue.add(this@branch)
    var remaining = limit
    repeat(depth + 1) {
        repeat(queue.size) {
            val view = queue.removeFirst()
            yield(view)
            if (view is ViewGroup && view.visibility != View.GONE) {
                for (child in view.photoChildren()) {
                    if (remaining <= 0) break
                    queue.add(child)
                    remaining--
                }
            }
        }
    }
}

/** Both native header states are siblings. The footer is a separate Compose subtree
 * with a real Android editor, outside the vertical scrolling coordinator. */
internal class PhotoBinding(
    val page: FrameLayout, val column: LinearLayout, val header: ViewGroup, val row: ViewGroup,
    val back: ImageView, val search: ImageView, val author: ViewGroup, val name: TextView,
    val body: ViewGroup, val footer: ViewGroup, val editor: EditText,
) {
    class Switch(val group: ViewGroup, val first: TextView, val second: TextView) {
        val marker = group.photoChildren().singleOrNull { it.javaClass == View::class.java &&
            it.height in 1..(group.height / 8) && it.width > 0 && !it.isClickable }
        val alpha = marker?.alpha
        fun restore() { if (alpha != null) marker?.alpha = alpha }
    }
    var switcher: Switch? = null
        private set

    // Some articles use a single inline comment list. Others attach a second tab later.
    // Neither a pager nor a clickable pair is a prerequisite for the rest of the page.
    fun refreshSwitch() {
        val group = row.photoChildren().filterIsInstance<ViewGroup>().singleOrNull {
            it !== author && it.photoChildren().count { v -> v is TextView && v.isClickable && v.width > 0 } == 2
        }
        val texts = group?.photoChildren()?.filterIsInstance<TextView>()
            ?.filter { it.isClickable && it.width > 0 }?.sortedBy { it.left }?.toList()
        val old = switcher
        if (old != null && texts != null && old.group === group && old.first === texts.first() &&
            old.second === texts.last() && old.marker?.parent === group) return
        old?.restore()
        switcher = if (group != null && texts != null && texts.first().right <= texts.last().left)
            Switch(group, texts.first(), texts.last()) else null
    }

    fun valid() = page.isAttachedToWindow && column.parent === page && header.parent === column &&
        body.parent === column && row.parent === header &&
        back.parent === row && search.parent === row && author.parent === row && name.parent === author &&
        footer.parent === page && editor.isAttachedToWindow && ownsEditor()

    private fun ownsEditor(): Boolean {
        var view = editor.parent
        repeat(9) {
            if (view === footer) return true
            view = view?.parent ?: return false
        }
        return false
    }

    fun repeatedInputs(): List<View> = body.branch(5, 80).filterIsInstance<ViewGroup>().mapNotNull { row ->
        if (row.visibility == View.GONE || row.width != body.width || row.height !in 1..(header.height * 2) ||
            row.photoChildren().none { it is ImageView }) return@mapNotNull null
        val editorRow = row.photoChildren().filterIsInstance<ViewGroup>().singleOrNull { group ->
            group.photoChildren().any { it is EditText } && group.photoChildren().count { it is ImageView } >= 2
        } ?: return@mapNotNull null
        if (editorRow.visibility == View.GONE) return@mapNotNull null
        val wrapper = row.parent as? ViewGroup
        val list = wrapper?.parent as? LinearLayout
        if (wrapper != null && wrapper.childCount == 1 && list != null && list.childCount >= 2 &&
            list.getChildAt(0) === wrapper && list.orientation == LinearLayout.VERTICAL) wrapper else row
    }.toList()

    fun inlineComments(): FrameLayout? = body.photoChildren().filterIsInstance<FrameLayout>()
        .filter { it.isShown && it.width == body.width && it.height == body.height }
        .flatMap { it.photoChildren() }.filterIsInstance<FrameLayout>().singleOrNull {
            it.isShown && it.width == body.width && it.top == 0 &&
                it.branch(4, 12).any { v -> v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView" }
        }

    companion object {
        fun describe(root: View): String = root.branch(13, 160).filterIsInstance<LinearLayout>()
            .filter { it.parent is FrameLayout && it.height >= root.height / 2 }.take(4)
            .joinToString { column ->
                val page = column.parent as FrameLayout
                val parts = column.photoChildren().filterIsInstance<ViewGroup>().take(4).joinToString { group ->
                    val actions = group.photoChildren().filterIsInstance<ViewGroup>().take(4)
                        .map { child -> child.photoChildren().count { it is ImageView && it.isClickable } }
                    "${group.width}x${group.height}/${actions.toList()}"
                }
                val inputs = page.photoChildren().filterIsInstance<ViewGroup>()
                    .filter { it !== column && it.isShown && it.top > page.height / 2 }
                    .take(3).map { it.branch(8, 40).count { v -> v is EditText && v.isShown } }
                "${column.width}x${column.height} parts=$parts inputs=${inputs.toList()}"
            }
        fun find(root: View): PhotoBinding? = root.branch(13, 160)
            .filterIsInstance<LinearLayout>()
            .filter { it.orientation == LinearLayout.VERTICAL && it.isShown && it.width > 0 &&
                it.height >= root.height / 2 && it.parent is FrameLayout && it.childCount in 2..8 }
            .mapNotNull { bind(it) }.singleOrNull()

        private fun bind(column: LinearLayout): PhotoBinding? {
            val page = column.parent as FrameLayout
            val groups = column.photoChildren().filterIsInstance<ViewGroup>().toList()
            val body = groups.singleOrNull { it.height > column.height / 2 } ?: return null
            val header = groups.singleOrNull { it.height in 1..(column.height / 4) &&
                it.bottom <= body.top && it.width == column.width } ?: return null
            val row = header.photoChildren().filterIsInstance<ViewGroup>().singleOrNull { group ->
                group.photoChildren().count { it is ImageView && it.isClickable } == 2
            } ?: return null
            val actions = row.photoChildren().filterIsInstance<ImageView>().filter { it.isClickable }.sortedBy { it.left }.toList()
            if (actions.first().right >= actions.last().left) return null
            val middle = row.photoChildren().filterIsInstance<ViewGroup>().toList()
            val author = middle.singleOrNull { it.photoChildren().any { v -> v is ImageView } &&
                it.photoChildren().count { v -> v is TextView } == 1 } ?: return null
            val footer = page.photoChildren().filterIsInstance<ViewGroup>().singleOrNull {
                it !== column && it.isShown && it.top > page.height / 2 && it.height in 1..(page.height / 4) &&
                    it.branch(3, 12).any { v -> v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView" }
            } ?: return null
            val editor = footer.branch(8, 40).filterIsInstance<EditText>().singleOrNull { it.isShown } ?: return null
            return PhotoBinding(page, column, header, row, actions.first(), actions.last(), author,
                author.photoChildren().filterIsInstance<TextView>().single(), body, footer, editor)
                .also { it.refreshSwitch() }
        }
    }
}

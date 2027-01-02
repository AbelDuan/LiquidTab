package io.github.offlineglass.hook.adapters.zhihu

import android.app.Activity
import android.graphics.Color
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.*
import android.widget.*
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import io.github.offlineglass.hook.glasmio.statusStripHeight
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Separate activities in the manifest. Only a verified native editor or a
 * verified React result strip may take ownership of the corresponding page. */
internal object ZhihuSearchPage {
    const val PACKAGE = "com.zhihu.android"
    const val TAG = "LiquidTabZhSearch"
    private val sessions = WeakHashMap<Activity, Session>()

    fun install() {
        for (method in listOf("onPostResume", "onStop", "onDestroy")) {
            XposedBridge.hookAllMethods(Activity::class.java, method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    if (activity.packageName != PACKAGE) return
                    when (method) {
                        "onDestroy" -> sessions.remove(activity)?.destroy()
                        "onStop" -> sessions[activity]?.stop()
                        else -> {
                            val result = when (activity.componentName?.className) {
                                "$PACKAGE.app.SearchActivity" -> false
                                "$PACKAGE.app.SearchResultActivity" -> true
                                else -> return
                            }
                            val host = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
                            if (sessions[activity]?.host !== host) sessions.remove(activity)?.destroy()
                            val session = sessions.getOrPut(activity) { Session(host, result, activity.window) }
                            session.start(HookConfigReader.cachedSnapshot(PACKAGE) ?: HookConfigReader.startupSnapshot(PACKAGE))
                            HookConfigReader.readFreshAsync(activity, PACKAGE) {
                                if (it != null && sessions[activity] === session) session.configure(it)
                            }
                        }
                    }
                }
            })
        }
        XposedBridge.hookAllMethods(Activity::class.java, "dispatchTouchEvent", object : XC_MethodHook() {
            private var cancel: MotionEvent? = null
            override fun beforeHookedMethod(param: MethodHookParam) {
                val session = sessions[param.thisObject as? Activity] ?: return
                val event = param.args.firstOrNull() as? MotionEvent ?: return
                if (session.touch(event)) {
                    // React saw DOWN. Finish its responder sequence without also
                    // opening the sheet behind the cascading menu.
                    cancel = MotionEvent.obtain(event).also {
                        it.action = MotionEvent.ACTION_CANCEL
                        param.args[0] = it
                    }
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val copy = cancel ?: return
                if (param.args[0] === copy) {
                    cancel = null
                    copy.recycle()
                }
            }
        })
    }

    fun configChanged(config: GlassConfig) {
        Handler(Looper.getMainLooper()).post { sessions.values.toList().forEach { it.configure(config) } }
    }

    private class Session(val host: ViewGroup, val result: Boolean, window: Window) :
        ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener {
        private val ids = SearchIds(host)
        private val bottom = ZhihuSearchBottom(host, window, ids)
        private var config: GlassConfig? = null
        private var binding: SearchBinding? = null
        private var observer: ViewTreeObserver? = null
        private var active = false
        private var nextProbe = 0L
        private var retries = 0
        private var problem = ""
        private val probe = Runnable { nextProbe = 0; onGlobalLayout() }
        private val slop = ViewConfiguration.get(host.context).scaledTouchSlop
        private var x = 0f
        private var y = 0f
        private var pressed: ZhihuSearchGlass? = null

        fun start(snapshot: GlassConfig?) {
            active = true
            (snapshot ?: config)?.let { configure(it) }
        }

        fun configure(next: GlassConfig) {
            config = if (next.glassmioEnabled) next else next.copy(glassmioEnabled = true)
            if (!next.enabled) {
                unlisten()
                clear()
                return
            }
            if (!active) return
            if (observer !== host.viewTreeObserver) {
                unlisten()
                observer = host.viewTreeObserver.also {
                    it.addOnGlobalLayoutListener(this)
                    it.addOnPreDrawListener(this)
                }
            }
            binding?.let {
                it.style.config = config!!
                it.invalidate()
            }
            retries = 0
            nextProbe = 0
            onGlobalLayout()
        }

        private fun unlisten() {
            host.removeCallbacks(probe)
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(this)
                it.removeOnPreDrawListener(this)
            }
            observer = null
        }

        private fun clear() {
            bottom.release()
            pressed?.reset()
            pressed = null
            binding?.release()
            binding = null
        }

        fun stop() {
            active = false
            unlisten()
            bottom.release()
            pressed?.reset()
            pressed = null
            binding?.pause()
        }

        fun destroy() { stop(); clear() }

        private fun report(message: String) {
            if (problem != message) Log.w(TAG, message)
            problem = message
        }

        override fun onGlobalLayout() {
            val current = config?.takeIf { it.enabled && active } ?: return
            if (host.width <= 0 || host.height <= 0 || !host.isAttachedToWindow) return
            runCatching {
                val old = binding
                if (old == null || !old.valid()) {
                    val now = SystemClock.uptimeMillis()
                    if (now < nextProbe) return
                    val owner = ids.contentRoot()
                    fun resolve() = owner?.let {
                        if (result) SearchResult.bind(it, current) else SearchInput.bind(ids, it, current)
                    }
                    val next = resolve()
                    if (next == null) {
                        nextProbe = now + 160L
                        if (retries++ < 5) {
                            host.removeCallbacks(probe)
                            host.postDelayed(probe, 165L)
                        } else report(if (result) "Missing or ambiguous React search header, tabs or feed"
                            else "Missing or ambiguous native editor and search actions")
                        return
                    }
                    host.removeCallbacks(probe)
                    // A partial React rebuild can retain the previous back
                    // action and plate. Snapshot them only after relinquishing
                    // the old decoration, in the same traversal.
                    binding = if (old == null) next else {
                        clear()
                        resolve() ?: return
                    }
                    problem = ""
                    nextProbe = 0
                    retries = 0
                    Log.i(TAG, if (result) "Bound result header and categories" else "Bound native search editor")
                }
                binding?.let { page ->
                    page.layout()
                    bottom.update(page.scrollOwner)
                }
            }.onFailure { report("Search layout failed: ${it.javaClass.simpleName} ${it.message}") }
        }

        override fun onPreDraw(): Boolean {
            val page = binding
            if (page != null && !page.valid()) {
                if (SystemClock.uptimeMillis() >= nextProbe) onGlobalLayout()
            } else if (page != null && page.header.isShown) {
                runCatching {
                    val previous = page.scrollOwner
                    page.prepare()
                    if (page.scrollOwner !== previous) bottom.attach(page.scrollOwner)
                }.onFailure { report("Search scene failed: ${it.javaClass.simpleName}") }
            }
            return true
        }

        fun touch(event: MotionEvent): Boolean {
            val page = binding as? SearchResult
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pressed?.reset()
                x = event.x
                y = event.y
                pressed = binding?.takeIf { active && it.valid() }?.press(x, y)
                page?.filters?.down(event, pressed != null)
                return false
            }
            val plate = pressed ?: return false
            if (event.actionMasked == MotionEvent.ACTION_MOVE && abs(event.x - x) <= slop &&
                abs(event.y - y) <= slop) return false
            plate.up()
            pressed = null
            return event.actionMasked == MotionEvent.ACTION_UP && abs(event.x - x) <= slop &&
                abs(event.y - y) <= slop && active && page != null && page.valid() && page.openMenu(event)
        }
    }
}

internal class SearchIds(private val host: ViewGroup) {
    private val ids = HashMap<String, Int>()
    fun id(name: String) = ids.getOrPut(name) {
        host.resources.getIdentifier(name, "id", ZhihuSearchPage.PACKAGE).takeIf { it != 0 } ?: View.NO_ID
    }
    fun contentRoot() = host.findViewById<ViewGroup>(id("fragment_container"))
}

internal fun ViewGroup.direct(id: Int): View? {
    if (id == View.NO_ID || childCount > 32) return null
    var match: View? = null
    for (i in 0 until childCount) {
        val v = getChildAt(i)
        if (v.id == id) {
            if (match != null) return null
            match = v
        }
    }
    return match
}

internal abstract class SearchBinding(
    val header: ViewGroup, val label: TextView, config: GlassConfig, project: Boolean,
) {
    val style = ZhihuSearchStyle(config)
    val main = ZhihuSearchGlass(header, style, project = project)
    protected val first = RectF()
    protected val second = RectF()
    protected val pos = IntArray(2)
    private val cleared = LinkedHashMap<View, android.graphics.drawable.Drawable?>()
    private val density = header.resources.displayMetrics.density
    private var firstSceneAttempts = 0
    var scrollOwner: ViewGroup? = null
        private set
    protected fun dp(n: Int) = (density * n).roundToInt()
    abstract fun valid(): Boolean
    abstract fun layout()
    abstract fun press(x: Float, y: Float): ZhihuSearchGlass?
    abstract fun bandBottom(): Int

    @Suppress("DEPRECATION")
    protected fun transparent(view: View) {
        val background = view.background ?: return
        cleared[view] = background
        view.setBackgroundDrawable(null)
    }

    @Suppress("DEPRECATION")
    protected fun restoreBackgrounds() {
        cleared.forEach { (v, background) -> if (v.background == null) v.setBackgroundDrawable(background) }
        cleared.clear()
    }

    protected fun source(content: ViewGroup?, scroll: ViewGroup?) {
        scrollOwner = scroll
        if (style.scene?.content !== content) {
            style.scene?.release()
            firstSceneAttempts = 0
            style.scene = content?.let { ZhihuSearchScene(it) }
            invalidate()
        }
        if (scroll != null) style.scene?.live?.observeList(scroll)
    }

    open fun prepare() {
        val dark = Color.luminance(label.currentTextColor) > .45f
        if (dark != style.dark) {
            style.dark = dark
            invalidate()
        }
        val scene = style.scene ?: return
        val root = header.rootView
        val config = style.config
        if (scene.prepare(root.width, bandBottom() + dp(24), statusStripHeight(root, 0),
                dark, config.topGradientBlurEnabled && config.liquidGlassEnabled && !config.solidBarEnabled)) {
            invalidate()
        } else if (scene.serial == 0L && firstSceneAttempts++ < 3) {
            header.postInvalidateOnAnimation()
        }
    }

    open fun invalidate() = header.invalidate()
    open fun pause() { source(null, null) }

    @Suppress("DEPRECATION")
    open fun release() {
        main.release()
        pause()
        restoreBackgrounds()
    }
}

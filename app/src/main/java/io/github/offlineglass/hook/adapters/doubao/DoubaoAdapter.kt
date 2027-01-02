package io.github.offlineglass.hook.adapters.doubao

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.adapters.TargetAdapter
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object DoubaoAdapter : TargetAdapter {
    override val key = targetSpec.key
    // The horizontal action chips are commands, never navigation tabs.
    override val ownsNavigationFinding = true
    override val recheckNavigationBindingOnLayout = true
    private val sessions = WeakHashMap<View, WeakReference<DoubaoChat>>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var latest: GlassConfig? = null
    private var listening = false
    private var nextSyncAt = 0L

    override fun pushedConfig() = latest

    override fun acceptPushedConfig(config: GlassConfig): Boolean {
        if (latest == config) return true
        latest = config
        main.post {
            if (latest == config) sessions.values.forEach { it.get()?.update(config) }
        }
        return true
    }

    // The chat has no shared navigation host to receive slider previews.
    private fun listen(app: Context) {
        if (listening) return
        val pkg = targetSpec.packageName
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val bundle = intent.extras ?: return
                if (bundle.getString(ConfigContract.KEY_PACKAGE) != pkg) return
                HookConfigReader.acceptPushedConfig(pkg, GlassConfig.fromBundle(bundle),
                    revision = bundle.getLong(ConfigContract.KEY_REVISION, -1L))
            }
        }, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE), ConfigContract.CONFIG_SYNC_PERMISSION,
            null, Context.RECEIVER_EXPORTED)
        listening = true
        nextSyncAt = android.os.SystemClock.uptimeMillis() + 5_000L
        HookConfigReader.requestConfigSync(app, pkg)
    }

    override fun beforeNavigationScan(activity: Activity) {
        listen(activity.applicationContext)
        val decor = activity.window.decorView as? ViewGroup ?: return
        val old = sessions[decor]?.get()
        val now = android.os.SystemClock.uptimeMillis()
        if (now >= nextSyncAt) {
            nextSyncAt = now + 5_000L
            HookConfigReader.requestConfigSync(activity, targetSpec.packageName)
        }
        val config = latest ?: HookConfigReader.cachedSnapshot(targetSpec.packageName)
            ?: HookConfigReader.read(activity, targetSpec.packageName)
        if (old != null && old.current()) {
            old.update(config)
            return
        }
        old?.close()
        sessions.remove(decor)
        if (!config.enabled) return
        val binding = ChatViews.resolve(decor) ?: return
        val session = DoubaoChat(binding, config)
        sessions[decor] = WeakReference(session)
        session.start()
    }
}

internal class ChatViews(
    val root: ViewGroup, val viewport: FrameLayout, val messages: FrameLayout,
    val list: ViewGroup, val input: FrameLayout, val delegate: ViewGroup,
    val panel: ViewGroup, val area: ViewGroup, val editor: EditText,
    val title: FrameLayout, val bar: ViewGroup, val middle: ViewGroup,
    val left: List<View>, val right: List<View>, val masks: List<View>,
    val chips: ViewGroup?, val drawer: View?,
) {
    fun valid() = root.isAttachedToWindow && root.isShown &&
        viewport.parent === root && messages.parent === viewport &&
        (list.parent as? View)?.parent === messages &&
        input.parent === root && delegate.parent === input && panel.parent === delegate &&
        area.parent === panel && editor.parent === area &&
        (chips == null || (chips.parent as? View)?.parent === delegate) &&
        (drawer == null || drawer.parent === root) &&
        title.parent === root && bar.parent === title && middle.parent === bar &&
        left.all { it.parent === bar } && right.all { it.parent === bar }

    companion object {
        // Match semantic resources only within their verified direct owner. Duplicate
        // message-level title_container nodes must not be mistaken for the toolbar.
        private fun View.named(name: String) = id > 0 &&
            runCatching { resources.getResourceEntryName(id) == name }.getOrDefault(false)

        private fun ViewGroup.child(name: String): View? {
            var found: View? = null
            for (i in 0 until childCount) {
                val v = getChildAt(i)
                if (!v.named(name)) continue
                if (found != null) return null
                found = v
            }
            return found
        }

        fun resolve(decor: ViewGroup): ChatViews? {
            val id = decor.resources.getIdentifier("chat_root", "id", targetSpec.packageName)
            if (id == 0) return null
            var match: ChatViews? = null
            var budget = 384
            fun visit(group: ViewGroup, depth: Int) {
                if (--budget < 0 || depth > 22 || group.visibility != View.VISIBLE) return
                if (group.id == id) {
                    val views = bind(group) ?: return
                    if (match != null) budget = -1 else match = views
                    return
                }
                for (i in 0 until group.childCount) {
                    if (budget < 0) break
                    visit(group.getChildAt(i) as? ViewGroup ?: continue, depth + 1)
                }
            }
            visit(decor, 0)
            return match.takeIf { budget >= 0 }
        }

        private fun bind(root: ViewGroup): ChatViews? {
            val viewport = root.child("message_list_parent") as? FrameLayout ?: return null
            val messages = viewport.child("message_list_sub_parent") as? FrameLayout ?: return null
            if (messages.layoutParams !is FrameLayout.LayoutParams ||
                messages.layoutParams.height != ViewGroup.LayoutParams.MATCH_PARENT) return null
            val nested = messages.child("aweme_container") as? ViewGroup ?: return null
            val list = nested.child("message_list") as? ViewGroup ?: return null
            val input = root.child("input") as? FrameLayout ?: return null
            val delegate = input.child("input_delegate") as? ViewGroup ?: return null
            val panel = delegate.child("input_area_container") as? ViewGroup ?: return null
            val area = panel.child("input_area") as? ViewGroup ?: return null
            val editor = area.child("input_text") as? EditText ?: return null
            if (area.child("action_area") !is ViewGroup) return null
            val title = root.child("title_container") as? FrameLayout ?: return null
            val bar = (0 until title.childCount).mapNotNull { title.getChildAt(it) as? ViewGroup }
                .singleOrNull { it.visibility == View.VISIBLE && it.child("main_container") != null } ?: return null
            val middle = bar.child("main_container") as? ViewGroup ?: return null
            if (middle.child("title") == null) return null
            val left = listOfNotNull(bar.child("back_icon"), bar.child("larus_chat_top_left_create_new_cvs"))
            val right = listOfNotNull(bar.child("real_time_call_ic_container"), bar.child("tts_container"))
            val chips = delegate.child("action_bar_container") as? ViewGroup
            val masks = listOfNotNull(bar, delegate, panel, area, root.child("splitter"),
                chips, chips?.child("mask_container"))
            return ChatViews(root, viewport, messages, list, input, delegate, panel, area,
                editor, title, bar, middle, left, right, masks,
                chips?.child("action_bar") as? ViewGroup, root.child("bottom_layout")).takeIf { it.valid() }
        }
    }
}

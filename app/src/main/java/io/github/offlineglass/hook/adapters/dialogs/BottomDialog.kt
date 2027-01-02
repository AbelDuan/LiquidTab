package io.github.offlineglass.hook.adapters.dialogs

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.view.OneShotPreDrawListener
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.util.WeakHashMap

internal interface DialogViews {
    val root: ViewGroup
    val panel: ViewGroup
    val buttons: ViewGroup
    fun current(decor: View): Boolean
    fun ready(): Boolean = true
}

/** MIUIX uses a separate application window over a transparent activity. */
internal class BottomDialog(
    private val owner: String,
    private val tag: String,
    private val resolve: (ViewGroup) -> DialogViews?,
    private val onApplication: (Application) -> Unit = {},
) {
    private val observed = WeakHashMap<View, Unit>()
    private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            XposedBridge.hookMethod(attach, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val app = param.thisObject as? Application ?: return
                    if (app.packageName != owner || Application.getProcessName() != owner) return
                    // Prime the signed, revisioned mirror while the app inflates. No provider
                    // request for unrelated windows, and no IPC or disk read during layout.
                    HookConfigReader.onStartupWorker { HookConfigReader.primeStartupSnapshot(owner) }
                    runCatching { onApplication(app) }
                        .onFailure { Log.w(tag, "Application listener unavailable", it) }
                    runCatching { observeWindows(app) }
                        .onFailure { Log.w(tag, "Application window listener unavailable", it) }
                }
            })
            installed = true
        }.onFailure { Log.w(tag, "Application lifecycle unavailable", it) }
    }

    private fun observeWindows(app: Application) {
        // MIUIX can submit the decor independently of android.app.Dialog.show().
        // Resolve the real WindowManager implementation once in this process.
        val manager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val add = manager.javaClass.getMethod("addView", View::class.java, ViewGroup.LayoutParams::class.java)
        XposedBridge.hookMethod(add, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable() || !Looper.getMainLooper().isCurrentThread) return
                val attrs = param.args[1] as? WindowManager.LayoutParams ?: return
                if (attrs.type != WindowManager.LayoutParams.TYPE_APPLICATION) return
                val decor = param.args[0] as? ViewGroup ?: return
                if (decor.context.packageName != owner || observed.put(decor, Unit) != null) return
                val session = Session(decor)
                decor.addOnAttachStateChangeListener(session)
                if (decor.isAttachedToWindow) session.onViewAttachedToWindow(decor)
            }
        })
    }

    private inner class Session(private val decor: ViewGroup) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener {
        private val app = decor.context.applicationContext
        private val placement = DialogPlacement()
        private var views: DialogViews? = null
        private var misses = 0
        private var configured = false
        private var listening = false
        private var enabled: Boolean? = null
        private var closed = false

        private val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = guarded {
                val data = intent.extras ?: return@guarded
                val revision = data.getLong(ConfigContract.KEY_REVISION, -1L)
                if (data.getString(ConfigContract.KEY_PACKAGE) != owner ||
                    !data.containsKey(ConfigContract.KEY_ENABLED) || revision < 0L) return@guarded
                HookConfigReader.acceptPushedConfig(owner, GlassConfig.fromBundle(data),
                    revision = revision)
                sync()
            }
        }

        override fun onViewAttachedToWindow(v: View) = guarded {
            decor.viewTreeObserver.addOnGlobalLayoutListener(this)
            update()
            // The first layout may not have insets yet or MIUIX may move the panel
            // after global layout. Recheck once at the final pre-draw boundary.
            OneShotPreDrawListener.add(decor) {
                guarded { update() }
            }
        }

        private fun configure() {
            configured = true
            listening = runCatching {
                app.registerReceiver(changes, IntentFilter(ConfigContract.ACTION_CONFIG_RESPONSE),
                    ConfigContract.CONFIG_SYNC_PERMISSION, null, Context.RECEIVER_EXPORTED)
            }.onFailure { Log.w(tag, "Will refresh on the next dialog", it) }.isSuccess
            // Only verified panels need settings. Keep the first frame native if still unknown.
            enabled = HookConfigReader.startupSnapshot(owner)?.enabled
            HookConfigReader.readFreshAsync(app, owner) { guarded { sync() } }
        }

        private fun sync() {
            val next = HookConfigReader.startupSnapshot(owner)?.enabled
            if (next == enabled) return
            enabled = next
            update()
        }

        override fun onGlobalLayout() = guarded { update() }

        private fun update() {
            if (decor.width <= 0 || decor.height <= 0 || !decor.isAttachedToWindow) return
            val previous = views
            if (previous != null && !previous.current(decor)) {
                restore(previous)
                views = null
            }
            if (views == null) {
                views = resolve(decor)
                if (views == null) {
                    if (++misses >= 3) {
                        Log.i(tag, "No unique matching panel; keeping native layout")
                        close()
                    }
                    return
                }
                misses = 0
                if (!configured) configure()
            }
            val current = views ?: return
            // The mirror may have completed between layout and the first pre-draw.
            if (enabled == null) enabled = HookConfigReader.startupSnapshot(owner)?.enabled
            val panel = current.panel
            val root = current.root
            if (enabled != true) return restore(current)
            val insets = decor.rootWindowInsets
            if (insets == null || root.width != decor.width || root.height != decor.height ||
                !panel.isLaidOut || !current.buttons.isShown || current.buttons.height <= 0 || !current.ready()) {
                restore(current)
                return
            }
            val dy = placement.move(true, root.width, root.height, panel.left, panel.right, panel.bottom,
                panel.height - current.buttons.bottom,
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                insets.getInsets(WindowInsets.Type.tappableElement()).bottom,
                insets.isVisible(WindowInsets.Type.ime()))
            // Move the clickable hierarchy and background together. MIUIX still owns
            // translationY, animation, padding, clipping and all option actions.
            if (dy != 0) panel.offsetTopAndBottom(dy)
        }

        private fun restore(current: DialogViews) {
            val dy = placement.restore(current.panel.bottom)
            if (dy != 0) current.panel.offsetTopAndBottom(dy)
        }

        override fun onViewDetachedFromWindow(v: View) = close()

        private fun close() {
            if (closed) return
            closed = true
            observed.remove(decor)
            decor.removeOnAttachStateChangeListener(this)
            decor.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
            if (listening) runCatching { app.unregisterReceiver(changes) }
            views?.let(::restore)
            views = null
        }

        private inline fun guarded(action: () -> Unit) {
            if (closed) return
            runCatching(action).onFailure {
                Log.w(tag, "Could not align dialog", it)
                close()
            }
        }
    }
}

package io.github.offlineglass.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.view.OneShotPreDrawListener
import io.github.offlineglass.hook.adapters.TargetAdapterRegistry
import io.github.offlineglass.targets.TargetSpec
import java.lang.ref.WeakReference
import java.util.WeakHashMap

object HookCoordinator {
    private val sessions = WeakHashMap<Activity, ScannerSession>()
    private val pendingNavigationScans = WeakHashMap<ViewGroup, WeakReference<Activity>>()
    // A final probe can outlive the 260ms batch while an animation owns the frame.
    // Track its owner separately so new source signals can still start a batch.
    private val deferredNavigationScans = WeakHashMap<ViewGroup, WeakReference<Activity>>()
    private var predictiveBackHookAttempted = false
    private var lastResumedActivity: WeakReference<Activity>? = null

    /**
     * System back comes through two channels: the legacy Activity.onBackPressed
     * hook (installed in HookEntry) and, once the app opts into the predictive
     * back gesture on API 33+, androidx's OnBackPressedDispatcher, which the
     * framework calls straight from OnBackInvokedCallback. The androidx class
     * is only loadable from the host app's own class loader after it
     * bootstraps, so retry the dispatcher hook on every resume until it sticks.
     */
    fun onActivityBackPressed(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        return GlassInstaller.notifyBackPressed(activity)
    }

    @Synchronized
    private fun maybeHookPredictiveBackDispatcher(activity: Activity) {
        if (predictiveBackHookAttempted) return
        val dispatcherClass = runCatching {
            io.github.offlineglass.hook.compat.XposedHelpers.findClass(
                "androidx.activity.OnBackPressedDispatcher",
                activity.classLoader,
            )
        }.getOrNull() ?: return
        predictiveBackHookAttempted = true
        runCatching {
            io.github.offlineglass.hook.compat.XposedBridge.hookAllMethods(
                dispatcherClass,
                "onBackPressed",
                object : io.github.offlineglass.hook.compat.XC_MethodHook() {
                    override fun beforeHookedMethod(param: io.github.offlineglass.hook.compat.XC_MethodHook.MethodHookParam) {
                        val current = lastResumedActivity?.get() ?: return
                        if (current.isFinishing || current.isDestroyed) return
                        val dispatcher = runCatching {
                            io.github.offlineglass.hook.compat.XposedHelpers.callMethod(
                                current,
                                "getOnBackPressedDispatcher",
                            )
                        }.getOrNull() ?: return
                        if (dispatcher !== param.thisObject) return
                        if (onActivityBackPressed(current)) {
                            param.setResult(null)
                        }
                    }
                },
            )
        }.onFailure {
            predictiveBackHookAttempted = false
        }
    }

    @Synchronized
    fun onActivityResumed(activity: Activity, spec: TargetSpec) {
        if (TargetAdapterRegistry.forSpec(spec)?.handlesNavigationBack == true) {
            lastResumedActivity = WeakReference(activity)
            maybeHookPredictiveBackDispatcher(activity)
        }
        if (!matchesActivity(activity, spec)) return
        val config = HookConfigReader.read(activity, spec.packageName)
        if (!config.enabled) return

        val session = sessions.getOrPut(activity) { ScannerSession(activity, spec) }
        session.scheduleScans()
        HookConfigReader.reportActive(activity, spec.packageName)
    }

    fun onNavigationView(view: View, spec: TargetSpec) {
        val navigation = view as? ViewGroup ?: return
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            navigation.post { onNavigationView(navigation, spec) }
            return
        }
        val activity = findActivity(view.context) ?: return
        if (!spec.covers(activity.packageName) || activity.isFinishing || activity.isDestroyed) return
        // One burst owns an initial probe plus its terminal geometry checks.
        // Repeated setTabs/selection notifications share that batch instead of
        // multiplying config reads, hierarchy discovery and installation work.
        if (pendingNavigationScans.containsKey(navigation)) return
        val batch = WeakReference(activity)
        pendingNavigationScans[navigation] = batch
        fun probe() {
            if (!navigation.isAttachedToWindow || navigation.parent == null ||
                navigation.width <= 0 || navigation.height <= 0 || activity.isFinishing || activity.isDestroyed) return
            fun applyBinding() {
                if (!navigation.isAttachedToWindow || activity.isFinishing || activity.isDestroyed ||
                    navigation.rootView !== activity.window?.peekDecorView()) return
                // The layout observer can win this race. Keep both geometry
                // checks but avoid another slot walk and installation for a
                // settled source. A replacement or nested row must be resolved.
                val config = HookConfigReader.read(activity, spec.packageName)
                if (!config.enabled) return
                if (!navigation.isLayoutRequested &&
                    GlassInstaller.hasActiveNavigationBinding(activity, navigation)) {
                    val adapter = TargetAdapterRegistry.forSpec(spec)
                    if (adapter?.resolveNestedNavigation(navigation) == null &&
                        adapter?.acceptsNavigationSource(navigation) != false) {
                        adapter?.suppressNativeBottomChromeOnRebind(navigation)
                        sessions[activity]?.onSourceBound(navigation)
                        return
                    }
                }
                // A mid-inflate server-driven row can report zero slots.
                val slots = NavigationFinder.estimateSlotCount(navigation, spec)
                if (slots < 2) return
                if (GlassInstaller.install(activity, navigation, slots, config, spec)) {
                    if (GlassInstaller.hasActiveNavigationBinding(activity, navigation))
                        sessions[activity]?.onSourceBound(navigation)
                    HookConfigReader.reportActive(activity, spec.packageName)
                }
            }
            val work: () -> Unit = {
                if (deferredNavigationScans[navigation] === batch) {
                    deferredNavigationScans.remove(navigation)
                    applyBinding()
                }
            }
            if (AnimationResourceGuard.defer(navigation, work)) {
                deferredNavigationScans[navigation] = batch
            } else {
                if (deferredNavigationScans.remove(navigation) != null) AnimationResourceGuard.cancel(navigation)
                applyBinding()
            }
        }
        // A post from onAttachedToWindow can run *after* this window's first draw.
        // Only prime a new source. Rebind signals retain their normal dispatch.
        var first: OneShotPreDrawListener? = null
        fun beforeDraw() {
            if (first != null) return
            first = OneShotPreDrawListener.add(navigation) {
                first = null
                if (pendingNavigationScans[navigation] === batch &&
                    !GlassInstaller.hasActiveNavigationBinding(activity, navigation)) probe()
            }
        }
        val awaitingSize = if (!GlassInstaller.hasActiveNavigationBinding(activity, navigation)) {
            beforeDraw()
            // Some shells have a first draw at zero height. Watch this source
            // only, up to the terminal check, without polling the decor tree.
            if (navigation.width > 0 && navigation.height > 0) null else object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                            oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                    if (r <= l || b <= t) return
                    v.removeOnLayoutChangeListener(this)
                    if (pendingNavigationScans[navigation] === batch) beforeDraw()
                }
            }.also { navigation.addOnLayoutChangeListener(it) }
        } else {
            navigation.post { if (pendingNavigationScans[navigation] === batch) probe() }
            null
        }
        navigation.postDelayed({
            if (pendingNavigationScans[navigation] === batch && first == null) probe()
        }, 80L)
        navigation.postDelayed({
            awaitingSize?.let(navigation::removeOnLayoutChangeListener)
            first?.removeListener()
            if (pendingNavigationScans[navigation] === batch) {
                pendingNavigationScans.remove(navigation)
                probe()
            }
        }, 260L)
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        repeat(12) {
            when (current) {
                is Activity -> return current
                is ContextWrapper -> current = current.baseContext
                else -> return null
            }
        }
        return null
    }

    private fun matchesActivity(activity: Activity, spec: TargetSpec): Boolean {
        if (spec.activityHints.isEmpty()) return true
        val name = activity.javaClass.name
        return spec.activityHints.any { hint -> name == hint || name.endsWith(hint.substringAfterLast('.')) }
    }

    @Synchronized
    fun onActivityStopped(activity: Activity) {
        if (lastResumedActivity?.get() === activity) lastResumedActivity = null
        sessions.remove(activity)?.dispose()
        retireScans(activity, pendingNavigationScans)
        retireScans(activity, deferredNavigationScans)
    }

    private fun retireScans(activity: Activity, scans: WeakHashMap<ViewGroup, WeakReference<Activity>>) {
        if (scans.isEmpty()) return
        val entries = scans.entries.iterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            if (entry.value.get() !== activity) continue
            AnimationResourceGuard.cancel(entry.key)
            entries.remove()
        }
    }

    fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
}

private class ScannerSession(activity: Activity, private val spec: TargetSpec) {
    private val activityRef = WeakReference(activity)
    private val adapter = TargetAdapterRegistry.forSpec(spec)
    private var boundRoot: WeakReference<View>? = null
    private val policy = StartupScanPolicy()
    private var firstDraw: OneShotPreDrawListener? = null
    private var installed = false
    private var scannedThisResume = false
    private var scanning = false
    private var recoveryScanPending = false
    private var listener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private val scanTask = Runnable {
        scan(layout = false)
        scheduleFallback()
    }
    private val recoveryScan = Runnable {
        recoveryScanPending = false
        if (policy.takeDeferredLayout()) scan(layout = false)
    }

    fun scheduleScans() {
        val activity = activityRef.get() ?: return
        val root = activity.window?.decorView ?: return
        if (boundRoot?.get() !== root) {
            dispose()
            boundRoot = WeakReference(root)
        } else {
            if (scanning || firstDraw != null) return
            cancelProbes(root)
        }
        installed = false
        scannedThisResume = false
        policy.reset(SystemClock.uptimeMillis())
        if (listener == null) {
            listener = ViewTreeObserver.OnGlobalLayoutListener {
                val current = activityRef.get() ?: return@OnGlobalLayoutListener
                if (installed && adapter?.recheckNavigationBindingOnLayout == true &&
                    !GlassInstaller.hasActiveNavigationBinding(current)) {
                    installed = false
                    policy.reset(SystemClock.uptimeMillis())
                    scheduleFallback()
                }
                if (!installed && !scan(layout = true) && !scanning &&
                    adapter?.recheckNavigationBindingOnLayout == true
                ) {
                    policy.deferLayout()
                    if (!recoveryScanPending) {
                        recoveryScanPending = root.postDelayed(recoveryScan, StartupScanPolicy.LAYOUT_INTERVAL_MS + 10L)
                    }
                }
            }.also { root.viewTreeObserver.addOnGlobalLayoutListener(it) }
        }
        // If resume or a late verified configuration lands after layout, a
        // pre-draw callback still precedes submission. A successful layout
        // probe removes this listener; no second tree walk in that traversal.
        firstDraw = OneShotPreDrawListener.add(root) {
            firstDraw = null
            scan(layout = true)
        }
        scheduleFallback()
    }

    fun onSourceBound(source: ViewGroup) {
        // Never bypass adapter-specific startup work, or commit a candidate
        // from a different/replaced window.
        if (installed || scanning || !scannedThisResume) return
        val root = boundRoot?.get() ?: return
        if (source.rootView === root) settle(root)
    }
    private fun settle(root: View) {
        installed = true
        cancelProbes(root)
        if (adapter?.retainNavigationLayoutListener != true) removeLayoutListener(root)
    }
    private fun removeLayoutListener(root: View) {
        listener?.let { if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnGlobalLayoutListener(it) }
        listener = null
    }
    private fun scheduleFallback() {
        if (installed) return
        val root = boundRoot?.get() ?: return
        val delay = policy.nextDelay(SystemClock.uptimeMillis())
        if (delay > 0) root.postDelayed(scanTask, delay)
    }

    private fun scan(layout: Boolean): Boolean {
        if (installed || scanning) return false
        val root = boundRoot?.get() ?: return false
        val activity = activityRef.get() ?: return false
        if (activity.isFinishing || activity.isDestroyed || !root.isAttachedToWindow ||
            activity.window?.peekDecorView() !== root ||
            !policy.admit(SystemClock.uptimeMillis(), root.width, root.height, layout)) return false
        firstDraw?.removeListener()
        firstDraw = null
        scanning = true
        try {
            val config = HookConfigReader.read(activity, spec.packageName)
            if (!config.enabled) return true
            // This can publish the very source consumed by findNavigation (e.g. a proxy).
            adapter?.beforeNavigationScan(activity)
            scannedThisResume = true
            val candidate = NavigationFinder.find(root, spec, activity) ?: return true
            if (GlassInstaller.install(activity, candidate.view, candidate.slotCount, config, spec)) settle(root)
        } finally {
            scanning = false
        }
        return true
    }

    private fun cancelProbes(root: View) {
        firstDraw?.removeListener()
        firstDraw = null
        root.removeCallbacks(scanTask)
        root.removeCallbacks(recoveryScan)
        recoveryScanPending = false
    }

    fun dispose() {
        boundRoot?.get()?.let { root ->
            cancelProbes(root)
            removeLayoutListener(root)
        }
        boundRoot = null
        listener = null
    }
}

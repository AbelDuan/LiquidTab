package io.github.offlineglass.hook.adapters.xhs

import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** A native tab can become selected before its page is attached. The publish
 * action is outside the four-page adapter. Never drive an unknown page order. */
internal class XhsPageCommit {
    private var owner: ViewGroup? = null
    private var fourPages = false
    private var currentItem: java.lang.reflect.Method? = null
    private var pending: Runnable? = null
    private var waiting: Runnable? = null
    private var attempted: java.lang.ref.WeakReference<Any>? = null

    companion object {
        // APK analysis may finish after the first user tap. Resume only that
        // outstanding transaction, never poll the pager on every frame.
        private val waitingForContracts = WeakHashMap<XhsPageCommit, Boolean>()
        fun onContractsReady() {
            val pending = waitingForContracts.keys.toList()
            waitingForContracts.clear()
            for (commit in pending) commit.waiting?.run()
        }
    }

    private fun adapter(pager: ViewGroup): Any? = runCatching {
        pager.javaClass.getMethod("getAdapter").invoke(pager)
    }.getOrNull()

    private fun count(adapter: Any): Int? = runCatching {
        adapter.javaClass.getMethod("getCount").invoke(adapter) as? Int
    }.getOrNull()

    private fun position(pager: ViewGroup): Int? = runCatching {
        currentItem?.invoke(pager) as? Int
    }.getOrNull()

    fun cancel() {
        if (waiting != null) waitingForContracts.remove(this)
        waiting = null
        pending?.let { owner?.removeCallbacks(it) }
        pending = null
    }

    fun clear() {
        cancel()
        owner = null
        currentItem = null
        attempted = null
        fourPages = false
    }

    fun bind(pager: ViewGroup?) {
        if (owner === pager) return
        clear()
        owner = pager
        if (pager != null) {
            currentItem = runCatching { pager.javaClass.getMethod("getCurrentItem") }.getOrNull()
            fourPages = adapter(pager)?.let(::count) == 4
        }
    }

    fun visibleTab(): Int? {
        val pager = owner ?: return null
        if (!fourPages || !pager.isAttachedToWindow || pager.width <= 0)
            return null
        val page = pager.uniqueChild { it.visibility == View.VISIBLE &&
            it.left == pager.scrollX && it.width == pager.width } ?: return null
        // ViewPager establishes its origin from the first populated item.
        // A profile attached first can be at 0 with messages at -width.
        val index = position(pager) ?: return null
        if (XhsMessageViewport.isPage(page) != (index == 2)) return null
        if (page.javaClass.name == "com.xingin.matrix.v2.profile.newpage.ProfilePageView" && index != 3) return null
        return when (index) {
            0 -> 0
            1 -> 1
            2 -> 3
            3 -> 4
            else -> null
        }
    }

    // The native controller owns the page list and notifies ViewPager. Never
    // write a count, create a fragment or look up a renamed controller by name.
    private fun expand(pager: ViewGroup, source: Any) {
        if (!XhsNativeBindings.ready || attempted?.get() === source || pager.isInLayout) return
        val expand = XhsNativeBindings.method("expandHomePages") ?: return
        val getter = XhsNativeBindings.method("homePageAdapter") ?: return
        val type = expand.declaringClass
        if (getter.declaringClass !== type || getter.returnType !== source.javaClass) return
        attempted = java.lang.ref.WeakReference(source)
        runCatching {
            val base = pager.javaClass.getMethod("getAdapter").declaringClass
            val listener = base.methods.single { it.name == "addOnPageChangeListener" && it.parameterCount == 1 }
                .parameterTypes.single()
            var found: Any? = null
            for (field in base.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || !List::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val entries = field.get(pager) as? List<*> ?: continue
                if (entries.size > 32) continue
                for (entry in entries) {
                    if (entry == null || !listener.isInstance(entry)) continue
                    val ownerField = entry.javaClass.declaredFields.singleOrNull {
                        !Modifier.isStatic(it.modifiers) && it.type === type
                    } ?: continue
                    ownerField.isAccessible = true
                    val controller = ownerField.get(entry) ?: continue
                    if (getter.invoke(controller) !== source) continue
                    if (found != null && found !== controller) return
                    found = controller
                }
            }
            if (found != null && adapter(pager) === source && count(source) == 1) expand.invoke(found)
        }.onFailure { android.util.Log.w("LiquidTabXhs", "Home page initialization unavailable", it) }
    }

    fun beforeTap(index: Int): Int? {
        val pager = owner ?: return null
        if (index !in 1..4 || index == 2 || !pager.isShown || !pager.hasWindowFocus()) return visibleTab()
        val source = adapter(pager) ?: return null
        val size = count(source)
        if (size == 1 && position(pager) == 0) {
            expand(pager, source)
            fourPages = count(source) == 4
            // Even when a second tap supersedes a pending request, the only
            // page available before expansion was Home.
            return 0
        }
        fourPages = size == 4
        return visibleTab()
    }

    fun afterTap(host: View, tabs: XhsBottomTabs.Binding, index: Int, previous: Int?) {
        val pager = owner ?: return
        if (previous == null || previous == index || index !in 0..4 || index == 2) return
        val target = if (index > 2) index - 1 else index
        val original = if (previous > 2) previous - 1 else previous
        if (position(pager) != original) return
        val source = adapter(pager) ?: return
        if (count(source) == 1 && original == 0 && XhsNativeBindings.ready) expand(pager, source)
        if (!XhsNativeBindings.ready && count(source) == 1 && original == 0) {
            waiting = Runnable {
                waiting = null
                if (owner !== pager || !host.isAttachedToWindow || !host.hasWindowFocus() ||
                    !pager.isShown || pager.rootView !== host.rootView || !tabs.isValid() ||
                    tabs.selectedPage() != index || adapter(pager) !== source || position(pager) != 0) return@Runnable
                beforeTap(index)
                afterTap(host, tabs, index, previous)
            }
            waitingForContracts[this] = true
            return
        }
        if (count(source) != 4) return
        fourPages = true
        // One check after the native transaction. No click replay, no scroll
        // override during a transition, and no later work after another intent.
        val verify = Runnable {
            pending = null
            if (owner !== pager || !host.isAttachedToWindow || !host.hasWindowFocus() ||
                !pager.isShown || pager.rootView !== host.rootView || !tabs.isValid() ||
                tabs.selectedPage() != index || adapter(pager) !== source || count(source) != 4 ||
                position(pager) != original || visibleTab() != previous) return@Runnable
            runCatching {
                pager.javaClass.getMethod("setCurrentItem", Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType).invoke(pager, target, false)
                host.postInvalidateOnAnimation()
            }.onFailure { android.util.Log.w("LiquidTabXhs", "Page selection unavailable", it) }
        }
        pending = verify
        pager.postDelayed(verify, 420L)
    }
}

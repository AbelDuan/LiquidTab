package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.app.Activity
import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import java.lang.ref.WeakReference

internal class EditorSession(
    private val owner: Activity,
    private val runtime: EditorRuntime
) {
    private val api get() = runtime.api
    private val store get() = runtime.store
    private val drafts = mutableMapOf<Mode, String>()
    private var selected = systemMode() ?: Mode.LIGHT
    private data class Pending(val mode: Mode, val alternate: String?)
    private var pending: Pending? = null
    val hasDraft get() = busy || pending != null || drafts.isNotEmpty()
    private var bar: FrameLayout? = null
    private var apply: TextView? = null
    private var tabs: ModeSelector? = null
    private var busy = false
    private var eligible = false
    private var selectedGroup: EditorApi.Binding? = null
    private var loadingPair = false
    private var savedPair: Profiles? = null
    // Accessed only by the serial worker. Reusing an unchanged draft avoids reloading
    // two full-size images and retriggering Xiaomi's depth checks on a round trip.
    private inner class Draft(val id: String, pair: Papers) {
        private val lock = WeakReference(api.picture(pair.lock))
        private val home = WeakReference(api.picture(pair.home))
        private val lockData = api.serialize(pair.lock)
        private val homeData = api.serialize(pair.home)
        private val follow = pair.follow
        fun matches(pair: Papers) = follow == pair.follow &&
            lock.get()?.let { it === api.picture(pair.lock) } == true &&
            home.get()?.let { it === api.picture(pair.home) } == true &&
            lockData == api.serialize(pair.lock) && homeData == api.serialize(pair.home)
    }
    private var recent: Draft? = null
    private var closed = false
    private var generation = 0
    var paused = false
        set(value) {
            field = value
            if (value) root.removeCallbacks(probe)
        }

    private fun id(name: String) = owner.resources.getIdentifier(name, "id", owner.packageName)
    private val barId = id("kg_editor_button_bar")
    private val okId = id("kg_btn_editor_apply")
    private val cancelId = id("kg_btn_editor_cancel")
    private val root = owner.window.decorView
    private val waits = longArrayOf(180L, 600L, 1500L)
    private var nextProbe = 0
    private var probeStart = 0L
    private val probe = Runnable {
        if (closed || paused || !eligible || tabs != null) return@Runnable
        runCatching { refresh() }.onFailure { report("Late editor binding", it) }
        scheduleProbe()
    }
    private fun scheduleProbe() {
        if (closed || paused || !eligible || tabs != null || nextProbe >= waits.size) return
        val now = android.os.SystemClock.uptimeMillis()
        while (nextProbe < waits.size && probeStart + waits[nextProbe] <= now) nextProbe++
        if (nextProbe < waits.size) root.postDelayed(probe, probeStart + waits[nextProbe++] - now)
    }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener {
        runCatching { refresh() }.onFailure { report("Button bar", it); unmount() }
    }

    init {
        root.viewTreeObserver.addOnGlobalLayoutListener(layout)
    }

    fun resume() {
        paused = false
        root.removeCallbacks(probe)
        val revision = ++generation
        if (!hasDraft) selectedGroup = null
        runtime.runJob({ store.isStatic() }) { result ->
            if (closed || revision != generation) return@runJob
            result.onSuccess { allowed ->
                eligible = allowed
                refresh()
                // Only one outstanding wake while the editor's fragment and
                // preview holders are being constructed. Layout can win at any time.
                probeStart = android.os.SystemClock.uptimeMillis()
                nextProbe = 0
                scheduleProbe()
            }.onFailure { report("Static wallpaper check", it) }
        }
    }

    private fun refresh() {
        if (closed || paused || owner.isFinishing || owner.isDestroyed) return
        if (!eligible || barId == 0 || okId == 0 || cancelId == 0 || okId == cancelId) return unmount()
        val host = bar?.takeIf { it.id == barId && it.isAttachedToWindow && it.rootView === root }
            ?: owner.findViewById<View>(barId) as? FrameLayout ?: return unmount()
        if (host.childCount !in 2..12 || !host.isAttachedToWindow) return unmount()
        var ok: TextView? = null
        var cancel: TextView? = null
        for (i in 0 until host.childCount) {
            val child = host.getChildAt(i) as? TextView ?: continue
            if (!child.hasOnClickListeners()) continue
            when (child.id) {
                okId -> if (ok == null) ok = child else return unmount()
                cancelId -> if (cancel == null) cancel = child else return unmount()
            }
        }
        if (ok == null || cancel == null || ok.height == 0 || cancel.height == 0 ||
            !ok.isShown || !cancel.isShown || ok.alpha < .1f) return unmount()
        // Revalidate all native anchors and source on every layout, including
        // reusing the same editor for a new template from the Themes app.
        val binding = api.binding(owner, selectedGroup) ?: return unmount()
        if (!binding.static()) return unmount()
        if (!binding.matches(selectedGroup)) {
            if (busy || pending != null) return unmount()
            selectedGroup = binding
            loadingPair = true
            savedPair = null
            drafts.clear()
            selected = systemMode() ?: Mode.LIGHT
            unmount()
            val revision = generation
            runtime.runJob({
                // The same editor can be reused for another combination, including its bitmaps.
                recent = null
                store.forEditor(binding.source)
            }) { result ->
                if (closed || revision != generation || selectedGroup !== binding) return@runJob
                loadingPair = false
                result.onFailure { report("Read template pair", it) }
                savedPair = result.getOrNull()
                if (!hasDraft) {
                    selected = savedPair?.active ?: systemMode() ?: selected
                    tabs?.update(selected, false)
                }
                refresh()
            }
            return
        }
        if (loadingPair) return unmount()
        val density = owner.resources.displayMetrics.density
        val slot = selectorBounds(minOf(ok.right, cancel.right), maxOf(ok.left, cancel.left),
            host.paddingLeft, density) ?: return unmount()
        val w = slot.width
        val h = minOf(ok.height, cancel.height)
        if (h < 21 * density) return unmount()
        val x = slot.leftMargin
        val y = (ok.top + ok.bottom - h) / 2 - host.paddingTop
        if (host !== bar || ok !== apply) unmount()
        val control = tabs ?: ModeSelector(owner, selected, ::select, ::pause).also {
            tabs = it
            apply = ok
            bar = host
            host.addView(it, FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = x
                topMargin = y
            })
            root.removeCallbacks(probe)
            android.util.Log.i(TAG, "Mounted editor mode selector")
        }
        val params = control.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin != x || params.topMargin != y || params.width != w || params.height != h) {
            params.width = w
            params.height = h
            params.leftMargin = x
            params.topMargin = y
            control.layoutParams = params
        }
        // The asynchronous template result can arrive just after native layout.
        // Match the stock button bar's explicit LEFT|TOP contract in this frame.
        if (host.javaClass == FrameLayout::class.java && host.isLaidOut && !host.isInLayout &&
            host.foreground == null && control.isLayoutRequested &&
            params.gravity == (Gravity.TOP or Gravity.LEFT)) {
            val left = host.paddingLeft + x
            val top = host.paddingTop + y
            if (left >= 0 && top >= 0 && left + w <= host.width && top + h <= host.height) {
                control.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                control.layout(left, top, left + w, top + h)
            }
        }
    }

    private fun unmount() {
        val view = tabs
        tabs = null
        apply = null
        if (view != null) bar?.removeView(view)
        bar = null
    }

    private fun select(next: Mode) {
        if (next == selected || busy || paused || closed || apply?.isClickable != true) return
        runCatching { change(next, false) }.onFailure(::failure)
    }

    private fun change(next: Mode, submit: Boolean) {
        val binding = checkNotNull(api.binding(owner))
        check(binding.matches(selectedGroup) && !loadingPair)
        val current = binding.capture()
        val old = selected
        val draft = drafts[next]
        val revision = generation
        val originalButton = apply
        busy = true
        tabs?.update(selected, true)
        runtime.runJob({
            if (!store.isStatic()) throw StaticOnly()
            val source = draft ?: store.forEditor(binding.source)?.get(next)
            val id = recent?.takeIf { it.matches(current) }?.id ?: store.stage(current).also {
                recent = Draft(it, current)
            }
            // On first use the second mode starts with exactly the same preview.
            id to source?.takeIf { it != id }?.let { store.load(it, true) }
        }) { result ->
            if (closed) return@runJob
            busy = false
            runCatching {
                val (id, pair) = result.getOrThrow()
                check(!paused && revision == generation && binding.matches(api.binding(owner)) &&
                    apply === originalButton && !owner.isFinishing)
                if (pair != null) binding.preview(current, pair)
                val replaced = drafts.put(old, id)
                if (replaced != null && replaced != id && replaced !in drafts.values) {
                    val inUse = drafts.values.toSet()
                    runtime.runJob({ store.collect(inUse) }) { }
                }
                selected = next
                tabs?.update(next, false)
                if (submit) {
                    check(next == systemMode() && originalButton != null && originalButton.isEnabled)
                    // Resume the original action once, after loading the pair for the real system mode.
                    // performClick() would hit Xiaomi's outer double-tap filter a second time.
                    (owner as View.OnClickListener).onClick(originalButton)
                } else if (drafts.size == 1 && draft == null) {
                    runtime.message("点「应用」保存两套壁纸")
                }
            }.onFailure(::failure)
        }
    }

    fun handleClick(view: Any?): Boolean {
        if (view == null || view !== apply || closed) return false
        if (busy || runtime.applying) return true
        val bound = api.binding(owner) ?: return false
        if (!bound.matches(selectedGroup) || !bound.static()) return false
        val mode = systemMode() ?: return false
        if ((drafts.isNotEmpty() || savedPair?.enabled == true) && selected != mode) {
            runCatching { change(mode, true) }.onFailure(::failure)
            return true
        }
        pending = if (savedPair?.enabled == true || drafts.isNotEmpty())
            Pending(selected, savedPair?.get(selected.other())) else null
        return false
    }

    fun applied() {
        val confirmed = pending ?: return
        val mode = confirmed.mode
        pending = null
        val other = drafts[mode.other()]
        runtime.runJob({
            if (!store.isStatic()) return@runJob false
            // A successful native animation can precede the lock transform's deferred write.
            val deadline = android.os.SystemClock.uptimeMillis() + 4500
            while (api.isFlushing() && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
            val key = api.rows().current
            val current = api.papers(api.readCurrent())
            val ids = store.ids()
            val id = store.stage(current)
            val alternate = other ?: checkNotNull(confirmed.alternate)
            store.load(alternate, false)
            check(ids.matches(store.ids()) && store.isStatic())
            store.write(Profiles.saved(mode, id, alternate, ids), key)
            true
        }) { result ->
            result.onSuccess {
                if (it) {
                    android.util.Log.i(TAG, "Saved two static wallpaper pairs")
                    if (other != null) runtime.message(if (runtime.autoFollow)
                        "已保存两套壁纸，将跟随系统深浅色切换" else "已保存两套壁纸，自动切换已关闭")
                    runtime.schedule()
                }
            }.onFailure {
                report("Saving profiles", it)
                runtime.message("未能保存两套壁纸，已保留小米的应用结果")
            }
        }
    }

    private fun failure(error: Throwable) {
        busy = false
        tabs?.update(selected, false)
        report("Switch preview", error)
        runtime.message(if (error is StaticOnly) "仅支持静态壁纸" else "未能切换壁纸预览，请稍后重试")
    }

    private fun pause() {
        if (busy || closed || paused) return
        runCatching {
            AlertDialog.Builder(owner).setTitle("暂停壁纸自动切换？")
                .setMessage("保留已保存的壁纸。下次切换编辑模式并点「应用」后会重新开启。")
                .setNegativeButton("取消", null)
                .setPositiveButton("暂停") { _, _ ->
                    val binding = selectedGroup ?: return@setPositiveButton
                    runtime.runJob({ store.pause(binding.source) }) {
                        if (it.isSuccess && binding === selectedGroup) savedPair = savedPair?.copy(enabled = false)
                        runtime.message(if (it.isSuccess) "已暂停自动切换" else "暂停失败")
                    }
                }.show()
        }
    }

    fun close() {
        closed = true
        root.removeCallbacks(probe)
        generation++
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnGlobalLayoutListener(layout)
        unmount()
        drafts.clear()
    }
}

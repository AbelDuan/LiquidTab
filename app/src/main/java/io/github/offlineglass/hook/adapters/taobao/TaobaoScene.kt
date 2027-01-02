package io.github.offlineglass.hook.adapters.taobao

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Per-window Taobao channel and bar-gesture state. No global app state. */
internal class TaobaoScene {
    var flashSaleChannelActive = false
    var fliggyChannelActive = false
    var barPriorityUntil = 0L
    private var lastFlashProbe = 0L
    private var channelRoot=java.lang.ref.WeakReference<ViewGroup>(null)
    private var channelLabels=emptyList<java.lang.ref.WeakReference<TextView>>()
    private val channelLocation=IntArray(2)
    private var lastDiscovery=0L

    data class Change(val flashSaleChanged: Boolean, val flashSale: Boolean,
                      val fliggyChanged: Boolean)

    fun probe(root: ViewGroup, now: Long = SystemClock.uptimeMillis(), homeSelected: Boolean = true): Change? {
        // Cached homepage tabs can retain selected channel labels off-page.
        // Clear that state immediately when the actual main tab changes.
        if (!homeSelected) {
            if(!flashSaleChannelActive&&!fliggyChannelActive)return null
            val change = Change(flashSaleChannelActive, false, fliggyChannelActive)
            flashSaleChannelActive = false
            fliggyChannelActive = false
            lastFlashProbe = 0L
            return change
        }
        if (channelRoot.get() === root && now - lastFlashProbe in 0L..119L) return null
        lastFlashProbe = now
        val (flashSale, fliggy) = probeTopChannels(root, now)
        val change = Change(flashSale != flashSaleChannelActive, flashSale,
            fliggy != fliggyChannelActive)
        flashSaleChannelActive = flashSale
        fliggyChannelActive = fliggy
        return change
    }

    fun reset() {
        flashSaleChannelActive = false
        fliggyChannelActive = false
        barPriorityUntil = 0L
        channelLabels=emptyList();channelRoot.clear();lastDiscovery=0L;lastFlashProbe=0L
    }

    private fun role(label: TextView): String? {
        val text = label.text?.toString()?.trim() ?: return null
        return when {
            text == "飞猪" -> text
            text == "闪购" || text.startsWith("闪购") && text.drop(2).trim() == "外卖" -> "闪购"
            else -> null
        }
    }

    private fun visible(label: TextView, root: ViewGroup): Boolean {
        label.getLocationInWindow(channelLocation)
        return channelLocation[0] in 0 until root.width && channelLocation[1] in 0 until root.height / 4
    }

    private fun probeTopChannels(root: ViewGroup, now: Long): Pair<Boolean, Boolean> {
        if (channelRoot.get() !== root || now - lastDiscovery >= 1000L || channelLabels.any {
            val v = it.get()
            v == null || !v.isAttachedToWindow || !v.isShown || v.rootView !== root.rootView ||
                role(v) == null || !visible(v, root)
        }) {
            val found = ArrayList<TextView>(2)
            var budget = 1024
            fun discover(view: View, depth: Int) {
                if (--budget < 0 || view.visibility != View.VISIBLE) return
                if (view is TextView && role(view) != null && visible(view, root)) found.add(view)
                if (view !is ViewGroup || depth >= 24) return
                // Product cells cannot own the section selector. Keep horizontal tab lists.
                if (view.height > root.height / 3 && view.javaClass.simpleName.endsWith("RecyclerView")) return
                for (i in 0 until view.childCount) {
                    discover(view.getChildAt(i), depth + 1)
                    if (budget < 0) break
                }
            }
            discover(root, 0)
            channelLabels = if (budget < 0) emptyList() else found.map { java.lang.ref.WeakReference(it) }
            channelRoot = java.lang.ref.WeakReference(root)
            lastDiscovery = now
        }
        var flash = false
        var fly = false
        var flashCount = 0
        var flyCount = 0
        for (item in channelLabels) {
            val label = item.get() ?: continue
            var selected = label.isSelected
            var parent = label.parent as? View
            repeat(3) {
                selected = selected || parent?.isSelected == true
                parent = parent?.parent as? View
            }
            when (role(label)) {
                "闪购" -> { flashCount++; flash = selected }
                "飞猪" -> { flyCount++; fly = selected }
            }
        }
        return (flash && flashCount == 1) to (fly && flyCount == 1)
    }
}

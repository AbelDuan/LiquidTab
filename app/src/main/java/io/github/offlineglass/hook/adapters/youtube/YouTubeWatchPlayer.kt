package io.github.offlineglass.hook.adapters.youtube

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch

/** One verified watch container owns fullscreen visibility and the in-app mini player. */
internal class YouTubeWatchPlayer {
    private var window: View? = null
    private var owner: ViewGroup? = null
    private var player: ViewGroup? = null
    private var childCount = 0
    private var nextProbe = 0L
    private val bounds = Rect()
    private var floating: FloatingPlayer? = null
    private var lastFailure: String? = null

    private fun resolve(root: View): ViewGroup? {
        val current = player
        if (window !== root || current != null && (!current.isAttachedToWindow ||
                current.rootView !== root || current.parent !== owner || owner?.childCount != childCount ||
                floating?.attached() == false)) {
            clear()
            window = root
        }
        if (player == null || floating == null && SystemClock.uptimeMillis() >= nextProbe) {
            val now = SystemClock.uptimeMillis()
            if (now < nextProbe) return null
            nextProbe = now + 500L
            bind(root, owner)
        }
        return player
    }

    fun landscapeActive(root: View): Boolean {
        if (root.width <= root.height || root.height <= 0) return false
        val video = resolve(root) ?: return false
        // Use the clipped player viewport, not the decoder aspect ratio. A
        // comments panel can narrow the video while it still owns the bottom.
        return video.isShown && video.alpha > .01f && (owner?.alpha ?: 0f) > .01f &&
            video.getGlobalVisibleRect(bounds) &&
            bounds.height() >= root.height * 2 / 3 && bounds.width() >= root.width / 3
    }

    fun avoidBar(host: View, allowed: Boolean) {
        val parent = host.parent as? View
        if (!allowed || parent == null || !host.isShown || host.alpha <= .001f ||
            host.height <= 0 || host.top <= 0) {
            floating?.restore()
            return
        }
        resolve(host.rootView) ?: return
        floating?.update(parent, host.top)
    }

    private fun report(reason: String) {
        if (lastFailure != reason) android.util.Log.w("YouTubeGlassDiag", reason)
        lastFailure = reason
    }

    private fun bind(root: View, cached: ViewGroup?) {
        val watch = cached ?: run {
            val id = root.resources.getIdentifier(
                "next_gen_watch_layout_no_player_fragment_container", "id", root.context.packageName,
            )
            if (id == 0) return report("Watch layout resource absent")
            root.findViewById<View>(id) as? ViewGroup ?: return
        }
        var candidate: ViewGroup? = null
        var controls: ViewGroup? = null
        var timeline: ViewGroup? = null
        var inline: ViewGroup? = null
        var scrubber: ViewGroup? = null
        var ambiguous = false
        // Time bar children repeat the wrapper's resource id. Only the direct
        // siblings of watch_player share its layout and touch coordinates.
        for (index in 0 until watch.childCount) {
            val child = watch.getChildAt(index) as? ViewGroup ?: continue
            when (AdapterNavigationSearch.resourceEntryName(child)) {
                "watch_player" -> {
                    if (candidate != null) return report("Ambiguous watch player containers")
                    candidate = child
                }
                "floaty_bar_controls_view" -> { if (controls != null) ambiguous = true; controls = child }
                "floaty_bar_time_bar_view" -> { if (timeline != null) ambiguous = true; timeline = child }
                "watch_while_time_bar_view" -> { if (inline != null) ambiguous = true; inline = child }
                "meta_scrubber_view" -> { if (scrubber != null) ambiguous = true; scrubber = child }
            }
        }
        val video = candidate ?: return report("Missing direct watch player")
        player = video
        owner = watch
        childCount = watch.childCount
        if (ambiguous) return report("Ambiguous mini player siblings")
        if (controls == null || timeline == null) return report("Missing mini player controls or timeline")
        floating = FloatingPlayer(watch, video, controls, timeline, inline, scrubber)
        lastFailure = null
    }

    fun clear() {
        floating?.restore()
        floating = null
        window = null
        owner = null
        player = null
        nextProbe = 0L
    }

    private class FloatingPlayer(
        val owner: ViewGroup, val video: View, val controls: View, val timeline: View,
        inline: View?, scrubber: View?,
    ) {
        private val parts = listOfNotNull(video, controls, timeline, inline, scrubber).map(::Part).toTypedArray()
        private val location = IntArray(2)
        fun attached() = parts.all { it.view.parent === owner }
        private var shifted = false
        fun restore() {
            if (!shifted) return
            for (part in parts) part.move(0)
            shifted = false
        }

        private fun aligned(view: View) = view.left == video.left && view.top == video.top &&
            view.width == video.width && view.height >= video.height

        fun update(parent: View, top: Int) {
            if (!video.isShown || video.width !in 1 until owner.width ||
                video.height !in 1 until owner.height || !aligned(controls) ||
                controls.height != video.height || !aligned(timeline) ||
                (controls.visibility != View.VISIBLE && timeline.visibility != View.VISIBLE)) {
                restore()
                return
            }
            // Use the resting edge, never the bar's animated exit translation.
            // The native time bar's touch region extends below the video.
            parent.getLocationInWindow(location)
            val edge = location[1] + top - parent.scrollY
            var shift = 0
            for (part in parts) {
                val view = part.view
                if (!aligned(view) || view.visibility != View.VISIBLE) continue
                view.getLocationInWindow(location)
                val bottom = location[1] + view.height - part.ownedShift()
                shift = minOf(shift, edge - bottom)
            }
            for (part in parts) part.move(if (aligned(part.view)) shift else 0)
            shifted = shift != 0
        }
    }

    /** Keep native drag/animation writes, and undo only our last translation. */
    private class Part(val view: View) {
        private var baseline = 0f
        private var shift = 0
        fun ownedShift(): Int {
            if (shift != 0 && view.translationY != baseline + shift) shift = 0
            return shift
        }
        fun move(next: Int) {
            if (ownedShift() == next) return
            if (shift == 0) baseline = view.translationY
            view.translationY = baseline + next
            shift = next
        }
    }
}

package io.github.offlineglass.hook.adapters.shortfeed

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay

internal enum class FeedFamily { DOUYIN, TIKTOK, HONGGUO }

/** Resolve the actual clickable portrait, independently of any empty decorative rings.
 * The native follow target is a sibling containing a smaller, centered image.
 * A recycled holder may replace either one without changing the row's size. */
internal class FeedAuthor(private val content: ViewGroup, private val indicator: View? = null) {
    var image: View? = null
        private set
    // TikTok paints inside a padded clickable host. Its centered indicator
    // describes the portrait diameter, while the host owns drawing and input.
    val imageDiameter: Int get() = indicator?.width ?: image?.width ?: 0
    fun attached() = indicator == null || indicator.isAttachedToWindow && indicator.parent?.parent === content
    var badge: View? = null
        private set
    var target: ViewGroup? = null
        private set
    private var count = -1
    private var nextProbe = 0L
    private val density = content.resources.displayMetrics.density

    fun refresh(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val old = image
        val mark = badge
        val owner = target
        if (now < nextProbe && count == content.childCount &&
            (old == null || old.parent === content && old.visibility == View.VISIBLE &&
                (indicator == null || indicator.parent === old && indicator.visibility == View.VISIBLE)) &&
            (mark == null || owner?.parent === content && owner.isClickable && mark.parent === owner &&
                owner.visibility == View.VISIBLE && mark.visibility == View.VISIBLE)) return false
        count = content.childCount
        nextProbe = now + 250L
        image = null
        badge = null
        target = null
        if (count in 1..32 && content.isShown) {
            var ambiguous = false
            for (i in 0 until count) {
                val v = content.getChildAt(i)
                if (v.visibility != View.VISIBLE || !v.isClickable || v.height <= 0) continue
                if (indicator != null && v === indicator.parent) {
                    if (indicator.visibility == View.VISIBLE && indicator.width > 0) image = v
                } else if (indicator == null && v.width == v.height && v.width >= content.width * .7f && v !is ViewGroup) {
                    if (image != null) ambiguous = true
                    image = v
                } else if (v is ViewGroup && v.top > content.height * .35f && v.childCount in 1..12) {
                    for (j in 0 until v.childCount) {
                        val child = v.getChildAt(j)
                        if (child.visibility != View.VISIBLE || child.height.toFloat() !in 14*density..32*density ||
                            child.width.toFloat() !in .8f*child.height..1.25f*child.height ||
                            kotlin.math.abs(child.left + child.width*.5f - v.width*.5f) > 3*density) continue
                        if (badge != null) ambiguous = true
                        badge = child
                        target = v
                    }
                }
            }
            if (ambiguous) image = null // Replay the whole native row when a role isn't unique.
        }
        return old !== image || mark !== badge || owner !== target
    }
}

/** The view stays with the player, including its listeners, counters and follow badge. */
internal class RailSlot(val view: View, val center: Float = view.width * .5f,
                        val span: Float = view.width.toFloat(),
                        private val art: View? = null, private val badge: View? = null,
                        private val counter: View? = null, private val symbol: View? = null,
                        val author: FeedAuthor? = null,
                        val iconBand: ViewGroup? = null, val bandOffsetX: Float = 0f) {
    val imageDiameter: Int get() = art?.width ?: 0
    fun artworkBound() = author?.attached() != false && art?.isAttachedToWindow != false &&
        counter?.isAttachedToWindow != false && symbol?.isAttachedToWindow != false &&
        (iconBand == null || iconBand.isAttachedToWindow && iconBand.parent === counter?.parent &&
            (symbol === iconBand || symbol?.parent === iconBand))
    val parent = view.parent
    val width = view.width
    val height = view.height
    // The native hit box includes empty padding above the record and the avatar.
    // Resolve the painted band in local layout coordinates (not the parked window X).
    private fun topInSlot(child: View?): Int? {
        var v = child ?: return null
        if (v.height <= 0) return null
        var y = 0
        while (v !== view) {
            if (v.visibility != View.VISIBLE || v.alpha <= .01f) return null
            val group = v.parent as? ViewGroup ?: return null
            y += v.top - group.scrollY
            v = group
        }
        return y
    }

    var centerY = height * .5f
        private set
    var touchTop = height * .15f
        private set
    var touchBottom = height * .85f
        private set

    var iconEnd = height.toFloat()
        private set
    var iconCenter = centerY
        private set
    var bandOffsetY = 0f
        private set
    fun refreshArt(): Boolean {
        val changed = author?.refresh() == true
        if (counter != null) {
            val bandTop = topInSlot(iconBand)
            val cut = topInSlot(counter)?.takeIf { it in 1 until height }
                ?: if (bandTop != null && iconBand != null) (bandTop + iconBand.height).coerceIn(1, height) else height
            val center = symbol?.let { v -> topInSlot(v)?.let { it + v.height * .5f } }
                ?.takeIf { it in 1f..cut.toFloat() } ?: cut * .5f
            val offset = if (bandTop != null && iconBand != null) bandTop + iconBand.height * .5f - center else 0f
            if (iconEnd == cut.toFloat() && iconCenter == center && bandOffsetY == offset) return false
            bandOffsetY = offset
            iconEnd = cut.toFloat()
            iconCenter = center
            return true
        }
        val image = art ?: return changed
        val imageTop = topInSlot(image)
        val top = imageTop ?: 0
        val bottom = if (imageTop != null) top + image.height else height
        val badgeBottom = badge?.let { icon -> topInSlot(icon)?.plus(icon.height) } ?: 0
        val end = maxOf(bottom, badgeBottom).coerceAtMost(height)
        if (top !in 0 until end) return changed
        touchTop = top.toFloat()
        touchBottom = end - 1f
        val next = FeedActionGeometry.artworkCenter(top, bottom, badgeBottom, height)
        if (next == centerY) return changed
        centerY = next
        return true
    }
    init { refreshArt() }

    private var nativeX = view.translationX
    private var writtenX = Float.NaN
    fun conceal() {
        if (view.translationX == writtenX) return
        nativeX = view.translationX
        writtenX = nativeX + view.rootView.width * 2f
        view.translationX = writtenX
    }
    fun restore() {
        if (view.translationX == writtenX) view.translationX = nativeX
        writtenX = Float.NaN
    }
}

internal class FeedRailBinding private constructor(val rail: ViewGroup, val slots: List<RailSlot>,
                                                   private val family: FeedFamily) {
    private val bounds = Rect()
    private val railBounds = Rect()
    private val page: ViewGroup = run {
        var current = rail.parent as? ViewGroup ?: rail
        // Douyin's first parent contains only the right column and the disc.
        if (family == FeedFamily.DOUYIN)
            current = current.parent as? ViewGroup ?: current
        for (level in 0..5) {
            if (current.width >= rail.rootView.width * .8f && current.height >= rail.rootView.height * .6f) break
            current = current.parent as? ViewGroup ?: break
        }
        current
    }
    private val pageWidth = page.width
    private val railParent = rail.parent
    private var recordCheck = 0L
    private var caption: FeedCaptionWidth? = null
    private var captionRetry = 0L
    private var captionAttempts = 0
    var neighbor: FeedRailBinding? = null
        private set

    private fun intact(scene: View, seeking: Boolean = false): Boolean {
        if (rail.parent !== railParent || !rail.isAttachedToWindow || rail.rootView !== scene.rootView || page.width != pageWidth ||
            (!seeking && !rail.isShown)) return false
        for (slot in slots) {
            val v = slot.view
            if (v.parent !== slot.parent || v.width != slot.width || v.height != slot.height ||
                (!seeking && !v.isShown) || !v.isAttachedToWindow || !slot.artworkBound()) return false
        }
        return true
    }
    fun ownsSeek(scene: View) = intact(scene, seeking = true) && page.getGlobalVisibleRect(bounds) &&
        bounds.width() >= pageWidth * .75f && bounds.height() > page.height * .5f

    private fun visible(scene: View) = intact(scene) && page.getGlobalVisibleRect(bounds) &&
        bounds.right >= scene.rootView.width * .75f && rail.getGlobalVisibleRect(railBounds) &&
        railBounds.right >= scene.rootView.width * .75f

    // A translated interaction layer can be clipped even though its video cell is on screen.
    fun belongsTo(holder: View): Boolean {
        if (!intact(holder)) return false
        var node: View = rail
        repeat(32) {
            if (node === holder) return true
            if (node.alpha <= .01f) return false
            node = node.parent as? View ?: return false
        }
        return false
    }

    fun valid(scene: View) = visible(scene) && bounds.height() >= page.height * .5f
    fun parkIncoming(scene: View): Boolean {
        if (!visible(scene)) return false
        slots.forEach { it.conceal() }
        return true
    }

    // valid() already measured this holder in the current pre-draw.
    val pageCoverage: Float get() = bounds.height().toFloat() / page.height.coerceAtLeast(1)

    // A page transition can reveal both rails. Only the dominant page is interactive.
    private var probedHeight = page.height
    fun needsNeighborProbe() = neighbor == null && kotlin.math.abs(probedHeight - bounds.height()) > 2

    fun probeNeighbor(scene: View, family: FeedFamily) {
        probedHeight = bounds.height()
        if (probedHeight >= page.height - 2) return
        val pair = resolve(scene, family) ?: return
        if (pair.rail === rail) neighbor = pair.neighbor
    }

    fun parkNeighbor(scene: View) {
        val other = neighbor ?: return
        if (other.visible(scene)) other.slots.forEach { it.conceal() }
        else {
            other.release()
            neighbor = null
        }
    }

    // Some feeds publish the music sibling after the four counters. Probe that
    // local branch only, without rewalking the window for every decoded frame.
    fun recordArrived(now: Long): Boolean {
        if (slots.size != 5 || now < recordCheck) return false
        recordCheck = now + 240L
        val d = rail.resources.displayMetrics.density
        return when (family) {
            FeedFamily.DOUYIN -> douyin(rail, d)
            FeedFamily.TIKTOK -> tiktok(rail, d)
            else -> null
        }?.slots?.size == 6
    }

    fun layoutCaption(now: Long) {
        if (caption?.valid() == false) {
            caption?.restore()
            caption = null
            captionAttempts = 0
            captionRetry = 0
        }
        if (caption == null && captionAttempts < 3 && now >= captionRetry) {
            caption = FeedCaptionWidth.find(page, rail, family)
            captionRetry = now + if (captionAttempts++ == 0) 150L else 900L
        }
        caption?.apply()
    }

    fun release() {
        slots.forEach { it.restore() }
        caption?.restore()
        caption = null
        neighbor?.release()
        neighbor = null
    }

    companion object {
        // Reject overlapping duplicate candidates; disjoint pager cells can hand off.

        fun resolve(scene: View, family: FeedFamily, allowIncoming: Boolean = false,
                    singleHolder: Boolean = false): FeedRailBinding? {
            val width = scene.rootView.width
            val density = scene.resources.displayMetrics.density
            val rect = Rect()
            var remaining = 1100
            var result: FeedRailBinding? = null
            var ambiguous = false
            fun visit(v: View, depth: Int) {
                if (--remaining < 0 || depth > 54 || ambiguous || v !is ViewGroup ||
                    v is GlassHostLayout || v is AdapterOwnedOverlay || v.visibility != View.VISIBLE ||
                    v.alpha <= .01f || v.height < 155 * density || v.width < 32 * density ||
                    !singleHolder && (!v.getGlobalVisibleRect(rect) || rect.right < width * .75f)) return
                val binding = when (family) {
                    FeedFamily.DOUYIN -> if (v.width < width * .4f && v.childCount >= 5)
                        douyin(v, density) else null
                    FeedFamily.TIKTOK -> if (v.width >= width * .8f && v.childCount >= 5)
                        tiktok(v, density) else null
                    FeedFamily.HONGGUO -> if (v.width < width * .32f && v.childCount >= 4)
                        hongguo(v, density) else null
                }
                if (singleHolder && binding != null && binding.belongsTo(scene)) {
                    if (result != null) ambiguous = true else result = binding
                    return
                }
                if (!singleHolder && binding != null && binding.visible(scene)) {
                    val old = result
                    if (old == null) result = binding
                    else if (old.neighbor != null || minOf(old.bounds.bottom, binding.bounds.bottom) >
                        maxOf(old.bounds.top, binding.bounds.top) + 1) ambiguous = true
                    else if (binding.bounds.height() > old.bounds.height()) {
                        binding.neighbor = old
                        result = binding
                    } else old.neighbor = binding
                    return
                }
                for (i in 0 until v.childCount) {
                    if (remaining < 0 || ambiguous) return
                    visit(v.getChildAt(i), depth + 1)
                }
            }
            visit(scene, 0)
            return if (remaining < 0 || ambiguous) null else result?.takeIf { singleHolder || allowIncoming || it.valid(scene) }
        }

        private fun ViewGroup.rows(d: Float): List<ViewGroup> = (0 until childCount)
            .mapNotNull { getChildAt(it) as? ViewGroup }
            .filter { it.visibility == View.VISIBLE && it.width >= 30*d && it.height.toFloat() in 38*d..108*d &&
                it.right >= width - 12*d }
            .sortedBy { it.top }

        private fun ViewGroup.descendants(depth: Int, match: (View) -> Boolean): List<View> {
            val found = ArrayList<View>()
            var budget = 128
            fun scan(group: ViewGroup, level: Int) {
                for (index in 0 until group.childCount) {
                    if (--budget < 0) return
                    val v = group.getChildAt(index)
                    if (v.visibility != View.VISIBLE) continue
                    if (match(v)) found.add(v)
                    if (level > 1 && v is ViewGroup) scan(v, level - 1)
                }
            }
            scan(this, depth)
            return if (budget < 0) emptyList() else found
        }

        private fun douyin(group: ViewGroup, d: Float): FeedRailBinding? {
            val candidates = group.rows(d)
            if (candidates.size < 5) return null
            // Auxiliary tasks and promotions may flank the core actions.
            val comment = candidates.indices.singleOrNull { index ->
                candidates[index].descendants(4) { it.javaClass.simpleName == "FeedCommentImageView" }.size == 1
            } ?: return null
            if (comment < 2 || comment + 2 >= candidates.size) return null
            val rows = candidates.subList(comment - 2, comment + 3)
            if (rows[0].descendants(4) { it.isClickable }.isEmpty()) return null
            val slots = ArrayList<RailSlot>(6)
            for ((i, row) in rows.withIndex()) {
                val content = row.descendants(if (i == 0) 2 else 1) {
                    it is ViewGroup && it.height >= row.height * .85f &&
                        it.width.toFloat() in 44*d..74*d && (i == 0 || it.isClickable)
                }.singleOrNull() as? ViewGroup ?: return null
                val avatar = if (i == 0) content.descendants(2) {
                    it.javaClass.simpleName == "ColorRingView" && it.height > 0
                }.singleOrNull() ?: content.descendants(1) {
                    it.width == it.height && it.width >= content.width * .7f
                }.firstOrNull() else null
                // Counters can be a TextView or a TextSwitcher. The clickable carrier
                // owns both bands, so crop only its drawing and leave its layout/listeners intact.
                val counter = if (i == 0) null else content.descendants(2) {
                    it is TextView && it.top + it.height > 0
                }.map { if (it.parent is android.widget.TextSwitcher) it.parent as View else it }
                    .distinct().singleOrNull { it.parent === content && it.top > content.height / 3 }
                val symbol = if (counter == null) null else content.descendants(1) {
                    it !== counter && it.height > content.height / 3 && it.top < counter.top
                }.singleOrNull()
                slots.add(RailSlot(row, row.width - content.width * .5f, content.width.toFloat(),
                    avatar, if (i == 0) row.followBadge(d) else null, counter, symbol,
                    if (i == 0) FeedAuthor(content) else null))
            }
            // The spinning record and the template label are siblings of the scale rail.
            val owner = group.parent as? ViewGroup ?: return null
            var record: RailSlot? = null
            for (index in 0 until owner.childCount) {
                val branch = owner.getChildAt(index) as? ViewGroup ?: continue
                if (branch.visibility != View.VISIBLE || branch.height.toFloat() !in 32*d..100*d ||
                    branch.top < group.bottom - 20*d) continue
                val covers = branch.descendants(3) {
                    it.javaClass.simpleName == "MusicCoverContainerLayout" && it.width > 0
                }
                if (covers.size > 1) return null
                val cover = covers.singleOrNull() ?: continue
                var x = cover.width * .5f
                var node = cover
                while (node !== branch) {
                    x += node.left
                    node = node.parent as? View ?: return null
                }
                if (record != null || x < branch.width * .7f) return null
                record = RailSlot(branch, x, cover.width * 1.32f, cover)
            }
            if (record != null) slots.add(record)
            else if (group.javaClass.simpleName != "FeedRightScaleView") return null
            return FeedRailBinding(group, slots, FeedFamily.DOUYIN)
        }

        private fun ViewGroup.followBadge(d: Float): View? = descendants(5) {
            val parent = it.parent as? ViewGroup
            it.height.toFloat() in 14*d..32*d && it.width.toFloat() in .8f*it.height..1.25f*it.height &&
                parent != null && parent.isClickable && parent.top > height * .35f
        }.singleOrNull()

        private fun tiktok(group: ViewGroup, d: Float): FeedRailBinding? {
            val candidates = group.rows(d)
            val rows = candidates.filter { it.width.toFloat() in 48*d..82*d && it.isClickable }
            if (rows.size !in 5..12) return null
            // An extra native action can sit below the record. Anchor the
            // four counters on the portrait, not the end of the column.
            val (start, marker) = rows.flatMapIndexed { index, row ->
                row.descendants(5) {
                    it.id > 0 && runCatching { it.resources.getResourceEntryName(it.id) }.getOrNull() ==
                        "user_avatar_layout_indicator"
                }.map { index to it }
            }.singleOrNull() ?: return null
            if (start + 5 > rows.size) return null
            val actions = rows.subList(start, start + 5)
            val avatar = actions.first()
            val portrait = marker.parent as? ViewGroup ?: return null
            val content = portrait.parent as? ViewGroup ?: return null
            if (!portrait.isClickable || marker.width <= 0 || marker.width != marker.height ||
                marker.width < portrait.width * .6f ||
                marker.width > minOf(portrait.width, portrait.height) ||
                kotlin.math.abs(marker.left - (portrait.width - marker.width) * .5f) > 2*d ||
                kotlin.math.abs(marker.top - (portrait.height - marker.height) * .5f) > 2*d) return null

            // The clickable frames have asymmetric padding. Work in the slot's
            // local coordinates even while a holder is parked off screen.
            fun View.centerIn(row: ViewGroup): Float? {
                var x = width * .5f
                var node = this
                while (node !== row) {
                    val parent = node.parent as? ViewGroup ?: return null
                    x += node.left - parent.scrollX
                    node = parent
                }
                return x
            }
            val axis = marker.centerIn(avatar) ?: return null
            val slots = ArrayList<RailSlot>(6)
            slots.add(RailSlot(avatar, axis, content.width.toFloat(), art = marker, badge = avatar.followBadge(d),
                author = FeedAuthor(content, marker)))
            for (row in actions.drop(1)) {
                if (kotlin.math.abs(row.width - avatar.width) > 8*d) return null
                val carrier = row.descendants(1) { it.isClickable && it.width > 0 && it.height > 0 }
                    .singleOrNull() as? ViewGroup ?: return null
                // The count can draw above its own top. Keep the icon band for
                // compact replay, including effects painted by its container.
                val bands = carrier.descendants(2) { it is ViewGroup && it.width >= content.width * .8f && it.height > 0 }
                val symbol = bands.singleOrNull { it.top == 0 &&
                    it.height.toFloat() in row.height * .45f..row.height * .85f } as? ViewGroup ?: return null
                val counter = bands.singleOrNull { it.parent === symbol.parent &&
                    kotlin.math.abs(it.top - symbol.bottom) <= d && it.bottom <= row.height + d } ?: return null
                val glyphs = symbol.descendants(1) { it.width >= symbol.width * .4f && it.height >= symbol.height * .5f }
                if (glyphs.size > 1) return null
                // Share can paint directly on its container without a glyph child.
                val glyph = glyphs.singleOrNull()
                val x = glyph?.centerIn(row) ?: axis
                val bandX = symbol.centerIn(row) ?: return null
                slots.add(RailSlot(row, x, symbol.width.toFloat(), counter = counter, symbol = glyph ?: symbol,
                    iconBand = symbol, bandOffsetX = bandX - x))
            }
            val covers = candidates.filter { it.width >= group.width * .8f && it.top > actions[3].top }
                .flatMap { it.descendants(2) { child ->
                    child is ViewGroup && child.isClickable && child.width.toFloat() in 48*d..82*d &&
                        child.right >= group.width - 12*d && child.height.toFloat() in 36*d..86*d
                } }
            if (covers.size > 1) return null
            val cover = covers.singleOrNull() as? ViewGroup ?: return FeedRailBinding(group, slots, FeedFamily.TIKTOK)
            val disc = cover.descendants(3) { it is ViewGroup && it.height.toFloat() in 28*d..54*d &&
                it.width.toFloat() in .9f*it.height..1.1f*it.height && it.width < cover.width * .9f
            }.singleOrNull() ?: return null
            slots.add(RailSlot(cover, disc.centerIn(cover) ?: return null, disc.width * 1.32f, disc))
            return FeedRailBinding(group, slots, FeedFamily.TIKTOK)
        }

        private fun hongguo(group: ViewGroup, d: Float): FeedRailBinding? {
            val rows = group.rows(d)
            if (rows.size != 4 || rows.any { row ->
                    !row.isClickable && row.descendants(1) { it.isClickable }.isEmpty() ||
                        row.descendants(3) { it is TextView &&
                            it.javaClass.simpleName == "ShortSeriesScaleTextView" }.size != 1
                }) return null
            return FeedRailBinding(group, rows.map { RailSlot(it) }, FeedFamily.HONGGUO)
        }
    }
}

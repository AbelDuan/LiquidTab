package io.github.offlineglass.hook.adapters.mi_wallpaper

internal enum class Mode {
    LIGHT, DARK;

    fun other() = if (this == LIGHT) DARK else LIGHT
}

internal data class WallpaperIds(val system: Int, val lock: Int) {
    fun matches(other: WallpaperIds) = system > 0 && this == other
}

// Keep the first dispatch time. Once the worker starts, allow one follow-up
// for a reversal during native apply. The worker always reads the live mode.
internal class ModeQueue {
    private val pending = java.util.concurrent.atomic.AtomicLong(-1L)
    fun offer(now: Long) = pending.compareAndSet(-1L, now)
    fun begin() = pending.getAndSet(-1L)
}

// Xiaomi can notify after the desktop is written but before the lock record
// is visible. Shared wallpaper IDs are ambiguous, so keep the old grace period
// unless we actually see two new independent records.
internal fun settledIds(before: WallpaperIds, read: () -> WallpaperIds,
                        waitMs: (Long) -> Unit): WallpaperIds {
    var ids = read()
    for (delay in longArrayOf(24, 56, 120, 200)) {
        if (ids.system > 0 && ids.system != before.system &&
            ids.lock > 0 && ids.lock != before.lock && ids.lock != before.system && ids.lock != ids.system) break
        waitMs(delay)
        ids = read()
    }
    return ids
}

internal data class Profiles(
    val light: String,
    val dark: String,
    val active: Mode,
    val ids: WallpaperIds,
    val enabled: Boolean,
    val stamp: Long = 0
) {
    operator fun get(mode: Mode) = if (mode == Mode.LIGHT) light else dark

    fun transition(target: Mode, current: WallpaperIds, editing: Boolean): Transition = when {
        !enabled || editing -> Transition.SKIP
        !ids.matches(current) -> Transition.PAUSE
        active == target -> Transition.SKIP
        else -> Transition.SWITCH
    }

    companion object {
        fun saved(active: Mode, current: String, alternate: String, ids: WallpaperIds) =
            if (active == Mode.LIGHT) Profiles(current, alternate, active, ids, true)
            else Profiles(alternate, current, active, ids, true)
    }
}

// Xiaomi replaces the selected history row with the *outgoing* template and
// creates a fresh current row. A row id alone will therefore swap two users'
// choices. lastModifiedTime is the native history directory identity.
internal data class TemplateRow(val id: Long, val created: Long) {
    init { require(id > 0 && created > 0) }
}

internal data class TemplateRows(val current: TemplateRow, val history: Set<TemplateRow>) {
    init { require(history.none { it.id == current.id } && history.distinctBy { it.id }.size == history.size) }
    fun editor(source: Long): TemplateRow? = when {
        source == -1L -> current
        source > 0 -> history.singleOrNull { it.id == source }
        else -> null // A preset/new combination has no saved alternate.
    }
}

internal data class WallpaperCatalog(val rows: TemplateRows, val groups: Map<TemplateRow, Profiles>) {
    fun refresh(next: TemplateRows): WallpaperCatalog {
        if (next.current == rows.current) return this
        val archived = (next.history - rows.history).singleOrNull()
        // Several unobserved swaps, a database reset or an in-place edit cannot
        // identify an incoming pair. Keep old entries intact, never guess.
        if (archived == null || archived.created < rows.current.created ||
            archived.created > next.current.created || next.current in groups || archived in groups)
            return copy(rows = next)
        val updated = groups.toMutableMap()
        updated.remove(rows.current)?.let { updated[archived] = it }
        rows.editor(archived.id)?.let { incoming ->
            updated.remove(incoming)?.let {
                // Rebind only once both editor-written static records are ready.
                updated[next.current] = it.copy(ids = WallpaperIds(0, 0))
            }
        }
        return WallpaperCatalog(next, updated)
    }

    fun referenced() = groups.values.flatMap { listOf(it.light, it.dark) }.toSet()
}

internal enum class Transition { SKIP, PAUSE, SWITCH }

// Xiaomi can reallocate both wallpaper IDs on a renderer restart, even while
// displaying precisely the same editor template. A newly numbered external
// wallpaper or an explicit pause must never be adopted as our own.
internal fun canRebindIds(enabled: Boolean, legacy: Boolean, editorWroteBoth: Boolean,
                         sameTemplate: Boolean, ownPair: Boolean, knownRow: Boolean = false): Boolean =
    editorWroteBoth && ((enabled && (sameTemplate || ownPair || knownRow)) || (legacy && ownPair))

internal fun staticPair(lock: String?, home: String?, superWallpaper: Boolean) =
    !superWallpaper && lock == "image" && home == "image"

internal fun staticService(packageName: String?, service: String?, editorLock: Boolean = false) =
    (packageName == null && service == null) || (packageName == "com.miui.miwallpaper" &&
        (service == "com.miui.miwallpaper.wallpaperservice.ImageWallpaper" ||
            editorLock && service == "com.miui.miwallpaper.wallpaperservice.MiuiKeyguardPictorialWallpaper"))

/** Neither layout order nor private member spelling identifies a template view. */
internal fun <T> uniqueRole(roles: Iterable<T>, matches: (T) -> Boolean): T? =
    roles.singleOrNull(matches)

internal fun sameBinding(old: Array<out Any>, fresh: Array<out Any>) =
    old.size == fresh.size && old.indices.all { old[it] === fresh[it] }

internal data class SelectorBounds(val leftMargin: Int, val width: Int)

/** Button edges include the bar padding. FrameLayout adds that padding to its margins. */
internal fun selectorBounds(leftEdge: Int, rightEdge: Int, paddingLeft: Int, density: Float): SelectorBounds? {
    val gap = rightEdge - leftEdge
    val width = minOf(gap - 2 * (8 * density + .5f).toInt(), (210 * density).toInt())
    if (width < 96 * density) return null
    return SelectorBounds(leftEdge + (gap - width) / 2 - paddingLeft, width)
}

package io.github.offlineglass.hook.adapters.systemui

/** Project the native EDIT list without changing addedTiles, systemTiles or packageTiles. */
internal object SystemUiEditorPage {
    const val MAX_ADDED = 142

    // The two network cards live in QSCardsController, outside addedTiles.
    fun stateKeys(added: List<String>): Set<String> {
        require(added.size <= MAX_ADDED)
        return added.toCollection(linkedSetOf("card:wifi", "card:cell"))
    }

    fun rows(marker: Any, original: List<*>, added: Int, detail: Boolean): List<*> {
        require(added in 0..original.size)
        if (detail) return listOf(marker)
        return ArrayList<Any?>(1 + original.size - added).apply {
            add(marker)
            addAll(original.subList(added, original.size))
        }
    }

    // A short home board grows only to the visible bottom of the RecyclerView.
    // Its outgoing toolbar must still end at the old board edge.
    fun height(board: Int, parent: Int, top: Int, detail: Boolean): Int =
        if (detail) maxOf(board, parent - top) else board

    fun homeBottom(board: Int, measured: Int, visible: Int): Int =
        minOf(board, measured, visible).coerceAtLeast(0)

    fun contentStart(top: Int, header: Int): Int = (header - top).coerceAtLeast(0)
}

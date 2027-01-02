package io.github.offlineglass.hook.glasmio

/** Group similar-width inputs without downsampling or growing an unbounded texture. */
internal object TransitionStrip {
    fun fits(width: Int, height: Int, nextWidth: Int, nextHeight: Int): Boolean {
        val total = height + nextHeight
        // At most 25% padding over the individual allocation for any row.
        return width <= 4096 && total <= 4096 && nextWidth * 5 >= width * 4 &&
            width.toLong() * total <= 2L * 1024 * 1024
    }

    class Atlas(val width: Int, val height: Int, val xy: IntArray)

    class Strip(val end: Int, val width: Int, val height: Int, val horizontal: Boolean)

    /**
     * A tall panel next to several small buttons can defeat the single atlas.
     * Find adjacent horizontal or vertical strips with fewer readbacks than
     * width grouping alone. Maximum 136 ranges. No pixels or cross-frame state.
     */
    fun split(sizes: IntArray): List<Strip>? {
        if (sizes.size !in 6..32 || sizes.size % 2 != 0) return null
        val n = sizes.size / 2
        var original = 0
        var w = 0
        var h = 0
        for (i in sizes.indices step 2) {
            val x = sizes[i]
            val y = sizes[i + 1]
            if (x !in 1..4096 || y !in 1..4096 || x * y > 1024 * 1024) return null
            if (i > 0 && x > sizes[i - 2]) return null
            if (i == 0 || !fits(w, h, x, y)) {
                w = x
                h = 0
                original++
            }
            h += y
        }
        if (original == 1) return null

        val copies = IntArray(n + 1)
        val area = IntArray(n + 1)
        val next = IntArray(n)
        for (i in n - 1 downTo 0) {
            copies[i] = n + 1
            val width = sizes[2 * i]
            var height = 0
            var rowWidth = 0
            var rowHeight = 0
            var pixels = 0
            for (j in i until n) {
                val x = sizes[2 * j]
                val y = sizes[2 * j + 1]
                height += y
                rowWidth += x
                rowHeight = maxOf(rowHeight, y)
                pixels += x * y
                val column = fits(width, height - y, x, y)
                val row = fits(rowWidth, 0, rowWidth, rowHeight)
                if (!column && !row) break
                val columnArea = if (column) width * height else Int.MAX_VALUE
                val rowArea = if (row && rowWidth * rowHeight * 4 <= pixels * 5)
                    rowWidth * rowHeight else Int.MAX_VALUE
                val cost = minOf(columnArea, rowArea)
                if (cost == Int.MAX_VALUE) continue
                val count = 1 + copies[j + 1]
                val total = cost + area[j + 1]
                if (count < copies[i] || count == copies[i] && total < area[i]) {
                    copies[i] = count
                    area[i] = total
                    // A negative endpoint denotes a horizontal row.
                    next[i] = if (rowArea < columnArea) -(j + 1) else j + 1
                }
            }
        }
        if (copies[0] >= original) return null
        val result = ArrayList<Strip>(copies[0])
        var start = 0
        while (start < n) {
            val end = kotlin.math.abs(next[start])
            val horizontal = next[start] < 0
            var width = 0
            var height = 0
            for (i in start until end) {
                val x = sizes[2 * i]
                val y = sizes[2 * i + 1]
                width = if (horizontal) width + x else maxOf(width, x)
                height = if (horizontal) maxOf(height, y) else height + y
            }
            result.add(Strip(end, width, height, horizontal))
            start = end
        }
        return result
    }

    /** Width-sorted (w,h) pairs. Try shelves as wide as the bar, then bar + action. */
    fun mixed(sizes: IntArray): Atlas? {
        if (sizes.size !in 6..32 || sizes.size % 2 != 0) return null
        var pixels = 0L
        for (i in sizes.indices step 2) {
            val w = sizes[i]
            val h = sizes[i + 1]
            if (w !in 1..4096 || h !in 1..4096 || w * h > 1024 * 1024) return null
            if (i > 0 && w > sizes[i - 2]) return null
            pixels += w * h
        }
        if (pixels > 2L * 1024 * 1024) return null
        val xy = IntArray(sizes.size)
        for (attempt in 0..1) {
            val limit = if (attempt == 0) sizes[0] else minOf(4096, sizes[0] + sizes[sizes.size - 2])
            xy.fill(-1)
            var width = 0
            var height = 0
            for (i in sizes.indices step 2) {
                if (xy[i] >= 0) continue
                var x = 0
                val rowHeight = sizes[i + 1]
                for (j in i until sizes.size step 2) {
                    if (xy[j] >= 0 || sizes[j + 1] > rowHeight || x + sizes[j] > limit) continue
                    xy[j] = x
                    xy[j + 1] = height
                    x += sizes[j]
                }
                width = maxOf(width, x)
                height += rowHeight
            }
            if (fits(width, 0, width, height) && width.toLong() * height * 4 <= pixels * 5)
                return Atlas(width, height, xy)
        }
        return null
    }
}

package net.jkraemer.photos.core

/** One item of the lazy grid: a month header, or a row of consecutive cells. */
sealed interface GridLine {
    data class Header(val firstItemIndex: Int) : GridLine
    data class Row(val firstItemIndex: Int, val count: Int) : GridLine {
        val lastItemIndex: Int get() = firstItemIndex + count - 1
    }
}

/**
 * [grid]'s entries as the lines a grid lays out when each row is one item:
 * headers as they are, and the cells between two headers [columns] at a time,
 * so a month's last row may be partial. With one column each line is one entry.
 */
class GridRows(grid: TimelineGrid, val columns: Int) {
    val lines: List<GridLine>
    private val lineIndexByItem: IntArray

    init {
        val entries = grid.entries
        val result = ArrayList<GridLine>(entries.size / columns + 64)
        val indexByItem = IntArray(entries.count { it is GridEntry.Cell })
        var start = 0
        while (start < entries.size) {
            val entry = entries[start]
            if (entry is GridEntry.Header) {
                result.add(GridLine.Header(entry.firstItemIndex))
                start++
                continue
            }
            // A run of cells holds consecutive items, up to the next header.
            val first = (entry as GridEntry.Cell).itemIndex
            var end = start
            while (end < entries.size && entries[end] is GridEntry.Cell) end++
            for (rowFirst in first until first + (end - start) step columns) {
                val count = minOf(columns, first + (end - start) - rowFirst)
                for (item in rowFirst until rowFirst + count) indexByItem[item] = result.size
                result.add(GridLine.Row(rowFirst, count))
            }
            start = end
        }
        lines = result
        lineIndexByItem = indexByItem
    }

    /** The line holding timeline item [itemIndex]; it sits there at column `itemIndex - firstItemIndex`. */
    fun lineIndexOf(itemIndex: Int): Int = lineIndexByItem[itemIndex]
}

/** A cell's left edge and width within its row, in pixels. */
data class CellSpan(val left: Int, val width: Int)

/**
 * The [columns] cells of a row [widthPx] wide with [gapPx] between them. The
 * pixels that do not divide evenly go one each to the first cells, the way a
 * lazy grid splits its columns, so a drawn row matches a row of cell items.
 */
fun cellSpans(widthPx: Int, columns: Int, gapPx: Int): List<CellSpan> {
    val cellsWidth = widthPx - gapPx * (columns - 1)
    val remainder = cellsWidth % columns
    var left = 0
    return List(columns) { column ->
        val width = cellsWidth / columns + if (column < remainder) 1 else 0
        CellSpan(left, width).also { left += width + gapPx }
    }
}

/** Where an image lands in a square cell: its offset from the square's corner and its scaled size. */
data class SquareCrop(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * An image [width] by [height] scaled to fill a square [side] wide and
 * centred in it, so the square cuts off its overflow on two sides.
 */
fun squareCrop(width: Float, height: Float, side: Float): SquareCrop {
    val scale = maxOf(side / width, side / height)
    return SquareCrop((side - width * scale) / 2, (side - height * scale) / 2, width * scale, height * scale)
}

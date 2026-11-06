package net.jkraemer.photos.core

/** A cell's left edge and width within its row, in pixels. */
data class CellSpan(val left: Int, val width: Int)

/**
 * The [columns] cells of a row [widthPx] wide with [gapPx] between them. The
 * pixels that do not divide evenly go one each to the first cells, the way a
 * lazy grid splits its columns.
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

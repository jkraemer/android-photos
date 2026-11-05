package net.jkraemer.photos.core

import java.time.Instant
import java.time.ZoneId
import net.jkraemer.photos.core.GridLine.Header
import net.jkraemer.photos.core.GridLine.Row
import org.junit.Assert.assertEquals
import org.junit.Test

class GridRowsTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    /** [september] photos in September, then [october] in October. */
    private fun months(september: Int, october: Int): List<MediaItem> =
        (1..september).map { item(it.toLong(), Instant.parse("2026-09-01T12:00:00Z").plusSeconds(it * 60L)) } +
            (1..october).map { item((september + it).toLong(), Instant.parse("2026-10-01T12:00:00Z").plusSeconds(it * 60L)) }

    private fun rows(items: List<MediaItem>, level: ZoomLevel, columns: Int) = GridRows(TimelineGrid(items, level, berlin), columns)

    @Test fun `a header breaks the rows and a month's last row may be partial`() =
        assertEquals(
            listOf(Header(0), Row(0, 3), Row(3, 2), Header(5), Row(5, 3), Row(8, 1)),
            rows(months(5, 4), ZoomLevel.SMALL, 3).lines,
        )

    @Test fun `a month that fills its rows has no partial row`() =
        assertEquals(
            listOf(Header(0), Row(0, 2), Row(2, 2), Header(4), Row(4, 1)),
            rows(months(4, 1), ZoomLevel.SMALL, 2).lines,
        )

    @Test fun `with one column each line is one entry`() {
        val grid = TimelineGrid(months(5, 4), ZoomLevel.SMALL, berlin)
        val lines = GridRows(grid, 1).lines
        assertEquals(grid.entries.size, lines.size)
        grid.entries.zip(lines).forEach { (entry, line) ->
            when (entry) {
                is GridEntry.Header -> assertEquals(Header(entry.firstItemIndex), line)
                is GridEntry.Cell -> assertEquals(Row(entry.itemIndex, 1), line)
            }
        }
    }

    @Test fun `without headers the rows run across months`() =
        assertEquals(listOf(Row(0, 4), Row(4, 4), Row(8, 1)), rows(months(5, 4), ZoomLevel.LARGE, 4).lines)

    @Test fun `lineIndexOf finds each item's row, and the row holds it at its column`() {
        val items = months(23, 31)
        for (columns in listOf(1, 3, 5, 15, 32)) {
            val rows = rows(items, ZoomLevel.SMALL, columns)
            val seen = mutableListOf<Int>()
            rows.lines.forEachIndexed { lineIndex, line ->
                if (line !is Row) return@forEachIndexed
                for (column in 0 until line.count) {
                    val itemIndex = line.firstItemIndex + column
                    assertEquals("item $itemIndex at $columns columns", lineIndex, rows.lineIndexOf(itemIndex))
                    seen += itemIndex
                }
            }
            assertEquals("$columns columns", items.indices.toList(), seen)
        }
    }

    @Test fun `a row's last item`() = assertEquals(4, Row(3, 2).lastItemIndex)

    @Test fun `an empty timeline has no lines`() = assertEquals(emptyList<GridLine>(), rows(emptyList(), ZoomLevel.SMALL, 15).lines)

    @Test fun `cells split the width like a lazy grid's columns`() {
        // 412 px less 14 one-pixel gaps is 398: 26 px each, the first 8 one pixel wider.
        val spans = cellSpans(412, 15, 1)
        assertEquals(15, spans.size)
        assertEquals(List(8) { 27 } + List(7) { 26 }, spans.map { it.width })
        assertEquals(CellSpan(0, 27), spans[0])
        assertEquals(CellSpan(28, 27), spans[1])
        assertEquals(CellSpan(8 * 28, 26), spans[8])
        assertEquals(412, spans.last().left + spans.last().width)
    }

    @Test fun `cells divide an even width evenly`() =
        assertEquals(listOf(CellSpan(0, 10), CellSpan(12, 10), CellSpan(24, 10)), cellSpans(34, 3, 2))

    @Test fun `a landscape image fills the square by its height and is cropped at both sides`() =
        assertEquals(SquareCrop(-5f, 0f, 40f, 30f), squareCrop(400f, 300f, 30f))

    @Test fun `a portrait image fills the square by its width and is cropped top and bottom`() =
        assertEquals(SquareCrop(0f, -5f, 30f, 40f), squareCrop(300f, 400f, 30f))

    @Test fun `a small square image is scaled up to the square`() =
        assertEquals(SquareCrop(0f, 0f, 26f, 26f), squareCrop(10f, 10f, 26f))
}

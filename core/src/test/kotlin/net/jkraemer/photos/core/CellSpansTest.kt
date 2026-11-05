package net.jkraemer.photos.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CellSpansTest {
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
}

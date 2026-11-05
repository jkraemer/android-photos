package net.jkraemer.photos.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CollageTest {
    private val landscape = 1.5f
    private val portrait = 0.75f

    private fun spans(ratios: List<Float?>) = collageRows(ratios).map { row -> row.map { it.span } }

    @Test
    fun noPicksMakeNoRows() = assertEquals(emptyList<List<Tile>>(), collageRows(emptyList()))

    @Test
    fun onePickFillsTheWidth() = assertEquals(listOf(listOf(6)), spans(listOf(landscape)))

    @Test
    fun twoPicksShareARow() = assertEquals(listOf(listOf(3, 3)), spans(listOf(portrait, landscape)))

    @Test
    fun threePicksStartWithALandscapeOnItsOwnRow() =
        assertEquals(listOf(listOf(6), listOf(3, 3)), spans(listOf(landscape, portrait, portrait)))

    @Test
    fun threePicksWithoutALandscapeFirstFormOneRow() =
        assertEquals(listOf(listOf(2, 2, 2)), spans(listOf(portrait, landscape, landscape)))

    @Test
    fun anUnknownShapeIsNotLandscape() =
        assertEquals(listOf(listOf(2, 2, 2)), spans(listOf(null, landscape, landscape)))

    @Test
    fun aRatioJustUnderTheLandscapeLimitIsNotLandscape() =
        assertEquals(listOf(listOf(2, 2, 2)), spans(listOf(1.19f, portrait, portrait)))

    @Test
    fun aRatioAtTheLandscapeLimitIsLandscape() =
        assertEquals(listOf(listOf(6), listOf(3, 3)), spans(listOf(1.2f, portrait, portrait)))

    @Test
    fun fourPicksStartWithALandscapeOnItsOwnRow() =
        assertEquals(listOf(listOf(6), listOf(2, 2, 2)), spans(listOf(landscape, portrait, portrait, portrait)))

    @Test
    fun fourPicksWithoutALandscapeFirstFormTwoPairs() =
        assertEquals(listOf(listOf(3, 3), listOf(3, 3)), spans(listOf(portrait, landscape, landscape, landscape)))

    @Test
    fun fivePicksFormAPairAndATriple() =
        assertEquals(listOf(listOf(3, 3), listOf(2, 2, 2)), spans(List(5) { landscape }))

    @Test
    fun sixPicksFormTwoTriples() =
        assertEquals(listOf(listOf(2, 2, 2), listOf(2, 2, 2)), spans(List(6) { portrait }))

    @Test
    fun tilesNumberThePicksInOrder() {
        val rows = collageRows(List(5) { landscape })
        assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4)), rows.map { row -> row.map { it.itemIndex } })
    }

    @Test
    fun rowHeightFollowsTheSpan() {
        assertEquals(0.66f, rowHeightFraction(6), 0.0001f)
        assertEquals(0.665f, rowHeightFraction(3), 0.0001f)
        assertEquals(1f / 3f, rowHeightFraction(2), 0.0001f)
    }
}

package net.jkraemer.photos.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentsTest {
    private fun box(left: Float, top: Float, width: Float, height: Float) = TextBox(
        x = listOf(left, left + width, left + width, left),
        y = listOf(top, top, top + height, top + height),
    )

    @Test
    fun aReceiptOfManyLinesIsADocument() {
        val lines = List(31) { box(0.1f, 0.02f + it * 0.03f, 0.3f, 0.01f) }
        assertTrue(looksLikeDocument(lines))
    }

    @Test
    fun aStreetSignIsNotADocument() {
        assertFalse(looksLikeDocument(listOf(box(0.4f, 0.4f, 0.1f, 0.05f), box(0.4f, 0.5f, 0.1f, 0.05f))))
    }

    @Test
    fun fewBoxesCoveringEnoughOfThePhotoAreADocument() {
        assertTrue(looksLikeDocument(listOf(box(0.1f, 0.1f, 0.5f, 0.3f))))
    }

    @Test
    fun aRotatedBoxIsMeasuredByItsOwnArea() {
        val diamond = TextBox(x = listOf(0.5f, 0.9f, 0.5f, 0.1f), y = listOf(0.1f, 0.5f, 0.9f, 0.5f))
        assertTrue(looksLikeDocument(listOf(diamond)))
        val sliver = TextBox(x = listOf(0.1f, 0.9f, 0.9f, 0.1f), y = listOf(0.1f, 0.9f, 0.9f, 0.1f))
        assertFalse(looksLikeDocument(listOf(sliver)))
    }

    @Test
    fun noBoxesIsNotADocument() {
        assertFalse(looksLikeDocument(emptyList()))
    }
}

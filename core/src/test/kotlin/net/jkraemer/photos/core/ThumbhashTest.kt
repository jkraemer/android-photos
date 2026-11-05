package net.jkraemer.photos.core

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbhashTest {
    private val real = "6AcGBQBJWXiICHinaHh2aKqvte95"

    /** A portrait hash with the given average colour (6-bit l, p, q) and no detail. */
    private fun flatHash(l: Int, p: Int, q: Int): String {
        val header24 = l or (p shl 6) or (q shl 12)
        val bytes = ByteArray(40)
        bytes[0] = header24.toByte()
        bytes[1] = (header24 shr 8).toByte()
        bytes[2] = (header24 shr 16).toByte()
        bytes[3] = 3 // three horizontal L cells, portrait
        return Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun meanChannels(image: ThumbImage): List<Double> = (0..2).map { c ->
        (0 until image.width * image.height).sumOf { (image.rgba[it * 4 + c].toInt() and 0xFF).toDouble() } /
            (image.width * image.height)
    }

    @Test fun `decodes a real hash to a portrait image`() {
        val image = decodeThumbhash(real)!!
        assertTrue(image.width < image.height)
        assertEquals(0.75, image.width.toDouble() / image.height, 0.05)
        assertEquals(image.width * image.height * 4, image.rgba.size)
    }

    @Test fun `decoded image averages to the hash's encoded colour`() {
        val bytes = Base64.getDecoder().decode(real)
        val header = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8) or ((bytes[2].toInt() and 0xFF) shl 16)
        val l = (header and 63) / 63.0
        val p = ((header shr 6) and 63) / 31.5 - 1
        val q = ((header shr 12) and 63) / 31.5 - 1
        val b = l - 2.0 / 3 * p
        val r = (3 * l - b + q) / 2
        val g = r - q
        val expected = listOf(r, g, b).map { it.coerceIn(0.0, 1.0) * 255 }
        meanChannels(decodeThumbhash(real)!!).zip(expected).forEach { (actual, wanted) ->
            assertEquals(wanted, actual, 2.0)
        }
    }

    @Test fun `a flat hash decodes to its colour everywhere`() {
        val image = decodeThumbhash(flatHash(l = 40, p = 50, q = 50))!!
        val first = image.rgba.take(3)
        for (pixel in 0 until image.width * image.height) assertEquals(first, image.rgba.slice(pixel * 4 until pixel * 4 + 3))
    }

    @Test fun `an image is at distance zero from itself`() {
        val image = decodeThumbhash(real)!!
        assertEquals(0f, thumbhashDistance(image, image), 0f)
    }

    @Test fun `different colours are farther apart than near-identical ones`() {
        val red = decodeThumbhash(flatHash(l = 36, p = 20, q = 60))!!
        val nearRed = decodeThumbhash(flatHash(l = 37, p = 20, q = 60))!!
        val blue = decodeThumbhash(flatHash(l = 30, p = 60, q = 10))!!
        assertTrue(thumbhashDistance(red, blue) > thumbhashDistance(red, nearRed))
        assertTrue(thumbhashDistance(red, blue) in 0.1f..1f)
    }

    @Test fun `distance compares images of different shapes`() {
        val portrait = decodeThumbhash(real)!!
        val flat = decodeThumbhash(flatHash(l = 30, p = 60, q = 10))!!
        assertNotEquals(portrait.width, flat.width * 2)
        assertTrue(thumbhashDistance(portrait, flat) > 0f)
    }

    @Test fun `images with the same pixels are equal`() {
        assertEquals(decodeThumbhash(real), decodeThumbhash(real))
        assertEquals(decodeThumbhash(real).hashCode(), decodeThumbhash(real).hashCode())
    }

    @Test fun `malformed input decodes to null`() {
        assertNull(decodeThumbhash("not base64 !!"))
        assertNull(decodeThumbhash(""))
        assertNull(decodeThumbhash("6AcG"))
        assertNull(decodeThumbhash(real.take(12)))
    }
}

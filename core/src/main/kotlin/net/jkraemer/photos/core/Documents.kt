package net.jkraemer.photos.core

import kotlin.math.abs

/** One recognised line of text as a quadrilateral, corners normalised to 0..1 of the photo. */
data class TextBox(val x: List<Float>, val y: List<Float>) {
    /** Shoelace area, so a rotated box counts for what it covers. */
    val area: Float
        get() = abs(x.indices.sumOf { i ->
            val next = (i + 1) % x.size
            (x[i] * y[next] - x[next] * y[i]).toDouble()
        }.toFloat()) / 2f
}

private const val DOCUMENT_COVERAGE = 0.12f
private const val DOCUMENT_BOX_COUNT = 15

/**
 * A photographed page has either many lines of text or text over a good share of the photo;
 * a sign or a label has a few small boxes.
 */
fun looksLikeDocument(boxes: List<TextBox>): Boolean =
    boxes.size >= DOCUMENT_BOX_COUNT || boxes.sumOf { it.area.toDouble() }.coerceAtMost(1.0) >= DOCUMENT_COVERAGE

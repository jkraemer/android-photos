package net.jkraemer.photos.core

/** The [itemIndex]th pick of a month, [span] sixths of the collage's width wide. */
data class Tile(val itemIndex: Int, val span: Int)

private const val LANDSCAPE_RATIO = 1.2f

/** Rows of tiles for picks of the given width/height [ratios] (null when unknown, which is not landscape). */
fun collageRows(ratios: List<Float?>): List<List<Tile>> {
    val firstIsLandscape = (ratios.firstOrNull() ?: 0f) >= LANDSCAPE_RATIO
    val spansPerRow = when (ratios.size) {
        0 -> emptyList()
        1 -> listOf(listOf(6))
        2 -> listOf(listOf(3, 3))
        3 -> if (firstIsLandscape) listOf(listOf(6), listOf(3, 3)) else listOf(listOf(2, 2, 2))
        4 -> if (firstIsLandscape) listOf(listOf(6), listOf(2, 2, 2)) else listOf(listOf(3, 3), listOf(3, 3))
        5 -> listOf(listOf(3, 3), listOf(2, 2, 2))
        else -> listOf(listOf(2, 2, 2), listOf(2, 2, 2))
    }
    var next = 0
    return spansPerRow.map { spans -> spans.map { Tile(next++, it) } }
}

/** A row's height as a fraction of the collage's width, gaps ignored: wide tiles are 3:2-ish, thirds square. */
fun rowHeightFraction(span: Int): Float = when (span) {
    6 -> 0.66f
    3 -> 0.5f * 1.33f
    else -> 1f / 3f
}

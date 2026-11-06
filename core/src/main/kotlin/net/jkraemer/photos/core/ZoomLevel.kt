package net.jkraemer.photos.core

import kotlin.math.max
import kotlin.math.roundToInt

/** How a grid level tells the viewer where in time they are. */
enum class DateContext { FLOATING_DAY, FLOATING_MONTH }

/**
 * The Library's levels, from closest (largest thumbnails) to farthest: two
 * grid densities of [portraitColumns] showing the date as [dateContext], then
 * the month view, which has no grid. Albums stop at [MEDIUM].
 */
enum class ZoomLevel(private val portraitColumns: Int?, val dateContext: DateContext?) {
    LARGE(3, DateContext.FLOATING_DAY),
    MEDIUM(5, DateContext.FLOATING_MONTH),
    MONTHS(null, null);

    /** One level closer, clamped at [LARGE]. */
    fun closer(): ZoomLevel = entries[max(ordinal - 1, 0)]

    /** One level farther, clamped at [MONTHS]. */
    fun farther(): ZoomLevel = entries[minOf(ordinal + 1, entries.lastIndex)]

    /**
     * A grid level's columns for a viewport [widthDp] wide. Scaling by the
     * screen's shortest side keeps the portrait thumbnail size in landscape,
     * which therefore gets proportionally more columns.
     */
    fun columnCount(widthDp: Float, shortestSideDp: Float): Int {
        val portrait = checkNotNull(portraitColumns) { "$this has no grid columns" }
        return max(portrait, (portrait * widthDp / shortestSideDp).roundToInt())
    }
}

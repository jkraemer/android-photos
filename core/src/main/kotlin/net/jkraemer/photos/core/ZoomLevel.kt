package net.jkraemer.photos.core

import kotlin.math.max
import kotlin.math.roundToInt

/** How a grid level tells the viewer where in time they are. */
enum class DateContext { FLOATING_DAY, FLOATING_MONTH }

/** The two grid densities, from closest (largest thumbnails) to farthest. */
enum class ZoomLevel(val portraitColumns: Int, val dateContext: DateContext) {
    LARGE(3, DateContext.FLOATING_DAY),
    MEDIUM(5, DateContext.FLOATING_MONTH);

    /** One level fewer columns, clamped at [LARGE]. */
    fun closer(): ZoomLevel = entries[max(ordinal - 1, 0)]

    /** One level more columns, clamped at [MEDIUM]. */
    fun farther(): ZoomLevel = entries[minOf(ordinal + 1, entries.lastIndex)]

    /**
     * Columns for a viewport [widthDp] wide. Scaling by the screen's shortest
     * side keeps the portrait thumbnail size in landscape, which therefore
     * gets proportionally more columns.
     */
    fun columnCount(widthDp: Float, shortestSideDp: Float): Int =
        max(portraitColumns, (portraitColumns * widthDp / shortestSideDp).roundToInt())
}

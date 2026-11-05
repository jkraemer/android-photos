package net.jkraemer.photos.core

import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** A header's text: a month's [name], and the [year] it belongs to, shown subdued. */
data class Headline(val name: String, val year: String)

/** Every date string the app shows, formatted for the device [locale], on each photo's own clock or in [zone] when its offset is unknown. */
class DateLabels(val locale: Locale, val zone: ZoneId) {
    private val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    // "LLLL" and "LLL" are the standalone month names, which is what a label on its own needs
    // (e.g. Polish "październik" rather than the genitive "października").
    private val month = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
    private val shortMonth = DateTimeFormatter.ofPattern("LLL", locale)
    private val shortMonthYear = DateTimeFormatter.ofPattern("LLL yyyy", locale)
    private val year = DateTimeFormatter.ofPattern("yyyy", locale)
    private val weekday = DateTimeFormatter.ofPattern("EEEE", locale)
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)

    /** The label floating over the grid, or null at levels that use headers instead. */
    fun floating(level: ZoomLevel, item: MediaItem): String? {
        val at = item.capturedAt(zone)
        return when (level.dateContext) {
            DateContext.FLOATING_DAY -> day.format(at)
            DateContext.FLOATING_MONTH -> month.format(at)
            DateContext.MONTH_HEADERS -> null
        }
    }

    /** The text of a header row, or null at levels without headers. */
    fun header(level: ZoomLevel, item: MediaItem): Headline? {
        val at = item.capturedAt(zone)
        return when (level.dateContext) {
            DateContext.MONTH_HEADERS -> Headline(shortMonth.format(at), year.format(at))
            DateContext.FLOATING_DAY, DateContext.FLOATING_MONTH -> null
        }
    }

    /** A month view's heading ("Feb 2026"). */
    fun monthHeading(yearMonth: YearMonth): String = shortMonthYear.format(yearMonth)

    /** Weekday, date and time for the info panel ("Thursday · 22 Oct 2026 · 10:00"). */
    fun infoDate(item: MediaItem): String {
        val at = item.capturedAt(zone)
        return "${weekday.format(at)} · ${day.format(at)} · ${time.format(at)}"
    }

    /** Capture date and time for the detail view's top bar. */
    fun timestamp(item: MediaItem): String = dateTime.format(item.capturedAt(zone))
}

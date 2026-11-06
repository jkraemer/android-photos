package net.jkraemer.photos.core

import java.time.Duration
import java.time.YearMonth
import java.time.ZoneId

/** One calendar month of the timeline, on each photo's own clock; [items] keep the timeline's order. */
data class Month(val yearMonth: YearMonth, val items: List<MediaItem>)

/** [items] grouped by the local month of their capture, oldest month first like the timeline. */
fun monthsOf(items: List<MediaItem>, zone: ZoneId): List<Month> =
    items.groupBy { YearMonth.from(it.capturedAt(zone)) }
        .map { (yearMonth, monthItems) -> Month(yearMonth, monthItems) }
        .sortedBy { it.yearMonth }

/** What has been found out about a photo beyond the timeline; a null [isDocument] has not been checked yet. */
data class PhotoCheck(val isScreenshot: Boolean, val isDocument: Boolean?)

/** At most this many photos stand for a month: a ceiling, not a target. */
private const val MAX_PICKS = 6

/** Never more than this many picks come from one event, so a quiet month stays small. */
private const val MAX_PICKS_PER_EVENT = 2

/** Only events of at least this many photos earn picks: an event worth showing; single shots on ordinary days add nothing. */
private const val MIN_EVENT_PHOTOS = 8

/** A longer pause between two photos starts a new event. */
private val EVENT_GAP: Duration = Duration.ofHours(3)

/** How different a photo without a known look counts against any other: neither alike nor apart. */
private const val UNKNOWN_LOOK_DISTANCE = 0.5f

/**
 * Up to six varied photos to stand for [month], in capture order. Screenshots and documents are left
 * out unless the month has nothing else; videos never count. The month's photos split into events by
 * time gaps and changes of city; only events of [MIN_EVENT_PHOTOS] or more earn picks, the largest
 * giving one pick each, then a second while room is left. A month without such an event shows one
 * photo, from its largest event. Within an event a favourite comes first, otherwise the photo that looks least like the picks
 * made so far; the very first pick is the one nearest its event's middle in time.
 */
fun pickMonth(month: Month, checks: Map<MediaId, PhotoCheck>, zone: ZoneId): List<MediaItem> {
    val images = month.items.filter { it.kind == MediaKind.IMAGE }
    val candidates = images.filterNot { it.isLeftOut(checks[it.id]) }.ifEmpty { images }
        .sortedWith(byCaptureTime)
    val looks = candidates.associate { item -> item.id to item.facts?.thumbhash?.let(::decodeThumbhash) }
    val allEvents = eventsOf(candidates).sortedWith(largestFirst)
    val events = allEvents.filter { it.size >= MIN_EVENT_PHOTOS }
    if (events.isEmpty()) return allEvents.take(1).map { nextPick(it, it, emptyList(), looks) }

    val picks = mutableListOf<MediaItem>()
    for (round in 1..MAX_PICKS_PER_EVENT) {
        for (event in events) {
            if (picks.size == MAX_PICKS) break
            val left = event - picks.toSet()
            if (event.size - left.size >= round || left.isEmpty()) continue
            picks += nextPick(event, left, picks, looks)
        }
    }
    return picks.inTimelineOrder(zone)
}

private val byCaptureTime = compareBy<MediaItem> { it.takenAt }.thenBy { it.id }

/** Larger events first; of equal ones, the earlier. */
private val largestFirst = compareByDescending<List<MediaItem>> { it.size }.thenBy(byCaptureTime) { it.first() }

private fun MediaItem.isLeftOut(check: PhotoCheck?): Boolean =
    mimeType == "image/png" || check?.isScreenshot == true || check?.isDocument == true

/** [candidates] in capture order, split where more than [EVENT_GAP] passes or the city changes. */
private fun eventsOf(candidates: List<MediaItem>): List<List<MediaItem>> {
    val events = mutableListOf<MutableList<MediaItem>>()
    for (item in candidates) {
        val previous = events.lastOrNull()?.last()
        if (previous == null || startsEvent(previous, item)) events += mutableListOf(item) else events.last() += item
    }
    return events
}

private fun startsEvent(previous: MediaItem, item: MediaItem): Boolean {
    val previousCity = previous.facts?.city
    val city = item.facts?.city
    return Duration.between(previous.takenAt, item.takenAt) > EVENT_GAP ||
        (previousCity != null && city != null && previousCity != city)
}

/** The pick from [left] (the event's photos not yet picked); ties go to the earlier photo. */
private fun nextPick(
    event: List<MediaItem>,
    left: List<MediaItem>,
    picks: List<MediaItem>,
    looks: Map<MediaId, ThumbImage?>,
): MediaItem {
    val pool = left.filter { it.facts?.isFavorite == true }.ifEmpty { left }
    if (picks.isEmpty()) {
        val middle = event.first().takenAt.plus(Duration.between(event.first().takenAt, event.last().takenAt).dividedBy(2))
        return pool.minWith(compareBy<MediaItem> { Duration.between(it.takenAt, middle).abs() }.then(byCaptureTime))
    }
    return pool.minWith(
        compareByDescending<MediaItem> { item -> picks.minOf { lookDistance(looks[item.id], looks[it.id]) } }
            .then(byCaptureTime),
    )
}

private fun lookDistance(a: ThumbImage?, b: ThumbImage?): Float =
    if (a == null || b == null) UNKNOWN_LOOK_DISTANCE else thumbhashDistance(a, b)

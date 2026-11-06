package net.jkraemer.photos.core

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonthPicksTest {
    private val utc = ZoneOffset.UTC
    private val march = YearMonth.of(2026, 3)

    /** March 2026, [day] at [hour]:[minute] UTC. */
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        Instant.parse("2026-03-%02dT%02d:%02d:00Z".format(day, hour, minute))

    private fun pick(items: List<MediaItem>, checks: Map<MediaId, PhotoCheck> = emptyMap()) =
        pickMonth(Month(march, items), checks, utc).map { it.id }

    private fun ids(vararg ids: Long) = ids.map { MediaId.Local(it) }

    /** [count] photos a minute apart on [day] from [hour]:00, numbered from [firstId]: one event. */
    private fun event(firstId: Long, day: Int, count: Int, hour: Int = 10) =
        (0 until count).map { item(firstId + it, at(day, hour, it)) }

    private fun mediaStoreIds(picks: List<MediaId>) = picks.map { (it as MediaId.Local).mediaStoreId }

    @Test fun `a month splits by local month of each photo's offset`() {
        // 2026-02-28T23:30Z is already March 1st, 01:30 at UTC+2.
        val items = listOf(
            item(1, Instant.parse("2026-02-28T12:00:00Z")),
            item(2, Instant.parse("2026-02-28T23:30:00Z")).copy(utcOffset = ZoneOffset.ofHours(2)),
            item(3, at(10, 12)),
        )
        val months = monthsOf(items, utc)
        assertEquals(listOf(YearMonth.of(2026, 2), march), months.map { it.yearMonth })
        assertEquals(ids(1), months[0].items.map { it.id })
        assertEquals(ids(2, 3), months[1].items.map { it.id })
    }

    @Test fun `screenshots and documents are left out while the month has other photos`() {
        // The photos at minutes 5 to 7 are the event's middle; with them left out, ten candidates remain.
        val items = event(10, 5, 13).mapIndexed { minute, photo ->
            if (minute == 5) photo.copy(mimeType = "image/png") else photo
        }
        val checks = mapOf<MediaId, PhotoCheck>(
            MediaId.Local(16) to PhotoCheck(isScreenshot = true, isDocument = null),
            MediaId.Local(17) to PhotoCheck(isScreenshot = false, isDocument = true),
            MediaId.Local(18) to PhotoCheck(isScreenshot = false, isDocument = false),
        )
        val picks = mediaStoreIds(pick(items, checks))
        assertEquals(2, picks.size)
        assertTrue(picks.none { it in 15L..17L })
    }

    @Test fun `a month of only screenshots shows them`() {
        val items = event(1, 1, 8).map { it.copy(mimeType = "image/png") }
        assertEquals(2, pick(items).size)
    }

    @Test fun `a month of only videos picks nothing`() {
        val items = listOf(item(1, at(1, 12), MediaKind.VIDEO), item(2, at(10, 12), MediaKind.VIDEO))
        assertEquals(emptyList<MediaId>(), pick(items))
    }

    @Test fun `a quiet month shows one photo`() {
        val items = (1..7).map { day -> item(day.toLong(), at(day, 12)) }
        assertEquals(ids(1), pick(items))
    }

    @Test fun `a quiet month shows a photo of its largest event`() {
        val items = (1..3).map { day -> item(day.toLong(), at(day, 12)) } + event(10, 20, 7)
        val picks = mediaStoreIds(pick(items))
        assertEquals(1, picks.size)
        assertTrue(picks.single() in 10L..16L)
    }

    @Test fun `an event of eight photos earns two picks`() {
        assertEquals(2, pick(event(1, 3, 8)).size)
    }

    @Test fun `small events add no picks`() {
        val items = event(1, 10, 8) + event(20, 2, 3) + event(30, 4, 2) + event(40, 6, 1) + event(50, 25, 3)
        val picks = mediaStoreIds(pick(items))
        assertEquals(2, picks.size)
        assertTrue(picks.all { it in 1L..8L })
    }

    @Test fun `two events give at most two picks each`() {
        val picks = pick(event(1, 3, 8) + event(11, 20, 8))
        assertEquals(4, picks.size)
        assertEquals(2, mediaStoreIds(picks).count { it in 1L..8L })
        assertEquals(2, mediaStoreIds(picks).count { it in 11L..18L })
    }

    @Test fun `the largest events get their second pick first`() {
        // Four events: one pick each, then the largest and, of the equal ones, the earliest get a second.
        val items = event(10, 1, 8) + event(20, 2, 9) + event(30, 3, 8) + event(40, 4, 8)
        val picks = mediaStoreIds(pick(items))
        assertEquals(6, picks.size)
        assertEquals(2, picks.count { it in 20L..28L })
        assertEquals(2, picks.count { it in 10L..17L })
        assertEquals(1, picks.count { it in 30L..37L })
        assertEquals(1, picks.count { it in 40L..47L })
    }

    @Test fun `a busy month stops at six`() {
        val items = (1..8).flatMap { day -> event(day * 100L, day, 8) }
        val picks = pick(items)
        assertEquals(6, picks.size)
        assertEquals(6, mediaStoreIds(picks).map { it / 100 }.distinct().size)
    }

    @Test fun `a busy month picks from its largest events`() {
        // Seven events of eight and one of nine on the 20th: that event is picked from, the latest of the others are not.
        val others = (1..7).flatMap { day -> event(day * 100L, day, 8) }
        val picks = mediaStoreIds(pick(others + event(2000, 20, 9)))
        assertEquals(6, picks.size)
        assertEquals(1, picks.count { it >= 2000 })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), picks.filter { it < 2000 }.map { it / 100 })
    }

    @Test fun `a favourite wins its event`() {
        // The nine-photo event is the largest; without the favourite its middle photo would be picked.
        val favouriteEvent = event(1, 1, 9).map { if (it.id == MediaId.Local(9)) it.withFacts(isFavorite = true) else it }
        val others = (2..6).flatMap { day -> event(day * 100L, day * 4, 8) }
        val picks = pick(favouriteEvent + others)
        assertEquals(6, picks.size)
        assertEquals(listOf(MediaId.Local(9)), picks.filter { it in ids(1, 2, 3, 4, 5, 6, 7, 8, 9) })
    }

    @Test fun `the first event's first pick is nearest its middle`() {
        val times = listOf(at(1, 10), at(1, 10, 30), at(1, 11), at(1, 11, 30), at(1, 12), at(1, 12, 30), at(1, 13), at(1, 14))
        val items = times.mapIndexed { index, time -> item(index + 1L, time) }
        // The middle is 12:00, so photo 5 is the first pick; with no looks known, the second is the earliest left.
        assertEquals(ids(1, 5), pick(items))
    }

    @Test fun `the second pick of an event is the one that looks least like the first`() {
        val red = flatHash(l = 36, p = 20, q = 60)
        val nearRed = flatHash(l = 37, p = 20, q = 60)
        val blue = flatHash(l = 30, p = 60, q = 10)
        // Eight photos a minute apart: photo 4 is nearest the middle (3.5 minutes) and so the first pick.
        fun looks(blueId: Long) = event(1, 1, 8).map {
            val id = (it.id as MediaId.Local).mediaStoreId
            it.withFacts(thumbhash = when (id) { 4L -> red; blueId -> blue; else -> nearRed })
        }
        assertEquals(ids(4, 8), pick(looks(blueId = 8)))
        // Another photo differing most: the pick follows it.
        assertEquals(ids(1, 4), pick(looks(blueId = 1)))
    }

    @Test fun `picks are in capture order`() {
        // The larger event (the 20th) is picked from first, yet the earlier event's picks come first.
        val picks = mediaStoreIds(pick(event(1, 2, 8) + event(11, 20, 9)))
        assertEquals(4, picks.size)
        assertTrue(picks.take(2).all { it in 1L..8L })
        assertTrue(picks.drop(2).all { it in 11L..19L })
    }

    @Test fun `a change of city starts an event`() {
        // Two groups of eight within an hour; photos without a city do not split, the move to Potsdam does.
        val berlin = event(1, 1, 8).map { if (it.id in ids(2, 5)) it else it.withFacts(city = "Berlin") }
        val potsdam = event(11, 1, 8, hour = 11).map { it.withFacts(city = "Potsdam") }
        val picks = pick(berlin + potsdam)
        // One event would give two picks; two events give two picks each.
        assertEquals(4, picks.size)
        assertEquals(2, picks.count { it in ids(11, 12, 13, 14, 15, 16, 17, 18) })
    }

    @Test fun `a gap over three hours starts an event`() {
        val morning = event(1, 1, 8)
        // The next photos follow exactly three hours after the last (10:07): the same event of 16 photos, two picks.
        val sameEvent = event(11, 1, 8, hour = 13).map { it.copy(takenAt = it.takenAt.plusSeconds(7 * 60)) }
        assertEquals(2, pick(morning + sameEvent).size)
        // One second later, they are an event of their own.
        val laterEvent = sameEvent.map { it.copy(takenAt = it.takenAt.plusSeconds(1)) }
        assertEquals(4, pick(morning + laterEvent).size)
    }
}

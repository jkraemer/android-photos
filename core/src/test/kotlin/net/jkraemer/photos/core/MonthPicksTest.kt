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
        val items = listOf(
            item(1, at(1, 12)).copy(mimeType = "image/png"),
            item(2, at(5, 12)),
            item(3, at(10, 12)),
            item(4, at(15, 12)),
            item(5, at(20, 12)),
        )
        val checks = mapOf<MediaId, PhotoCheck>(
            MediaId.Local(3) to PhotoCheck(isScreenshot = true, isDocument = null),
            MediaId.Local(4) to PhotoCheck(isScreenshot = false, isDocument = true),
            MediaId.Local(5) to PhotoCheck(isScreenshot = false, isDocument = false),
        )
        assertEquals(ids(2, 5), pick(items, checks))
    }

    @Test fun `a month of only screenshots shows them`() {
        val items = listOf(
            item(1, at(1, 12)).copy(mimeType = "image/png"),
            item(2, at(10, 12)).copy(mimeType = "image/png"),
        )
        assertEquals(ids(1, 2), pick(items))
    }

    @Test fun `a month of only videos picks nothing`() {
        val items = listOf(item(1, at(1, 12), MediaKind.VIDEO), item(2, at(10, 12), MediaKind.VIDEO))
        assertEquals(emptyList<MediaId>(), pick(items))
    }

    @Test fun `three events of one day each give one pick each`() {
        val items = listOf(item(1, at(1, 12)), item(2, at(10, 12)), item(3, at(20, 12)))
        assertEquals(ids(1, 2, 3), pick(items))
    }

    @Test fun `two events give at most two picks each`() {
        val items = (1..5).map { item(it.toLong(), at(3, 10, it)) } + (6..10).map { item(it.toLong(), at(20, 10, it)) }
        val picks = pick(items)
        assertEquals(4, picks.size)
        assertEquals(2, picks.count { it in ids(1, 2, 3, 4, 5) })
        assertEquals(2, picks.count { it in ids(6, 7, 8, 9, 10) })
    }

    @Test fun `a busy month stops at six`() {
        // Eight events of two photos each.
        val items = (1..8).flatMap { day -> listOf(item(day * 10L, at(day, 10)), item(day * 10L + 1, at(day, 11))) }
        val picks = pick(items)
        assertEquals(6, picks.size)
        assertEquals(6, picks.map { (it as MediaId.Local).mediaStoreId / 10 }.distinct().size)
    }

    @Test fun `a busy month picks from its largest events`() {
        // Seven one-photo events and one of three on the 20th: that event is picked from, the latest single ones are not.
        val singles = (1..7).map { day -> item(day.toLong(), at(day, 12)) }
        val large = listOf(item(20, at(20, 10)), item(21, at(20, 11)), item(22, at(20, 12)))
        val picks = pick(singles + large)
        assertEquals(6, picks.size)
        assertEquals(1, picks.count { it in ids(20, 21, 22) })
        assertEquals(ids(1, 2, 3, 4, 5), picks.filter { it !in ids(20, 21, 22) })
    }

    @Test fun `a favourite wins its event`() {
        // The three-photo event is the largest; without the favourite its middle photo would be picked.
        val event = listOf(item(1, at(1, 10)), item(2, at(1, 11)), item(3, at(1, 12)).withFacts(isFavorite = true))
        val singles = (2..6).map { day -> item(day * 10L, at(day * 4, 12)) }
        val picks = pick(event + singles)
        assertEquals(6, picks.size)
        assertEquals(listOf(MediaId.Local(3)), picks.filter { it in ids(1, 2, 3) })
    }

    @Test fun `the first event's first pick is nearest its middle`() {
        val items = listOf(item(1, at(1, 10)), item(2, at(1, 12)), item(3, at(1, 13)), item(4, at(1, 14)))
        // The middle is 12:00, so photo 2 is the first pick; with no looks known, the second is the earliest left.
        assertEquals(ids(1, 2), pick(items))
    }

    @Test fun `the second pick of an event is the one that looks least like the first`() {
        val red = flatHash(l = 36, p = 20, q = 60)
        val nearRed = flatHash(l = 37, p = 20, q = 60)
        val blue = flatHash(l = 30, p = 60, q = 10)
        val items = listOf(
            item(1, at(1, 10)).withFacts(thumbhash = nearRed),
            item(2, at(1, 11)).withFacts(thumbhash = red),
            item(3, at(1, 12)).withFacts(thumbhash = blue),
        )
        assertEquals(ids(2, 3), pick(items))
        // Swapped looks: the earlier photo now differs most.
        val swapped = listOf(
            item(1, at(1, 10)).withFacts(thumbhash = blue),
            item(2, at(1, 11)).withFacts(thumbhash = red),
            item(3, at(1, 12)).withFacts(thumbhash = nearRed),
        )
        assertEquals(ids(1, 2), pick(swapped))
    }

    @Test fun `picks are in capture order`() {
        // The larger event (the 20th) is picked from first, yet the earlier single photo comes first.
        val items = listOf(item(1, at(2, 12)), item(2, at(20, 10)), item(3, at(20, 11)), item(4, at(20, 12)))
        assertEquals(ids(1, 2, 3), pick(items))
    }

    @Test fun `a change of city starts an event`() {
        // Four photos within an hour; the one without a city does not split, the move to Potsdam does.
        val items = listOf(
            item(1, at(1, 10, 0)).withFacts(city = "Berlin"),
            item(2, at(1, 10, 10)),
            item(3, at(1, 10, 20)).withFacts(city = "Berlin"),
            item(4, at(1, 10, 30)).withFacts(city = "Potsdam"),
        )
        // One event would give two picks from 1..3 and none of 4; two events give 4 a pick of its own.
        assertTrue(MediaId.Local(4) in pick(items))
        assertEquals(3, pick(items).size)
    }

    @Test fun `a gap over three hours starts an event`() {
        val items = listOf(item(1, at(1, 10)), item(2, at(1, 13)), item(3, at(1, 16, 1)))
        // 1 and 2 are three hours apart (one event), 3 comes more than three hours later.
        assertEquals(ids(1, 2, 3), pick(items))
        val oneEvent = listOf(item(1, at(1, 10)), item(2, at(1, 13)), item(3, at(1, 16)))
        assertEquals(2, pick(oneEvent).size)
    }
}

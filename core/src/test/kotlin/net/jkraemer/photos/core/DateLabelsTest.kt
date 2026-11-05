package net.jkraemer.photos.core

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DateLabelsTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val at = item(1, Instant.parse("2026-10-22T12:03:00Z"))
    private val uk = DateLabels(Locale.UK, berlin)
    private val de = DateLabels(Locale.GERMANY, berlin)

    @Test fun `LARGE floats the day`() = assertEquals("22 Oct 2026", uk.floating(ZoomLevel.LARGE, at))

    @Test fun `MEDIUM floats the month`() {
        assertEquals("October 2026", uk.floating(ZoomLevel.MEDIUM, at))
        assertEquals("Oktober 2026", de.floating(ZoomLevel.MEDIUM, at))
    }

    @Test fun `SMALL does not float`() = assertNull(uk.floating(ZoomLevel.SMALL, at))

    @Test fun `SMALL headers name the month short and its year`() {
        assertEquals(Headline("Oct", "2026"), uk.header(ZoomLevel.SMALL, at))
        assertEquals(Headline("Okt", "2026"), de.header(ZoomLevel.SMALL, at))
        assertNull(uk.header(ZoomLevel.LARGE, at))
    }

    @Test fun `a month heading names the month short and its year`() {
        assertEquals("Feb 2026", uk.monthHeading(YearMonth.of(2026, 2)))
        assertEquals("Okt 2026", de.monthHeading(YearMonth.of(2026, 10)))
    }

    @Test fun `timestamp is local date and time`() = assertEquals("22 Oct 2026, 14:03", uk.timestamp(at))

    @Test fun `info date is weekday, date and time`() =
        assertEquals("Thursday · 22 Oct 2026 · 10:00", uk.infoDate(item(1, Instant.parse("2026-10-22T08:00:00Z"))))

    @Test fun `labels show the photo's local day`() {
        val labels = DateLabels(Locale.UK, berlin)
        val item = item(1, Instant.parse("2026-10-31T20:00:00Z")).copy(utcOffset = ZoneOffset.ofHours(8))
        assertEquals("1 Nov 2026", labels.floating(ZoomLevel.LARGE, item))
        assertEquals(Headline("Nov", "2026"), labels.header(ZoomLevel.SMALL, item))
        assertTrue(labels.infoDate(item).startsWith("Sunday · 1 Nov 2026 · 04:00"))
    }
}

package net.jkraemer.photos.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaItemTest {
    @Test fun `uses DATE_TAKEN when present`() =
        assertEquals(Instant.ofEpochMilli(1_792_000_000_123), captureInstant(1_792_000_000_123, 1_000))

    @Test fun `falls back to DATE_MODIFIED when DATE_TAKEN is null`() =
        assertEquals(Instant.ofEpochSecond(1_792_000_000), captureInstant(null, 1_792_000_000))

    @Test fun `falls back to DATE_MODIFIED when DATE_TAKEN is zero`() =
        assertEquals(Instant.ofEpochSecond(1_792_000_000), captureInstant(0, 1_792_000_000))

    @Test fun `timeline is oldest first with ties broken by id`() {
        val t = Instant.parse("2026-10-22T12:00:00Z")
        val items = listOf(item(id = 3, t), item(id = 1, t.plusSeconds(60)), item(id = 2, t))
        assertEquals(listOf(2L, 3L, 1L), items.inTimelineOrder(ZoneOffset.UTC).map { it.mediaStoreId })
    }

    @Test fun mediaIdKeyRoundTrips() {
        val local = MediaId.Local(42)
        val remote = MediaId.Remote("ca982e34-a685-4cb8-9768-da50f8630d60")
        assertEquals(local, MediaId.ofKey(local.key))
        assertEquals(remote, MediaId.ofKey(remote.key))
    }

    @Test fun localIdsSortNumericallyAndBeforeRemote() =
        assertEquals(
            listOf(MediaId.Local(9), MediaId.Local(10), MediaId.Remote("a")),
            listOf(MediaId.Remote("a"), MediaId.Local(10), MediaId.Local(9)).sorted(),
        )

    @Test fun timelineTieBreakIsUnchangedForLocalIds() {
        val t = Instant.parse("2026-10-22T12:00:00Z")
        assertEquals(
            listOf(MediaId.Local(9), MediaId.Local(10)),
            listOf(item(10, t), item(9, t)).inTimelineOrder(ZoneOffset.UTC).map { it.id },
        )
    }

    @Test fun `a photo's own offset decides its local time`() {
        val at = Instant.parse("2026-10-26T17:30:00Z")
        val manila = item(1, at).copy(utcOffset = ZoneOffset.ofHours(8))
        assertEquals(LocalDateTime.parse("2026-10-27T01:30"), manila.capturedAt(ZoneId.of("Europe/Berlin")).toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-10-26T18:30"), item(2, at).capturedAt(ZoneId.of("Europe/Berlin")).toLocalDateTime())
    }

    @Test fun `order follows local capture time, not the instant`() {
        // 07:00 in UTC+8 on the 27th is 23:00Z on the 26th; 20:00 in UTC-5 on the 26th is 01:00Z on the 27th.
        val morningManila = item(1, Instant.parse("2026-10-26T23:00:00Z")).copy(utcOffset = ZoneOffset.ofHours(8))
        val eveningNewYork = item(2, Instant.parse("2026-10-27T01:00:00Z")).copy(utcOffset = ZoneOffset.ofHours(-5))
        assertEquals(listOf(eveningNewYork, morningManila), listOf(morningManila, eveningNewYork).inTimelineOrder(ZoneOffset.UTC))
    }

    @Test fun mediaStoreIdIsTheTwinForRemote() {
        val t = Instant.parse("2026-10-22T12:00:00Z")
        assertEquals(7L, remoteItem("a", t, localTwin = 7).mediaStoreId)
        assertNull(remoteItem("a", t, localTwin = null).mediaStoreId)
        assertEquals(5L, item(5, t).mediaStoreId)
    }

    @Test fun `only phone items not known to be backed up can be trashed`() {
        val t = Instant.parse("2026-10-22T12:00:00Z")
        assertTrue(item(1, t).canTrash)
        assertTrue(item(1, t).copy(presence = Presence.PHONE_ONLY).canTrash)
        assertFalse(item(1, t).copy(presence = Presence.PHONE_AND_SERVER).canTrash)
        assertFalse(remoteItem("a", t, localTwin = 7).copy(presence = Presence.SERVER_ONLY).canTrash)
    }
}

package net.jkraemer.photos.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(listOf(2L, 3L, 1L), items.inTimelineOrder().map { it.mediaStoreId })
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
            listOf(item(10, t), item(9, t)).inTimelineOrder().map { it.id },
        )
    }

    @Test fun mediaStoreIdIsTheTwinForRemote() {
        val t = Instant.parse("2026-10-22T12:00:00Z")
        assertEquals(7L, remoteItem("a", t, localTwin = 7).mediaStoreId)
        assertNull(remoteItem("a", t, localTwin = null).mediaStoreId)
        assertEquals(5L, item(5, t).mediaStoreId)
    }
}

package net.jkraemer.photos.core

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmichTest {
    private fun album(name: String, newestAt: String?) =
        ImmichAlbum("id-$name", name, if (newestAt == null) 0 else 1, newestAt?.let(Instant::parse), null)

    private val takenAt = Instant.parse("2026-05-29T04:15:36.827Z")

    private val details = ImmichAssetDetails(
        id = "a1", originalFileName = "IMG_4661.HEIC", mimeType = "image/heic",
        sizeBytes = 1_710_374, width = null, height = null, takenAt = takenAt,
        make = null, model = null, lensModel = null, focalLengthMm = null, fNumber = null,
        exposureTimeSeconds = null, iso = null, latitude = null, longitude = null,
    )

    private val file = LocalFile(5, "IMG_4661.HEIC", 1_710_374, Instant.parse("2026-05-29T04:15:37.000Z"), inCameraRoll = true)

    @Test fun version3_3IsSupported() {
        assertTrue(ServerVersion(3, 3, 5).isSupported)
        assertTrue(ServerVersion(3, 9, 0).isSupported)
        assertFalse(ServerVersion(3, 2, 9).isSupported)
        assertFalse(ServerVersion(4, 0, 0).isSupported)
        assertFalse(ServerVersion(2, 7, 4).isSupported)
        assertEquals("3.3.5", ServerVersion(3, 3, 5).toString())
    }

    @Test fun albumsSortNewestFirstEmptyLast() {
        val sorted = albumsInDisplayOrder(
            listOf(
                album("Sep", "2025-09-09T10:00:00Z"),
                album("A empty", null),
                album("May", "2026-05-29T10:00:00Z"),
                album("Oct", "2026-10-15T10:00:00Z"),
            ),
        )
        assertEquals(listOf("Oct", "May", "Sep", "A empty"), sorted.map { it.name })
    }

    @Test fun emptyAlbumsSortByName() {
        val sorted = albumsInDisplayOrder(listOf(album("B", null), album("A", null)))
        assertEquals(listOf("A", "B"), sorted.map { it.name })
    }

    @Test fun twinMatchesNameSizeAndTime() = assertEquals(file, matchLocalTwin(details, listOf(file)))

    @Test fun twinNeedsSameSize() =
        assertNull(matchLocalTwin(details, listOf(file.copy(sizeBytes = 1_710_375))))

    @Test fun twinNeedsSameName() =
        assertNull(matchLocalTwin(details, listOf(file.copy(displayName = "IMG_4662.HEIC"))))

    @Test fun twinRejectsTimeOffBy2s() =
        assertNull(matchLocalTwin(details, listOf(file.copy(takenAt = takenAt.plusSeconds(2)))))

    @Test fun `a camera-roll file wins over a copy elsewhere, in either order`() {
        val copy = file.copy(mediaStoreId = 9, inCameraRoll = false)
        assertEquals(file, matchLocalTwin(details, listOf(copy, file)))
        assertEquals(file, matchLocalTwin(details, listOf(file, copy)))
    }

    @Test fun albumItemsAreRemoteWithTwins() {
        val assets = listOf(
            ImmichAsset("late", Instant.parse("2026-05-29T10:00:00Z"), isImage = false, durationMs = 4000),
            ImmichAsset("early", Instant.parse("2026-05-29T09:00:00Z"), isImage = true, durationMs = 0),
        )
        val items = albumItems(assets, mapOf("early" to details.copy(id = "early")), mapOf("early" to file.copy(mediaStoreId = 7, inCameraRoll = false)), ZoneOffset.UTC)
        assertEquals(
            listOf(
                remoteItem("early", Instant.parse("2026-05-29T09:00:00Z"), localTwin = 7).copy(mimeType = "image/heic", presence = Presence.SERVER_ONLY),
                remoteItem("late", Instant.parse("2026-05-29T10:00:00Z"), MediaKind.VIDEO, durationMs = 4000).copy(presence = Presence.SERVER_ONLY),
            ),
            items,
        )
    }

    @Test fun albumItemsCarryTheCaptureOffset() {
        val assets = listOf(ImmichAsset("a", Instant.parse("2026-05-29T09:00:00Z"), isImage = true, durationMs = 0, utcOffset = ZoneOffset.ofHours(8)))
        assertEquals(ZoneOffset.ofHours(8), albumItems(assets, emptyMap(), emptyMap(), ZoneOffset.UTC).single().utcOffset)
    }

    @Test fun albumItemsCarryThePhotoFacts() {
        val facts = PhotoFacts(1.5f, null, "Germany", false, null)
        val assets = listOf(ImmichAsset("a", Instant.parse("2026-05-29T09:00:00Z"), isImage = true, durationMs = 0, facts = facts))
        assertEquals(facts, albumItems(assets, emptyMap(), emptyMap(), ZoneOffset.UTC).single().facts)
    }

    @Test fun `an album photo is on the phone only through a camera-roll twin`() {
        val t = Instant.parse("2026-05-29T09:00:00Z")
        val assets = listOf("a1", "a2", "a3").map { ImmichAsset(it, t, isImage = true, durationMs = 0) }
        val twins = mapOf(
            "a1" to file.copy(mediaStoreId = 1, inCameraRoll = true),
            "a2" to file.copy(mediaStoreId = 2, inCameraRoll = false),
        )
        val items = albumItems(assets, emptyMap(), twins, ZoneOffset.UTC).associateBy { it.id }
        assertEquals(Presence.PHONE_AND_SERVER, items.getValue(MediaId.Remote("a1")).presence)
        assertEquals(Presence.SERVER_ONLY, items.getValue(MediaId.Remote("a2")).presence)
        assertEquals(2L, items.getValue(MediaId.Remote("a2")).localTwin)
        assertEquals(Presence.SERVER_ONLY, items.getValue(MediaId.Remote("a3")).presence)
    }

    @Test fun albumItemsCarryTheStackCount() {
        val assets = listOf(ImmichAsset("a", Instant.parse("2026-05-29T09:00:00Z"), isImage = true, durationMs = 0, stackCount = 3))
        assertEquals(3, albumItems(assets, emptyMap(), emptyMap(), ZoneOffset.UTC).single().stackCount)
    }

    @Test fun nextCoverWraps() {
        val (a, b, c) = listOf("a", "b", "c").map { MediaId.Remote(it) }
        val all = listOf(a, b, c)
        assertEquals(a, nextCover(all, c))
        assertEquals(c, nextCover(all, b))
        assertEquals(a, nextCover(all, MediaId.Remote("x")))
        assertEquals(a, nextCover(all, null))
        assertEquals(a, nextCover(listOf(a), a))
        assertNull(nextCover(emptyList(), a))
    }
}

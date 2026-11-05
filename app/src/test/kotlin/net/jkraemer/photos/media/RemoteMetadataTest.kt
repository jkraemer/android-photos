package net.jkraemer.photos.media

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.FakeInfoSource
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.MediaMetadata
import net.jkraemer.photos.immich.ImmichException
import net.jkraemer.photos.item
import net.jkraemer.photos.remoteItem
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RemoteMetadataTest {
    private val at = Instant.parse("2026-10-22T08:00:00Z")
    private val details = ImmichAssetDetails(
        id = "abc",
        originalFileName = "IMG_4661.HEIC",
        mimeType = "image/heic",
        sizeBytes = 2_345_678,
        width = 4032,
        height = 3024,
        takenAt = at,
        make = "Apple",
        model = "iPhone 15 Pro",
        lensModel = "iPhone 15 Pro back triple camera 6.765mm f/1.78",
        focalLengthMm = 6.765,
        fNumber = 1.78,
        exposureTimeSeconds = 1.0 / 1058,
        iso = 64,
        latitude = 54.5021,
        longitude = 11.2312,
    )

    @Test fun `the server's details fill the info panel`() = assertEquals(
        MediaMetadata(
            "IMG_4661.HEIC", "image/heic",
            sizeBytes = 2_345_678, width = 4032, height = 3024,
            make = "Apple", model = "iPhone 15 Pro", lensModel = "iPhone 15 Pro back triple camera 6.765mm f/1.78",
            focalLengthMm = 6.765, fNumber = 1.78, exposureTimeSeconds = 1.0 / 1058, iso = 64,
            location = GeoPoint(54.5021, 11.2312),
        ),
        remoteMetadata(details, durationMs = 0),
    )

    @Test fun `a video keeps its duration`() =
        assertEquals(65_000L, remoteMetadata(details.copy(mimeType = "video/quicktime"), durationMs = 65_000).durationMs)

    @Test fun `coordinates that are no place on Earth give no location`() {
        assertNull(remoteMetadata(details.copy(latitude = 91.0), durationMs = 0).location)
        assertNull(remoteMetadata(details.copy(latitude = null, longitude = null), durationMs = 0).location)
    }

    private val library = FakeInfoSource(metadata = { MediaMetadata("library-${it.id.key}.jpg", it.mimeType) })

    @Test fun `items on the phone read their metadata from the phone's file`() = runBlocking {
        val source = PhoneOrServerInfoSource(library) { error("no server call for a local file") }
        assertEquals("library-abc.jpg", source.metadata(remoteItem("abc", at, localTwin = 7), withLocation = true).displayName)
        assertEquals("library-5.jpg", source.metadata(item(5, at), withLocation = true).displayName)
    }

    @Test fun `server-only items read the server's details`() = runBlocking {
        val asked = mutableListOf<String>()
        val source = PhoneOrServerInfoSource(library) { asked += it; details }
        val video = remoteItem("abc", at, MediaKind.VIDEO, durationMs = 65_000)
        assertEquals(remoteMetadata(details, 65_000), source.metadata(video, withLocation = false))
        assertEquals(listOf("abc"), asked)
    }

    @Test fun `server-only details that cannot be fetched leave the panel with what the item knows`() = runBlocking {
        val source = PhoneOrServerInfoSource(library) { throw IOException("offline") }
        assertEquals(MediaMetadata("", "image/jpeg"), source.metadata(remoteItem("abc", at), withLocation = true))
    }

    @Test fun `server details that cannot be read leave the panel with what the item knows`() = runBlocking {
        // What the client throws for a 2xx answer it cannot parse.
        val garbled = PhoneOrServerInfoSource(library) { throw ImmichException("/api/assets/abc: unreadable answer", JSONException("not an asset")) }
        assertEquals(MediaMetadata("", "image/jpeg"), garbled.metadata(remoteItem("abc", at), withLocation = true))
        val badDate = PhoneOrServerInfoSource(library) {
            throw ImmichException("/api/assets/abc: unreadable answer", DateTimeParseException("not a date", "yesterday", 0))
        }
        assertEquals(MediaMetadata("", "image/jpeg"), badDate.metadata(remoteItem("abc", at), withLocation = true))
    }
}

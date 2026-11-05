package net.jkraemer.photos.immich

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AlbumRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val local = FakeLocalFiles()
    private lateinit var storeDir: File
    private lateinit var repository: AlbumRepository
    private val requests = mutableListOf<String>()
    private val zone = MutableStateFlow<ZoneId>(ZoneOffset.UTC)

    private val assetWithDetails = "ca982e34-a685-4cb8-9768-da50f8630d60"
    private val assetWithoutDetails = "22aab424-2001-4e5a-aa07-c48e88016bcc"
    private val twin = LocalFile(7, "IMG_1234.JPG", 426571, Instant.parse("2026-10-15T13:14:22Z"), inCameraRoll = true)

    private fun fixture(name: String) = javaClass.getResource("/immich/$name")!!.readText()

    // The fixture's first search page announces a second one; one page is enough here.
    private fun lastSearchPage() = fixture("search.json").replace(Regex("\"nextCursor\": *\"c1\""), "\"nextCursor\": null")

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.path!!
                val path = request.path!!
                val body = when {
                    path == "/api/albums" -> fixture("albums.json")
                    path.startsWith("/api/timeline/buckets") -> fixture("buckets.json")
                    path.startsWith("/api/timeline/bucket") -> fixture("bucket.json")
                    path == "/api/search/metadata" -> lastSearchPage()
                    path == "/api/assets/$assetWithDetails" -> firstSearchItem()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        val connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        storeDir = File(tmp.root, "immich")
        repository = AlbumRepository(ImmichClient(OkHttpClient(), { connection }), local, storeDir, zone)
    }

    @After fun stop() {
        runCatching { server.shutdown() }
    }

    /** The album's items, without the zone they are ordered in. */
    private fun itemsOf(albumId: String) = repository.albumItems(albumId).map { it?.items }

    private fun firstSearchItem() =
        JSONObject(lastSearchPage()).getJSONObject("assets").getJSONArray("items").getJSONObject(0).toString()

    private fun storedAlbum(name: String) = ImmichAlbum("stored-id", name, 1, Instant.parse("2026-01-01T00:00:00Z"), null)

    private val storedJson =
        """[{"id":"stored-id","name":"Stored","assetCount":1,"newestAt":null,"coverAssetId":null}]"""

    private fun storeAlbums() {
        storeDir.mkdirs()
        File(storeDir, "albums.json").writeText(storedJson)
    }

    @Test fun albumsShowStoredThenFresh() = runBlocking {
        storeAlbums()
        val emissions = withTimeout(10_000) { repository.albums().take(2).toList() }
        assertEquals(listOf("Stored"), emissions[0]!!.map { it.name })
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), emissions[1]!!.map { it.name })
    }

    @Test fun albumsOfflineKeepStored() = runBlocking {
        storeAlbums()
        server.shutdown()
        val emissions = withTimeout(10_000) { repository.albums().toList() }
        assertEquals(1, emissions.size)
        assertEquals(listOf("Stored"), emissions[0]!!.map { it.name })
    }

    @Test fun neverLoadedAlbumsStartNull() = runBlocking {
        server.shutdown()
        assertEquals(listOf(null), withTimeout(10_000) { repository.albums().toList() })
    }

    @Test fun itemsGetTwinFromLocalFiles() = runBlocking {
        local.files = listOf(twin)
        val items = itemsOf("album-1").nonNull().first { it.any { i -> i.localTwin != null } }
        val withTwin = items.single { it.id == MediaId.Remote(assetWithDetails) }
        assertEquals(7L, withTwin.localTwin)
        assertEquals(Presence.PHONE_AND_SERVER, withTwin.presence)
    }

    @Test fun twinOutsideTheCameraRollIsNotOnThePhone() = runBlocking {
        local.files = listOf(twin.copy(inCameraRoll = false))
        val items = itemsOf("album-1").nonNull().first { it.any { i -> i.localTwin != null } }
        assertEquals(Presence.SERVER_ONLY, items.single { it.id == MediaId.Remote(assetWithDetails) }.presence)
    }

    @Test fun twinDisappearsOnMediaStoreChange() = runBlocking {
        local.files = listOf(twin)
        val emissions = itemsOf("album-1").produceIn(this)
        try {
            val withTwin = withTimeout(10_000) { emissions.receiveUntil { items -> items?.any { it.localTwin == 7L } == true }!! }
            assertEquals(MediaId.Remote(assetWithDetails), withTwin.single { it.localTwin == 7L }.id)
            local.files = emptyList()
            local.changed.emit(Unit)
            val without = withTimeout(10_000) { emissions.receiveUntil { items -> items?.none { it.localTwin != null } == true }!! }
            assertTrue(without.any { it.id == MediaId.Remote(assetWithDetails) })
            assertNull(without.single { it.id == MediaId.Remote(assetWithDetails) }.localTwin)
        } finally {
            emissions.cancel()
        }
    }

    @Test fun assetsWithoutDetailsStayInAlbum() = runBlocking {
        val items = itemsOf("album-1").nonNull().first { it.size == 3 && storeDir.resolve("album-album-1.json").exists() }
        val other = items.single { it.id == MediaId.Remote(assetWithoutDetails) }
        assertNull(other.localTwin)
        assertEquals(MediaKind.VIDEO, other.kind)
        assertEquals("video/mp4", other.mimeType)
    }

    @Test fun storedItemsShowWhenOffline() = runBlocking {
        itemsOf("album-1").nonNull().first { storeDir.resolve("album-album-1.json").exists() }
        server.shutdown()
        local.files = listOf(twin)
        val items = withTimeout(10_000) { itemsOf("album-1").nonNull().first() }
        assertEquals(3, items.size)
        assertEquals(7L, items.single { it.id == MediaId.Remote(assetWithDetails) }.localTwin)
    }

    @Test fun storedItemsKeepTheirCaptureOffset() = runBlocking {
        itemsOf("album-1").nonNull().first { storeDir.resolve("album-album-1.json").exists() }
        server.shutdown()
        val items = withTimeout(10_000) { itemsOf("album-1").nonNull().first() }
        assertEquals(ZoneOffset.UTC, items.single { it.id == MediaId.Remote(assetWithDetails) }.utcOffset)
        assertEquals(ZoneOffset.ofHours(8), items.single { it.id == MediaId.Remote(assetWithoutDetails) }.utcOffset)
    }

    @Test fun storedAlbumWithoutOffsetsStillReads() = runBlocking {
        storeDir.mkdirs()
        File(storeDir, "album-album-1.json").writeText(
            """{"assets":[{"id":"x","takenAt":"2026-10-15T13:14:22Z","isImage":true,"durationMs":0}],"details":[]}""",
        )
        server.shutdown()
        val items = withTimeout(10_000) { itemsOf("album-1").nonNull().first() }
        assertNull(items.single().utcOffset)
    }

    @Test fun itemsReSortInANewZone() = runBlocking {
        // "x" is 10:00 on its own clock; "y", without an offset, is 12:00 in UTC and 07:00 in New York.
        storeDir.mkdirs()
        File(storeDir, "album-album-1.json").writeText(
            """{"assets":[{"id":"x","takenAt":"2026-10-20T10:00:00Z","isImage":true,"durationMs":0,"utcOffsetSeconds":0},""" +
                """{"id":"y","takenAt":"2026-10-20T12:00:00Z","isImage":true,"durationMs":0}],"details":[]}""",
        )
        server.shutdown()
        val emissions = repository.albumItems("album-1").produceIn(this)
        try {
            val utc = withTimeout(10_000) { emissions.receiveUntil { it != null }!! }
            assertEquals(ZoneOffset.UTC, utc.zone)
            assertEquals(listOf(MediaId.Remote("x"), MediaId.Remote("y")), utc.items.map { it.id })
            zone.value = ZoneId.of("America/New_York")
            // The zone comes with the list ordered in it, never before.
            val newYork = withTimeout(10_000) { emissions.receiveUntil { it?.zone != ZoneOffset.UTC }!! }
            assertEquals(ZoneId.of("America/New_York"), newYork.zone)
            assertEquals(listOf(MediaId.Remote("y"), MediaId.Remote("x")), newYork.items.map { it.id })
        } finally {
            emissions.cancel()
        }
    }

    @Test fun unknownAlbumOfflineEmitsNull() = runBlocking {
        server.shutdown()
        assertNull(withTimeout(10_000) { itemsOf("album-1").first() })
    }

    @Test fun detailsComeFromStoreWhenKnown() = runBlocking {
        itemsOf("album-1").nonNull().first { storeDir.resolve("album-album-1.json").exists() }
        requests.clear()
        assertEquals("IMG_1234.JPG", repository.details(assetWithDetails).originalFileName)
        assertTrue(requests.isEmpty())
    }

    @Test fun detailsFallBackToAssetEndpoint() = runBlocking {
        assertEquals("IMG_1234.JPG", repository.details(assetWithDetails).originalFileName)
        assertEquals(listOf("/api/assets/$assetWithDetails"), requests)
    }

    @Test fun malformedAnswerKeepsStoredAlbums() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody("""[{"id":"x"}]""")
        }
        storeAlbums()
        val emissions = withTimeout(10_000) { repository.albums().toList() }
        assertEquals(listOf("Stored"), emissions.single()!!.map { it.name })
        assertEquals(storedJson, File(storeDir, "albums.json").readText())
    }

    @Test fun failedWriteStillEmitsFreshAlbums() = runBlocking {
        tmp.root.resolve("immich").writeText("a file where the store directory should be")
        val emissions = withTimeout(10_000) { repository.albums().toList() }
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), emissions.last()!!.map { it.name })
    }

    @Test fun failedWriteStillEmitsFreshItems() = runBlocking {
        tmp.root.resolve("immich").writeText("a file where the store directory should be")
        val items = withTimeout(10_000) { itemsOf("album-1").nonNull().first { it.size == 3 } }
        assertEquals(3, items.size)
    }

    @Test fun unreadableStoredFileCountsAsAbsent() = runBlocking {
        server.shutdown()
        File(storeDir, "albums.json").mkdirs() // a directory cannot be read as text
        assertEquals(listOf(null), withTimeout(10_000) { repository.albums().toList() })
    }

    @Test fun clearDropsStoredData() = runBlocking {
        repository.albums().toList()
        assertTrue(File(storeDir, "albums.json").exists())
        repository.clear()
        assertFalse(File(storeDir, "albums.json").exists())
        server.shutdown()
        assertEquals(listOf(null), withTimeout(10_000) { repository.albums().toList() })
    }
}

private fun Flow<List<MediaItem>?>.nonNull() = filterNotNull()

private suspend fun <T> ReceiveChannel<T>.receiveUntil(test: (T) -> Boolean): T {
    while (true) {
        val next = receive()
        if (test(next)) return next
    }
}

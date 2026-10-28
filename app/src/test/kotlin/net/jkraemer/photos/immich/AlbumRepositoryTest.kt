package net.jkraemer.photos.immich

import java.io.File
import java.time.Instant
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class FakeLocalFiles(var files: List<LocalFile> = emptyList()) : LocalFiles {
    val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    var asked = 0

    override suspend fun named(names: Collection<String>): List<LocalFile> {
        asked++
        return files.filter { it.displayName in names }
    }

    override fun changes() = changed
}

@RunWith(RobolectricTestRunner::class)
class AlbumRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val local = FakeLocalFiles()
    private lateinit var storeDir: File
    private lateinit var repository: AlbumRepository
    private val requests = mutableListOf<String>()

    private val ownAsset = "ca982e34-a685-4cb8-9768-da50f8630d60"
    private val otherUsersAsset = "22aab424-2001-4e5a-aa07-c48e88016bcc"
    private val twin = LocalFile(7, "IMG_1234.JPG", 426571, Instant.parse("2026-10-15T13:14:22Z"))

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
                    path == "/api/assets/$ownAsset" -> firstSearchItem()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
        val connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        storeDir = File(tmp.root, "immich")
        repository = AlbumRepository(ImmichClient(OkHttpClient(), { connection }), local, storeDir)
    }

    @After fun stop() {
        runCatching { server.shutdown() }
    }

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
        val items = repository.albumItems("album-1").nonNull().first { it.any { i -> i.localTwin != null } }
        assertEquals(7L, items.single { it.id == MediaId.Remote(ownAsset) }.localTwin)
    }

    @Test fun twinDisappearsOnMediaStoreChange() = runBlocking {
        local.files = listOf(twin)
        val emissions = repository.albumItems("album-1").produceIn(this)
        try {
            val withTwin = withTimeout(10_000) { emissions.receiveUntil { items -> items?.any { it.localTwin == 7L } == true }!! }
            assertEquals(MediaId.Remote(ownAsset), withTwin.single { it.localTwin == 7L }.id)
            local.files = emptyList()
            local.changed.emit(Unit)
            val without = withTimeout(10_000) { emissions.receiveUntil { items -> items?.none { it.localTwin != null } == true }!! }
            assertTrue(without.any { it.id == MediaId.Remote(ownAsset) })
            assertNull(without.single { it.id == MediaId.Remote(ownAsset) }.localTwin)
        } finally {
            emissions.cancel()
        }
    }

    @Test fun otherUsersAssetsStayInAlbum() = runBlocking {
        val items = repository.albumItems("album-1").nonNull().first { it.size == 3 && storeDir.resolve("album-album-1.json").exists() }
        val other = items.single { it.id == MediaId.Remote(otherUsersAsset) }
        assertNull(other.localTwin)
        assertEquals(MediaKind.VIDEO, other.kind)
        assertEquals("video/mp4", other.mimeType)
    }

    @Test fun storedItemsShowWhenOffline() = runBlocking {
        repository.albumItems("album-1").nonNull().first { storeDir.resolve("album-album-1.json").exists() }
        server.shutdown()
        local.files = listOf(twin)
        val items = withTimeout(10_000) { repository.albumItems("album-1").nonNull().first() }
        assertEquals(3, items.size)
        assertEquals(7L, items.single { it.id == MediaId.Remote(ownAsset) }.localTwin)
    }

    @Test fun unknownAlbumOfflineEmitsNull() = runBlocking {
        server.shutdown()
        assertNull(withTimeout(10_000) { repository.albumItems("album-1").first() })
    }

    @Test fun detailsComeFromStoreWhenKnown() = runBlocking {
        repository.albumItems("album-1").nonNull().first { storeDir.resolve("album-album-1.json").exists() }
        requests.clear()
        assertEquals("IMG_1234.JPG", repository.details(ownAsset).originalFileName)
        assertTrue(requests.isEmpty())
    }

    @Test fun detailsFallBackToAssetEndpoint() = runBlocking {
        assertEquals("IMG_1234.JPG", repository.details(ownAsset).originalFileName)
        assertEquals(listOf("/api/assets/$ownAsset"), requests)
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
        val items = withTimeout(10_000) { repository.albumItems("album-1").nonNull().first { it.size == 3 } }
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

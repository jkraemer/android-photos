package net.jkraemer.photos

import androidx.lifecycle.viewModelScope
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.immich.AlbumRepository
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.FakeLocalFiles
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.immich.PhotoChecks
import net.jkraemer.photos.immich.TimelineRepository
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AlbumsViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server = fakeImmichServer()
    private val connection = MutableStateFlow<ImmichConnection?>(null)
    private lateinit var store: ConnectionStore
    private lateinit var storeDir: File
    private lateinit var timelineDir: File
    private lateinit var checks: PhotoChecks
    private lateinit var viewModel: AlbumsViewModel

    private val otherServers = mutableListOf<MockWebServer>()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        store = ConnectionStore(tmp.newFolder("no-backup"))
        storeDir = File(tmp.root, "immich")
        timelineDir = File(tmp.root, "immich-timeline")
        val client = ImmichClient(OkHttpClient()) { connection.value }
        val repository = AlbumRepository(client, FakeLocalFiles(), storeDir, flowOf(ZoneOffset.UTC))
        val timeline = TimelineRepository(client, timelineDir) { connection.value?.serverUrl }
        checks = PhotoChecks(client, timelineDir) { connection.value?.serverUrl }
        viewModel = AlbumsViewModel(repository, timeline, checks, store, connection)
    }

    @After fun tearDown() {
        // Loads still running resume on Main from IO threads, which must not happen while Main is reset.
        runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        server.shutdown()
        otherServers.forEach { it.shutdown() }
    }

    private val albumsFile get() = File(storeDir, "albums.json")

    /** Stands for the stored server timeline: clearing it deletes every file in its directory. */
    private val timelineFile get() = File(timelineDir, "state.json")

    private fun storeTimeline() {
        timelineDir.mkdirs()
        timelineFile.writeText("{}")
    }

    /** Stores a check of one photo for [c]'s server and loads it. */
    private fun loadChecks(c: ImmichConnection) = runBlocking {
        timelineDir.mkdirs()
        val check = JSONObject().put("id", MediaId.Remote("x").key).put("isScreenshot", true).put("isDocument", JSONObject.NULL)
        File(timelineDir, "checks.json").writeText(JSONObject().put("serverUrl", c.serverUrl).put("checks", JSONArray().put(check)).toString())
        checks.load()
        assertEquals(setOf(MediaId.Remote("x")), checks.checks.value.keys)
    }

    private fun awaitConnection(c: ImmichConnection?) = runBlocking { withTimeout(10_000) { viewModel.connection.first { it == c } } }

    private fun awaitStoredAlbums() = runBlocking { withTimeout(10_000) { while (!albumsFile.exists()) delay(10) } }

    private val working get() = ImmichConnection(server.serverUrl(), "test-key")

    private fun albumNames() = runBlocking { withTimeout(10_000) { viewModel.albums.first { it != null } }!!.map { it.name } }

    @Test fun `without a connection there are no albums to load`() {
        viewModel.loadAlbums()
        assertNull(viewModel.connection.value)
        assertNull(viewModel.albums.value)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a saved connection is stored and its albums load`() {
        viewModel.save(working)
        awaitConnection(working)
        assertEquals(working, store.load())
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), albumNames())
    }

    @Test fun `disconnecting drops the connection and the stored albums`() {
        viewModel.save(working)
        albumNames()
        awaitStoredAlbums()
        viewModel.disconnect()
        assertNull(viewModel.connection.value)
        assertNull(viewModel.albums.value)
        runBlocking { withTimeout(10_000) { while (store.load() != null || albumsFile.exists()) delay(10) } }
    }

    @Test fun `a disconnect during a refresh leaves nothing stored, even when Albums is opened again`() {
        server.shutdown()
        server = fakeImmichServer(albumsDelayMs = 500)
        viewModel.save(working)
        awaitConnection(working)
        runBlocking { withTimeout(10_000) { while (server.requestCount == 0) delay(10) } }
        viewModel.disconnect()
        viewModel.loadAlbums()
        // Past the time the delayed answers (the first refresh's and any second one's) arrive.
        runBlocking { delay(1_500) }
        assertFalse(albumsFile.exists())
        assertNull(viewModel.albums.value)
        assertNull(store.load())
    }

    @Test fun `another server's stored albums are dropped before its own load`() {
        viewModel.save(working)
        albumNames()
        awaitStoredAlbums()
        // A server whose album list cannot be had: whatever shows would be the old server's.
        val other = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(500)
            }
            start()
        }.also { otherServers += it }
        val moved = ImmichConnection(other.serverUrl(), "test-key")
        viewModel.save(moved)
        assertNull(viewModel.albums.value)
        awaitConnection(moved)
        runBlocking { withTimeout(10_000) { while (other.requestCount == 0) delay(10) } }
        assertNull(viewModel.albums.value)
        assertFalse(albumsFile.exists())
        assertEquals(moved, store.load())
    }

    @Test fun `a new key for the same server keeps its stored albums and timeline`() {
        viewModel.save(working)
        albumNames()
        awaitStoredAlbums()
        storeTimeline()
        viewModel.save(working.copy(apiKey = "new-key"))
        awaitConnection(working.copy(apiKey = "new-key"))
        assertTrue(albumsFile.exists())
        assertTrue(timelineFile.exists())
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), albumNames())
    }

    @Test fun `disconnect clears the stored timeline`() {
        storeTimeline()
        viewModel.save(working)
        awaitConnection(working)
        viewModel.disconnect()
        runBlocking { withTimeout(10_000) { while (timelineFile.exists()) delay(10) } }
    }

    @Test fun `saving another server clears the stored timeline`() {
        storeTimeline()
        viewModel.save(working)
        awaitConnection(working)
        val other = fakeImmichServer().also { otherServers += it }
        val moved = ImmichConnection(other.serverUrl(), "test-key")
        viewModel.save(moved)
        awaitConnection(moved)
        assertFalse(timelineFile.exists())
    }

    @Test fun `disconnect forgets the photo checks`() {
        viewModel.save(working)
        awaitConnection(working)
        loadChecks(working)
        viewModel.disconnect()
        runBlocking { withTimeout(10_000) { checks.checks.first { it.isEmpty() } } }
    }

    @Test fun `saving another server forgets the photo checks`() {
        viewModel.save(working)
        awaitConnection(working)
        loadChecks(working)
        val other = fakeImmichServer().also { otherServers += it }
        val moved = ImmichConnection(other.serverUrl(), "test-key")
        viewModel.save(moved)
        awaitConnection(moved)
        assertEquals(emptyMap<MediaId, Any>(), checks.checks.value)
    }

    @Test fun `opens and closes an album`() {
        viewModel.openAlbum("a1")
        assertEquals("a1", viewModel.openAlbumId.value)
        viewModel.closeAlbum()
        assertNull(viewModel.openAlbumId.value)
    }

    private fun albumFile(id: String) = File(storeDir, "album-$id.json")

    /** Stores album [id] with one photo, asset [assetId]. */
    private fun storeAlbum(id: String, assetId: String) {
        storeDir.mkdirs()
        albumFile(id).writeText(
            """{"assets":[{"id":"$assetId","takenAt":"2026-10-20T10:00:00Z","isImage":true,"durationMs":0}],"details":[]}""",
        )
    }

    private fun awaitAlbumItemIds() =
        runBlocking { withTimeout(10_000) { viewModel.albumItems.first { it != null } } }!!.items.map { it.id }

    @Test fun `an open album shows its items, at the top and at LARGE`() {
        storeAlbum("a1", "asset-1")
        viewModel.openAlbum("a1")
        assertEquals(listOf(MediaId.Remote("asset-1")), awaitAlbumItemIds())
        assertEquals(GridAnchor(itemId = null, pinnedToBottom = false, revealRequest = 1), viewModel.albumGridAnchor.value)
        assertEquals(ZoomLevel.LARGE, viewModel.albumZoomLevel.value)
        assertNull(viewModel.openAlbumItemId.value)
    }

    @Test fun `each album starts over with its own items and grid`() {
        storeAlbum("a1", "asset-1")
        storeAlbum("a2", "asset-2")
        viewModel.openAlbum("a1")
        awaitAlbumItemIds()
        viewModel.setAlbumZoomLevel(ZoomLevel.MEDIUM)
        viewModel.anchorAlbumGrid(viewModel.albumGridAnchor.value.copy(itemId = MediaId.Remote("asset-1"), pinnedToBottom = true))
        viewModel.openAlbumItem(MediaId.Remote("asset-1"))
        viewModel.closeAlbum()
        assertNull(viewModel.albumItems.value)
        assertNull(viewModel.openAlbumItemId.value)
        viewModel.openAlbum("a2")
        assertEquals(listOf(MediaId.Remote("asset-2")), awaitAlbumItemIds())
        assertEquals(GridAnchor(itemId = null, pinnedToBottom = false, revealRequest = 2), viewModel.albumGridAnchor.value)
        assertEquals(ZoomLevel.LARGE, viewModel.albumZoomLevel.value)
    }

    @Test fun `an album grid stops at 5 columns`() {
        viewModel.setAlbumZoomLevel(ZoomLevel.MONTHS)
        assertEquals(ZoomLevel.MEDIUM, viewModel.albumZoomLevel.value)
    }

    @Test fun `closing an album's photo anchors the album grid at the one last viewed`() {
        storeAlbum("a1", "asset-1")
        viewModel.openAlbum("a1")
        viewModel.openAlbumItem(MediaId.Remote("asset-1"))
        assertEquals(MediaId.Remote("asset-1"), viewModel.openAlbumItemId.value)
        val opened = viewModel.albumGridAnchor.value.revealRequest
        viewModel.closeAlbumItem(MediaId.Remote("asset-1"))
        assertNull(viewModel.openAlbumItemId.value)
        assertEquals(
            GridAnchor(MediaId.Remote("asset-1"), pinnedToBottom = false, revealRequest = opened + 1),
            viewModel.albumGridAnchor.value,
        )
    }

    @Test fun `a report older than closeAlbumItem is dropped`() {
        storeAlbum("a1", "asset-1")
        viewModel.openAlbum("a1")
        val before = viewModel.albumGridAnchor.value.revealRequest
        viewModel.closeAlbumItem(MediaId.Remote("asset-1"))
        val closed = viewModel.albumGridAnchor.value
        viewModel.anchorAlbumGrid(GridAnchor(itemId = null, pinnedToBottom = true, revealRequest = before))
        assertEquals(closed, viewModel.albumGridAnchor.value)
    }

    @Test fun `the album grid's own reports keep the reveal request`() {
        storeAlbum("a1", "asset-1")
        viewModel.openAlbum("a1")
        val report = viewModel.albumGridAnchor.value.copy(itemId = MediaId.Remote("asset-1"), pinnedToBottom = true)
        viewModel.anchorAlbumGrid(report)
        assertEquals(report, viewModel.albumGridAnchor.value)
        viewModel.closeAlbumItem(MediaId.Remote("asset-1"))
        assertEquals(report.revealRequest + 1, viewModel.albumGridAnchor.value.revealRequest)
    }

    @Test fun `an open album's items come from the server and are stored`() {
        viewModel.save(working)
        awaitConnection(working)
        viewModel.openAlbum("a1")
        runBlocking { withTimeout(10_000) { viewModel.albumItems.first { it?.items?.size == 3 } } }
        assertTrue(albumFile("a1").exists())
    }

    @Test fun `a disconnect during an album's refresh leaves nothing stored`() {
        server.shutdown()
        server = fakeImmichServer(albumDelayMs = 500)
        viewModel.save(working)
        awaitConnection(working)
        viewModel.openAlbum("a1")
        runBlocking { withTimeout(10_000) { while (server.requestCount < 2 || viewModel.albums.value == null) delay(10) } }
        viewModel.disconnect()
        assertNull(viewModel.albumItems.value)
        // Past the time the delayed answer arrives.
        runBlocking { delay(1_500) }
        assertFalse(albumFile("a1").exists())
    }

    @Test fun `closing the album ends selecting`() {
        storeAlbum("a1", "asset-1")
        viewModel.openAlbum("a1")
        awaitAlbumItemIds()
        viewModel.albumSelection.start(MediaId.Remote("asset-1"))
        viewModel.closeAlbum()
        assertNull(viewModel.albumSelection.selected.value)
    }

    @Test fun `opening another album ends selecting`() {
        storeAlbum("a1", "asset-1")
        storeAlbum("a2", "asset-2")
        viewModel.openAlbum("a1")
        awaitAlbumItemIds()
        viewModel.albumSelection.start(MediaId.Remote("asset-1"))
        viewModel.openAlbum("a2")
        assertNull(viewModel.albumSelection.selected.value)
    }

    @Test fun `items gone from the album leave the selection`() {
        server.shutdown()
        server = fakeImmichServer(albumDelayMs = 500)
        storeAlbum("a1", "asset-1")
        viewModel.save(working)
        awaitConnection(working)
        viewModel.openAlbum("a1")
        awaitAlbumItemIds()
        viewModel.albumSelection.start(MediaId.Remote("asset-1"))
        runBlocking { withTimeout(10_000) { viewModel.albumItems.first { it?.items?.size == 3 } } }
        assertNull(viewModel.albumSelection.selected.value)
    }
}

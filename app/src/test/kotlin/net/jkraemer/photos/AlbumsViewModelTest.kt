package net.jkraemer.photos

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.immich.AlbumRepository
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.FakeLocalFiles
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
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
    private lateinit var viewModel: AlbumsViewModel

    private val otherServers = mutableListOf<MockWebServer>()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        store = ConnectionStore(tmp.newFolder("no-backup"))
        storeDir = File(tmp.root, "immich")
        val repository = AlbumRepository(ImmichClient(OkHttpClient()) { connection.value }, FakeLocalFiles(), storeDir)
        viewModel = AlbumsViewModel(repository, store, connection)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        server.shutdown()
        otherServers.forEach { it.shutdown() }
    }

    private val albumsFile get() = File(storeDir, "albums.json")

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

    @Test fun `a new key for the same server keeps its stored albums`() {
        viewModel.save(working)
        albumNames()
        awaitStoredAlbums()
        viewModel.save(working.copy(apiKey = "new-key"))
        awaitConnection(working.copy(apiKey = "new-key"))
        assertTrue(albumsFile.exists())
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), albumNames())
    }

    @Test fun `opens and closes an album`() {
        viewModel.openAlbum("a1")
        assertEquals("a1", viewModel.openAlbumId.value)
        viewModel.closeAlbum()
        assertNull(viewModel.openAlbumId.value)
    }
}

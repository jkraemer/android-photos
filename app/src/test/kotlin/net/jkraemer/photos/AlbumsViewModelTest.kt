package net.jkraemer.photos

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private val server = fakeImmichServer()
    private val connection = MutableStateFlow<ImmichConnection?>(null)
    private lateinit var store: ConnectionStore
    private lateinit var storeDir: File
    private lateinit var viewModel: AlbumsViewModel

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
    }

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
        assertEquals(working, store.load())
        assertEquals(working, viewModel.connection.value)
        viewModel.loadAlbums()
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), albumNames())
    }

    @Test fun `disconnecting drops the connection and the stored albums`() = runBlocking {
        viewModel.save(working)
        viewModel.loadAlbums()
        albumNames()
        withTimeout(10_000) { while (!File(storeDir, "albums.json").exists()) Thread.sleep(10) }
        viewModel.disconnect()
        withTimeout(10_000) { viewModel.connection.first { it == null } }
        assertNull(store.load())
        assertNull(viewModel.albums.value)
        assertFalse(File(storeDir, "albums.json").exists())
    }

    @Test fun `opens and closes an album`() {
        viewModel.openAlbum("a1")
        assertEquals("a1", viewModel.openAlbumId.value)
        viewModel.closeAlbum()
        assertNull(viewModel.openAlbumId.value)
    }
}

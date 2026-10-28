package net.jkraemer.photos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.immich.AlbumRepository
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichConnection

/**
 * The Albums side's state. [activeConnection] is the application's, which the
 * HTTP client reads on every request, so a connection saved here works at once.
 */
class AlbumsViewModel(
    private val repository: AlbumRepository,
    private val store: ConnectionStore,
    private val activeConnection: MutableStateFlow<ImmichConnection?>,
) : ViewModel() {
    val connection: StateFlow<ImmichConnection?> = activeConnection.asStateFlow()

    private val _albums = MutableStateFlow<List<ImmichAlbum>?>(null)

    /** The album list, stored or fresh; null until the first load finds one. */
    val albums: StateFlow<List<ImmichAlbum>?> = _albums.asStateFlow()

    private val _openAlbumId = MutableStateFlow<String?>(null)
    val openAlbumId: StateFlow<String?> = _openAlbumId.asStateFlow()

    private var loading: Job? = null

    /** Saves and disconnects still running; serialised, and no load starts while one is. */
    private val changes = Mutex()
    private var pendingChanges = 0

    /** Shows the stored list, then refreshes it from the server; the Albums screen asks each time it appears. */
    fun loadAlbums() {
        // A cancelled load still runs until its request returns; it counts until it has finished.
        if (activeConnection.value == null || pendingChanges > 0 || loading?.isCompleted == false) return
        loading = viewModelScope.launch {
            repository.albums().collect { albums -> if (albums != null) _albums.value = albums }
        }
    }

    /**
     * Stores [c] and loads its albums. Another server's stored albums are
     * dropped first, so they never show as the new server's.
     */
    fun save(c: ImmichConnection) {
        val otherServer = activeConnection.value?.let { it.serverUrl != c.serverUrl } == true
        loading?.cancel()
        if (otherServer) _albums.value = null
        change {
            loading?.cancelAndJoin()
            withContext(Dispatchers.IO) {
                if (otherServer) repository.clear()
                store.save(c)
            }
            activeConnection.value = c
        }
    }

    /**
     * Forgets the server and its stored albums. The connection goes at once,
     * so no new load can start; the running one is stopped before the clear,
     * since it would store its list again after it.
     */
    fun disconnect() {
        activeConnection.value = null
        loading?.cancel()
        _albums.value = null
        _openAlbumId.value = null
        change {
            withContext(Dispatchers.IO) { store.clear() }
            loading?.cancelAndJoin()
            withContext(Dispatchers.IO) { repository.clear() }
        }
    }

    /** Runs [block] after any earlier change, then loads the albums of the connection it leaves. */
    private fun change(block: suspend () -> Unit) {
        pendingChanges++
        viewModelScope.launch {
            try {
                changes.withLock { block() }
            } finally {
                pendingChanges--
            }
            loadAlbums()
        }
    }

    fun openAlbum(id: String) {
        _openAlbumId.value = id
    }

    fun closeAlbum() {
        _openAlbumId.value = null
    }
}

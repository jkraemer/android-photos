package net.jkraemer.photos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    /** Shows the stored list, then refreshes it from the server; the Albums screen asks each time it appears. */
    fun loadAlbums() {
        if (activeConnection.value == null || loading?.isActive == true) return
        loading = viewModelScope.launch {
            repository.albums().collect { albums -> if (albums != null) _albums.value = albums }
        }
    }

    fun save(c: ImmichConnection) {
        store.save(c)
        // Another server's list must not finish loading under the new one.
        loading?.cancel()
        activeConnection.value = c
    }

    /**
     * Forgets the server and its stored albums. The load is stopped first:
     * a refresh still running would store its list again after the clear.
     */
    fun disconnect() {
        viewModelScope.launch {
            loading?.cancelAndJoin()
            repository.clear()
            store.clear()
            _albums.value = null
            _openAlbumId.value = null
            activeConnection.value = null
        }
    }

    fun openAlbum(id: String) {
        _openAlbumId.value = id
    }

    fun closeAlbum() {
        _openAlbumId.value = null
    }
}

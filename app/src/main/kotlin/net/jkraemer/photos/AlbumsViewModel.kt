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
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.immich.AlbumRepository
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.immich.PhotoChecks
import net.jkraemer.photos.immich.TimelineRepository

/**
 * The Albums side's state. [activeConnection] is the application's, which the
 * HTTP client reads on every request, so a connection saved here works at once.
 * [timeline] is the Library's server timeline and [checks] what the server told
 * about its photos; both go with their server.
 */
class AlbumsViewModel(
    private val repository: AlbumRepository,
    private val timeline: TimelineRepository,
    private val checks: PhotoChecks,
    private val store: ConnectionStore,
    private val activeConnection: MutableStateFlow<ImmichConnection?>,
) : ViewModel() {
    val connection: StateFlow<ImmichConnection?> = activeConnection.asStateFlow()

    private val _albums = MutableStateFlow<List<ImmichAlbum>?>(null)

    /** The album list, stored or fresh; null until the first load finds one. */
    val albums: StateFlow<List<ImmichAlbum>?> = _albums.asStateFlow()

    private val _openAlbumId = MutableStateFlow<String?>(null)
    val openAlbumId: StateFlow<String?> = _openAlbumId.asStateFlow()

    private val _albumItems = MutableStateFlow<Timeline?>(null)

    /** The open album's items in timeline order, with its zone; null while none is open or nothing is stored yet. */
    val albumItems: StateFlow<Timeline?> = _albumItems.asStateFlow()

    /** The ticked items of the open album; items that leave it are unticked, and it ends with the album. */
    val albumSelection = Selection()

    init {
        viewModelScope.launch {
            albumItems.collect { timeline -> if (timeline != null) albumSelection.keepOnly(timeline.items.mapTo(HashSet()) { it.id }) }
        }
    }

    // The open album's grid and detail view, apart from the Library's.
    private val _albumZoomLevel = MutableStateFlow(ZoomLevel.LARGE)
    val albumZoomLevel: StateFlow<ZoomLevel> = _albumZoomLevel.asStateFlow()

    private val _albumGridAnchor = MutableStateFlow(ALBUM_TOP)
    val albumGridAnchor: StateFlow<GridAnchor> = _albumGridAnchor.asStateFlow()

    private val _openAlbumItemId = MutableStateFlow<MediaId?>(null)
    val openAlbumItemId: StateFlow<MediaId?> = _openAlbumItemId.asStateFlow()

    private var loading: Job? = null

    /** Collects the open album's items; like [loading], it runs until its request returns. */
    private var albumLoading: Job? = null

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
     * Stores [c] and loads its albums. Another server's stored albums,
     * timeline and checks are dropped first, so they never show as the new server's.
     */
    fun save(c: ImmichConnection) {
        val otherServer = activeConnection.value?.let { it.serverUrl != c.serverUrl } == true
        loading?.cancel()
        if (otherServer) _albums.value = null
        change {
            loading?.cancelAndJoin()
            albumLoading?.cancelAndJoin()
            if (otherServer) {
                timeline.clear()
                checks.clear()
            }
            withContext(Dispatchers.IO) {
                if (otherServer) repository.clear()
                store.save(c)
            }
            activeConnection.value = c
        }
    }

    /**
     * Forgets the server, its stored albums, its timeline and its checks, so the Library
     * is the camera roll again. The connection goes at once, so no new load
     * can start; the running one is stopped before the clear, since it would
     * store its list again after it.
     */
    fun disconnect() {
        activeConnection.value = null
        loading?.cancel()
        _albums.value = null
        closeAlbum()
        change {
            withContext(Dispatchers.IO) { store.clear() }
            loading?.cancelAndJoin()
            albumLoading?.cancelAndJoin()
            withContext(Dispatchers.IO) { repository.clear() }
            timeline.clear()
            checks.clear()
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

    /** Shows album [id] from its top at [ZoomLevel.LARGE], with its stored items, then the server's. */
    fun openAlbum(id: String) {
        closeAlbum()
        _openAlbumId.value = id
        _albumZoomLevel.value = ZoomLevel.LARGE
        revealInAlbumGrid(ALBUM_TOP)
        albumLoading = viewModelScope.launch {
            repository.albumItems(id).collect { _albumItems.value = it }
        }
    }

    fun closeAlbum() {
        albumSelection.end()
        albumLoading?.cancel()
        _openAlbumId.value = null
        _albumItems.value = null
        _openAlbumItemId.value = null
    }

    /** Sets the album grid's level; the month view is the Library's alone, so albums stop at [ZoomLevel.MEDIUM]. */
    fun setAlbumZoomLevel(level: ZoomLevel) {
        _albumZoomLevel.value = minOf(level, ZoomLevel.MEDIUM)
    }

    /**
     * The album grid reports its scroll position here as the user scrolls. A
     * report stamped with an older reveal request was made before
     * [closeAlbumItem] reached the grid and is dropped, so it cannot replace
     * the anchor to reveal.
     */
    fun anchorAlbumGrid(anchor: GridAnchor) {
        if (anchor.revealRequest == _albumGridAnchor.value.revealRequest) _albumGridAnchor.value = anchor
    }

    fun openAlbumItem(id: MediaId) {
        _openAlbumItemId.value = id
    }

    /** Leaves the album's detail view; the album grid then shows [lastViewedId]. */
    fun closeAlbumItem(lastViewedId: MediaId?) {
        _openAlbumItemId.value = null
        revealInAlbumGrid(GridAnchor(lastViewedId, pinnedToBottom = false))
    }

    /** Moves the album grid to [anchor], as a new reveal request. */
    private fun revealInAlbumGrid(anchor: GridAnchor) {
        _albumGridAnchor.value = anchor.copy(revealRequest = _albumGridAnchor.value.revealRequest + 1)
    }

    private companion object {
        /** An album opens at its top, cover first, unlike the Library. */
        val ALBUM_TOP = GridAnchor(itemId = null, pinnedToBottom = false)
    }
}

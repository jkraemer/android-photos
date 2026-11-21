package net.jkraemer.photos

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.Job
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.LocationAsk
import net.jkraemer.photos.core.MediaAccess
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.canTrash
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.immich.MediaStoreLocalFiles
import net.jkraemer.photos.media.GeocoderPlaceNames
import net.jkraemer.photos.media.LibraryRepository
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.MediaStoreMetadataSource
import net.jkraemer.photos.media.MediaStoreRepository
import net.jkraemer.photos.media.MediaThumbnailFetcher
import net.jkraemer.photos.media.MediaThumbnailKeyer
import net.jkraemer.photos.media.MlKitTextRecognizer
import net.jkraemer.photos.media.PhoneOrServerInfoSource
import net.jkraemer.photos.media.PhoneOrServerTextRecognizer
import net.jkraemer.photos.media.RawCompanions
import net.jkraemer.photos.media.mapIntent
import net.jkraemer.photos.media.shareFiles
import net.jkraemer.photos.media.startShare
import net.jkraemer.photos.media.trashRequest
import net.jkraemer.photos.ui.DeletionDialog
import net.jkraemer.photos.ui.PermissionGate
import net.jkraemer.photos.ui.SELECTION_TOP_BAR_HEIGHT
import net.jkraemer.photos.ui.Section
import net.jkraemer.photos.ui.SectionSwitch
import net.jkraemer.photos.ui.SelectionBars
import net.jkraemer.photos.ui.albums.AlbumScreen
import net.jkraemer.photos.ui.albums.AlbumsScreen
import net.jkraemer.photos.ui.albums.ConnectionForm
import net.jkraemer.photos.ui.albums.rememberCoverCandidates
import net.jkraemer.photos.ui.detail.DetailActions
import net.jkraemer.photos.ui.detail.DetailScreen
import net.jkraemer.photos.ui.detail.InfoSource
import net.jkraemer.photos.ui.grid.GridScreen
import net.jkraemer.photos.ui.months.MonthScreen
import net.jkraemer.photos.ui.months.rememberMonthViewCache
import okio.Path.Companion.toOkioPath

/** Composition root: wires the MediaStore repository and the permission gate. */
class MainActivity : ComponentActivity() {
    private var access by mutableStateOf(MediaAccess.NONE)
    private var canRequestAccess by mutableStateOf(true)
    private val requestAccess = registerForActivityResult(RequestMultiplePermissions()) {
        refreshAccess()
        // After repeated denials Android answers at once without a dialog;
        // the rationale flag is the only sign of it. Then only settings help.
        canRequestAccess = access != MediaAccess.NONE ||
            shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES) ||
            shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_VIDEO)
    }

    private var locationGranted by mutableStateOf(false)
    private var askedLocationThisRun = false
    private var canRequestLocation = true
    private val requestLocation = registerForActivityResult(RequestPermission()) { granted ->
        locationGranted = granted
        // As with media access: after repeated denials only settings help.
        canRequestLocation = granted || shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshAccess()
        val app = application as PhotosApplication
        setContent {
            setSingletonImageLoaderFactory { context ->
                ImageLoader.Builder(context)
                    .components {
                        add(MediaThumbnailFetcher.Factory())
                        add(MediaThumbnailKeyer())
                        add(OkHttpNetworkFetcherFactory(callFactory = { app.http }))
                    }
                    // Only server images reach the disk cache; MediaStore files are already on the phone.
                    .diskCache {
                        DiskCache.Builder()
                            .directory(context.cacheDir.resolve("image_cache").toOkioPath())
                            .maxSizeBytes(PhotosApplication.IMAGE_CACHE_BYTES)
                            .build()
                    }
                    .build()
            }
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                Surface(Modifier.fillMaxSize()) {
                    PermissionGate(
                        access,
                        canRequestAccess,
                        onRequest = { requestAccess.launch(MEDIA_PERMISSIONS) },
                        onOpenSettings = ::openAppSettings,
                    ) {
                        // Created only once access is granted, so the first
                        // query already sees the whole camera roll. The
                        // ViewModels outlive this activity, so they get the
                        // application's objects: the activity's resolver holds
                        // the activity and would leak it on every rotation.
                        val viewModel: PhotosViewModel = viewModel(
                            factory = viewModelFactory {
                                initializer { PhotosViewModel(libraryRepository(this[APPLICATION_KEY] as PhotosApplication)) }
                            },
                        )
                        val albumsViewModel: AlbumsViewModel = viewModel(
                            factory = viewModelFactory {
                                initializer {
                                    val application = this[APPLICATION_KEY] as PhotosApplication
                                    AlbumsViewModel(
                                        application.albumRepository,
                                        application.timelineRepository,
                                        application.photoChecks,
                                        application.connectionStore,
                                        application.connection,
                                    )
                                }
                            },
                        )
                        val connection by albumsViewModel.connection.collectAsStateWithLifecycle()
                        val sources = remember(connection != null) { app.mediaSources(connection) }
                        CompositionLocalProvider(LocalMediaSources provides sources) { Sections(viewModel, albumsViewModel) }
                        DeletionSteps(viewModel.selection)
                    }
                }
            }
        }
    }

    /**
     * The Library and the Albums, switched by the pill at the bottom left.
     * Albums without a connection is the connection form, which the album
     * list's menu also opens ([editingServer]). Both sections stay composed
     * while hidden, so each comes back where it was left.
     */
    @Composable
    private fun Sections(photos: PhotosViewModel, albums: AlbumsViewModel) {
        var section by rememberSaveable { mutableStateOf(Section.LIBRARY) }
        var editingServer by rememberSaveable { mutableStateOf(false) }
        val connection by albums.connection.collectAsStateWithLifecycle()
        val openItemId by photos.openItemId.collectAsStateWithLifecycle()
        val openAlbumItemId by albums.openAlbumItemId.collectAsStateWithLifecycle()
        val librarySelected by photos.selection.selected.collectAsStateWithLifecycle()
        val albumSelected by albums.albumSelection.selected.collectAsStateWithLifecycle()
        val showsForm = section == Section.ALBUMS && (connection == null || editingServer)
        fun showLibrary() {
            section = Section.LIBRARY
            editingServer = false
        }
        BackHandler(enabled = section == Section.ALBUMS) {
            if (editingServer && connection != null) editingServer = false else showLibrary()
        }
        // Back ends the Library's selection; an album's ends in its own screen.
        BackHandler(enabled = section == Section.LIBRARY && librarySelected != null, onBack = photos.selection::end)
        val albumsShown = section == Section.ALBUMS && !showsForm
        Box(Modifier.fillMaxSize()) {
            KeptSection(shown = section == Section.LIBRARY) { LibraryScreen(photos, connection) }
            if (connection != null) {
                // Each visit shows the stored list and refreshes it from the server.
                if (albumsShown) LaunchedEffect(connection) { albums.loadAlbums() }
                KeptSection(shown = albumsShown) {
                    val list by albums.albums.collectAsStateWithLifecycle()
                    val openAlbumId by albums.openAlbumId.collectAsStateWithLifecycle()
                    val openAlbum = list?.firstOrNull { it.id == openAlbumId }
                    if (openAlbum != null) {
                        AlbumSection(albums, openAlbum, shown = albumsShown)
                    } else {
                        AlbumsScreen(
                            list,
                            coverModel = LocalMediaSources.current::albumCover,
                            onOpen = albums::openAlbum,
                            onServerSettings = { editingServer = true },
                        )
                    }
                }
            }
            if (showsForm) {
                ConnectionForm(
                    connection,
                    onCheck = (application as PhotosApplication).immichClient::check,
                    onSaved = { saved ->
                        albums.save(saved)
                        editingServer = false
                    },
                    // Albums is left before the connection and its stored albums go.
                    onDisconnect = connection?.let {
                        {
                            showLibrary()
                            albums.disconnect()
                        }
                    },
                    onCancel = { if (connection == null) showLibrary() else editingServer = false },
                )
            }
            // Hidden in the form, while a photo is open, which has its own controls, and while
            // selecting, whose bar takes its place.
            val photoOpen = if (section == Section.LIBRARY) openItemId != null else openAlbumItemId != null
            val selecting = (if (section == Section.LIBRARY) librarySelected else albumSelected) != null
            if (!showsForm && !photoOpen && !selecting) {
                SectionSwitch(
                    section,
                    onSelect = { selected ->
                        when {
                            selected == Section.LIBRARY -> showLibrary()
                            // Albums again, from inside an album, leads back to the list.
                            section == Section.ALBUMS -> albums.closeAlbum()
                            else -> section = selected
                        }
                    },
                    Modifier.align(Alignment.BottomStart),
                )
            }
        }
    }

    /**
     * [content] while [shown]. Hidden, it stays composed and keeps its state,
     * a grid its scroll position, but is neither measured nor drawn, takes no
     * touches and offers no semantics.
     */
    @Composable
    private fun KeptSection(shown: Boolean, content: @Composable () -> Unit) {
        Box(
            Modifier
                .then(if (shown) Modifier else Modifier.clearAndSetSemantics {})
                .layout { measurable, constraints ->
                    if (!shown) return@layout layout(0, 0) {}
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
        ) { content() }
    }

    /** Labels in [zone], the one the labelled list is ordered in, so labels and order always agree. */
    @Composable
    private fun rememberDateLabels(zone: ZoneId): DateLabels {
        val locale = LocalConfiguration.current.locales[0]
        return remember(locale, zone) { DateLabels(locale, zone) }
    }

    /**
     * The camera roll, merged with [connection]'s timeline, which is refreshed each time the app comes to the front:
     * in the grid, or past its farthest level in the month view.
     */
    @Composable
    private fun LibraryScreen(viewModel: PhotosViewModel, connection: ImmichConnection?) {
        // Also right after a connection is saved; without one there is no server to ask.
        LifecycleStartEffect(connection) {
            if (connection != null) viewModel.refresh()
            onStopOrDispose {}
        }
        val photoChecks = (application as PhotosApplication).photoChecks
        // The stored checks name their server, so they are read once it is known.
        LaunchedEffect(connection) { if (connection != null) photoChecks.load() }
        val timeline = viewModel.timeline.collectAsStateWithLifecycle().value ?: return
        val items = timeline.items
        val level by viewModel.zoomLevel.collectAsStateWithLifecycle()
        val anchor by viewModel.gridAnchor.collectAsStateWithLifecycle()
        val openItemId by viewModel.openItemId.collectAsStateWithLifecycle()
        val selected by viewModel.selection.selected.collectAsStateWithLifecycle()
        val labels = rememberDateLabels(timeline.zone)
        val sources = LocalMediaSources.current
        val text = remember(sources) { phoneOrServerTextRecognizer(sources) }
        // Kept across a change of level, so months seen before show at once.
        val monthViewCache = rememberMonthViewCache()
        // The detail view overlays the grid, so the grid keeps its scroll
        // state underneath and only needs the last viewed item as its anchor.
        Box(Modifier.fillMaxSize()) {
            if (level == ZoomLevel.MONTHS) {
                val checks by photoChecks.checks.collectAsStateWithLifecycle()
                val monthsAt by viewModel.monthsAt.collectAsStateWithLifecycle()
                MonthScreen(
                    timeline,
                    checks,
                    labels,
                    onShown = photoChecks::refine,
                    onOpen = viewModel::openFromMonths,
                    onPinchIn = viewModel::fromMonths,
                    initialMonth = monthsAt,
                    cache = monthViewCache,
                )
            } else {
                GridScreen(
                    items,
                    level,
                    labels,
                    anchor,
                    onAnchorChange = viewModel::anchorGrid,
                    onLevelChange = viewModel::setZoomLevel,
                    onOpen = if (selected != null) viewModel.selection::toggle else viewModel::open,
                    controlsHeight = if (selected != null) SELECTION_TOP_BAR_HEIGHT else 0.dp,
                    onShowMonths = viewModel::showMonths,
                    selected = selected,
                    onLongPress = selectingLongPress(viewModel.selection, selected != null),
                )
            }
            selected?.let { ids ->
                val chosen = items.filter { it.id in ids }
                SelectionBars(
                    ids.size,
                    onEnd = viewModel.selection::end,
                    onShare = { share(chosen) },
                    onDelete = { deletion.delete(ids) },
                    deleteBlockedByStack = chosen.any { !it.canTrash },
                    shareProgress = shareProgress,
                )
            }
            openItemId?.let { id ->
                DetailScreen(
                    items,
                    id,
                    labels,
                    onClose = viewModel::close,
                    actions = detailActions,
                    info = phoneOrServerInfoSource,
                    text = text,
                    locationGranted = locationGranted,
                )
            }
        }
    }

    /**
     * [album]'s items in the timeline grid, with the Library's detail view minus trash, and a selection
     * to share; see [AlbumScreen] for [shown].
     */
    @Composable
    private fun AlbumSection(albums: AlbumsViewModel, album: ImmichAlbum, shown: Boolean) {
        val timeline by albums.albumItems.collectAsStateWithLifecycle()
        val items = timeline?.items
        val level by albums.albumZoomLevel.collectAsStateWithLifecycle()
        val anchor by albums.albumGridAnchor.collectAsStateWithLifecycle()
        val openItemId by albums.openAlbumItemId.collectAsStateWithLifecycle()
        val selected by albums.albumSelection.selected.collectAsStateWithLifecycle()
        val sources = LocalMediaSources.current
        val text = remember(sources) { phoneOrServerTextRecognizer(sources) }
        AlbumScreen(
            album,
            items,
            level,
            // Nothing is labelled until the items arrive, with their zone.
            rememberDateLabels(timeline?.zone ?: (application as PhotosApplication).zone.value),
            anchor,
            onAnchorChange = albums::anchorAlbumGrid,
            onLevelChange = albums::setAlbumZoomLevel,
            openItemId = openItemId,
            onOpen = if (selected != null) albums.albumSelection::toggle else albums::openAlbumItem,
            onCloseItem = albums::closeAlbumItem,
            actions = detailActions,
            info = phoneOrServerInfoSource,
            text = text,
            locationGranted = locationGranted,
            coverCandidates = rememberCoverCandidates(items),
            onBack = albums::closeAlbum,
            selected = selected,
            onLongPress = selectingLongPress(albums.albumSelection, selected != null),
            onEndSelection = albums.albumSelection::end,
            onShareSelection = { selected?.let { ids -> share(items.orEmpty().filter { it.id in ids }) } },
            shareProgress = shareProgress,
            shown = shown,
        )
    }

    /**
     * A long press on a cell: starts selecting with it, felt as a long press, or ticks it while
     * [selecting], as a tap would; starting again would drop the photos already ticked.
     */
    @Composable
    private fun selectingLongPress(selection: Selection, selecting: Boolean): (MediaId) -> Unit {
        val haptic = LocalHapticFeedback.current
        return { id ->
            if (selecting) {
                selection.toggle(id)
            } else {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                selection.start(id)
            }
        }
    }

    /** Runs deletes for the Library's detail view and selection; outlives the activity, as the others do. */
    private val deletion: DeletionViewModel by viewModels {
        viewModelFactory {
            initializer {
                val application = this[APPLICATION_KEY] as PhotosApplication
                DeletionViewModel(
                    libraryRepository(application),
                    ServerTrash(application.immichClient::trash),
                    RawCompanions(MediaStoreLocalFiles(application.contentResolver), application.immichClient),
                    // With media management Android trashes without asking, so the app's dialog has to.
                    androidConfirmsTrash = { !MediaStore.canManageMedia(application) },
                    // The connection the client and the Library's timeline use.
                    server = { application.connection.value?.serverUrl },
                )
            }
        }
    }

    /**
     * The delete's dialogs, and its phone step: once the server has trashed its part, the camera-roll
     * files go to Android's trash, and the Library's [selection] ends.
     */
    @Composable
    private fun DeletionSteps(selection: Selection) {
        val state by deletion.state.collectAsStateWithLifecycle()
        DeletionDialog(state, onConfirm = deletion::confirm, onDismiss = deletion::dismiss)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            // Android's dialog starts only while the activity is; a delete finished meanwhile waits.
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                deletion.deleted.collect { files ->
                    if (files.isNotEmpty()) confirmTrash.launch(IntentSenderRequest.Builder(trashRequest(contentResolver, files)).build())
                    selection.end()
                }
            }
        }
    }

    // A confirmed trash needs no handling here: the MediaStore observer emits
    // the new timeline and the detail view moves on to the neighbour.
    private val confirmTrash = registerForActivityResult(StartIntentSenderForResult()) {}

    /** The share downloading server-only items' originals, if one is. */
    private var shareJob: Job? = null

    /** Downloaded to total while a share fetches server-only originals; null otherwise. */
    private var shareProgress by mutableStateOf<Pair<Int, Int>?>(null)

    /**
     * Shares [items] in one sheet. Server-only originals are downloaded first, off the main thread,
     * counted in [shareProgress]; a share asked for meanwhile is ignored.
     */
    private fun share(items: List<MediaItem>) {
        val app = application as PhotosApplication
        shareJob = startShare(lifecycleScope, shareJob) {
            try {
                shareFiles(items, app.immichClient, app.http, this@MainActivity) { done, total -> shareProgress = done to total }
                    ?.let(::startActivity)
            } catch (_: IOException) {
                val failure = if (items.size == 1) "Couldn't download the photo" else "Couldn't download the photos"
                Toast.makeText(this@MainActivity, failure, Toast.LENGTH_SHORT).show()
            } finally {
                shareProgress = null
            }
        }
    }

    private val detailActions = object : DetailActions {
        override fun share(item: MediaItem) = share(listOf(item))

        override val trash: ((MediaItem) -> Unit)? = { item -> deletion.delete(setOf(item.id)) }

        override fun showOnMap(point: GeoPoint) {
            try {
                startActivity(mapIntent(point))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "No maps app installed", Toast.LENGTH_SHORT).show()
            }
        }

        override fun panelOpened() {
            val deniedBefore = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_MEDIA_LOCATION)
            if (LocationAsk.onPanelOpen(locationGranted, deniedBefore, askedLocationThisRun) == LocationAsk.REQUEST) {
                askedLocationThisRun = true
                requestLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
            }
        }

        override fun showLocation() {
            when (LocationAsk.onShowLocation(locationGranted, canRequestLocation)) {
                LocationAsk.REQUEST -> requestLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                LocationAsk.SETTINGS -> openAppSettings()
                LocationAsk.NOTHING -> {}
            }
        }

        override fun openLink(uri: String) {
            // Viewing a tel: URI opens the dialer with the number; it never calls.
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "No app for this link", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val infoSource by lazy {
        // Application objects only: the activity's resolver would leak the activity on rotation.
        val metadata = MediaStoreMetadataSource(applicationContext.contentResolver, applicationContext)
        val places = GeocoderPlaceNames.of(applicationContext)
        object : InfoSource {
            override suspend fun metadata(item: MediaItem, withLocation: Boolean) = metadata.read(item, withLocation)
            override suspend fun placeName(point: GeoPoint) = places.placeName(point)
        }
    }

    // Application objects only, as for infoSource.
    private val textRecognizer by lazy { MlKitTextRecognizer(applicationContext.contentResolver) }

    /** The info panel's source: the phone's file where there is one, else the server's details. */
    private val phoneOrServerInfoSource by lazy {
        PhoneOrServerInfoSource(infoSource, (application as PhotosApplication).albumRepository::details)
    }

    /** Reads text in photos; [sources] fetches the previews of server-only ones. */
    private fun phoneOrServerTextRecognizer(sources: MediaSources) = PhoneOrServerTextRecognizer(textRecognizer, applicationContext, sources)

    override fun onResume() {
        super.onResume()
        // The user may have changed access in the settings app meanwhile.
        refreshAccess()
    }

    private fun refreshAccess() {
        fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        access = MediaAccess.of(
            images = granted(Manifest.permission.READ_MEDIA_IMAGES),
            videos = granted(Manifest.permission.READ_MEDIA_VIDEO),
            userSelected = granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
        )
        locationGranted = granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private companion object {
        val MEDIA_PERMISSIONS = arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
    }
}

/** The Library: the camera roll merged with the server's timeline. Built from [application]'s objects, which outlive any activity. */
private fun libraryRepository(application: PhotosApplication): LibraryRepository {
    val resolver = application.contentResolver
    return LibraryRepository(
        MediaStoreRepository(resolver) { application.zone.value },
        application.timelineRepository,
        MediaStoreLocalFiles(resolver),
        application.captureOffsets::offsetOf,
        application.zone,
    )
}

package net.jkraemer.photos

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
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
import net.jkraemer.photos.core.LocationAsk
import net.jkraemer.photos.core.MediaAccess
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.immich.ImmichException
import net.jkraemer.photos.media.GeocoderPlaceNames
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaStoreMetadataSource
import net.jkraemer.photos.media.MediaStoreRepository
import net.jkraemer.photos.media.MediaThumbnailFetcher
import net.jkraemer.photos.media.MediaThumbnailKeyer
import net.jkraemer.photos.media.MlKitTextRecognizer
import net.jkraemer.photos.media.mapIntent
import net.jkraemer.photos.media.localUriOf
import net.jkraemer.photos.media.shareFile
import net.jkraemer.photos.media.shareIntent
import net.jkraemer.photos.media.startShare
import net.jkraemer.photos.media.trashRequest
import net.jkraemer.photos.ui.PermissionGate
import net.jkraemer.photos.ui.detail.DetailActions
import net.jkraemer.photos.ui.detail.DetailScreen
import net.jkraemer.photos.ui.detail.InfoSource
import net.jkraemer.photos.ui.grid.GridScreen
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
                        // ViewModel outlives this activity, so it gets the
                        // application's resolver: the activity's one holds
                        // the activity and would leak it on every rotation.
                        val viewModel: PhotosViewModel = viewModel(
                            factory = viewModelFactory {
                                initializer { PhotosViewModel(MediaStoreRepository(this[APPLICATION_KEY]!!.contentResolver)) }
                            },
                        )
                        CompositionLocalProvider(LocalMediaSources provides app.mediaSources) { PhotosScreen(viewModel) }
                    }
                }
            }
        }
    }

    @Composable
    private fun PhotosScreen(viewModel: PhotosViewModel) {
        val items = viewModel.timeline.collectAsStateWithLifecycle().value ?: return
        val level by viewModel.zoomLevel.collectAsStateWithLifecycle()
        val anchor by viewModel.gridAnchor.collectAsStateWithLifecycle()
        val openItemId by viewModel.openItemId.collectAsStateWithLifecycle()
        val locale = LocalConfiguration.current.locales[0]
        val labels = remember(locale) { DateLabels(locale, ZoneId.systemDefault()) }
        // The detail view overlays the grid, so the grid keeps its scroll
        // state underneath and only needs the last viewed item as its anchor.
        Box(Modifier.fillMaxSize()) {
            GridScreen(
                items,
                level,
                labels,
                anchor,
                onAnchorChange = viewModel::anchorGrid,
                onLevelChange = viewModel::setZoomLevel,
                onOpen = viewModel::open,
            )
            openItemId?.let { id ->
                DetailScreen(
                    items,
                    id,
                    labels,
                    onClose = viewModel::close,
                    actions = detailActions,
                    info = infoSource,
                    text = textRecognizer,
                    locationGranted = locationGranted,
                )
            }
        }
    }

    // A confirmed trash needs no handling here: the MediaStore observer emits
    // the new timeline and the detail view moves on to the neighbour.
    private val confirmTrash = registerForActivityResult(StartIntentSenderForResult()) {}

    /** The share downloading a server-only item's original, if one is. */
    private var shareJob: Job? = null

    private val detailActions = object : DetailActions {
        override fun share(item: MediaItem) {
            if (localUriOf(item) != null) {
                startActivity(shareIntent(item))
                return
            }
            // A server-only item's original is downloaded first, off the main
            // thread; a share asked for meanwhile is ignored.
            val app = application as PhotosApplication
            shareJob = startShare(lifecycleScope, shareJob) {
                try {
                    val client = app.immichClient ?: throw ImmichException("No Immich connection")
                    startActivity(shareFile(item, client, app.http, this@MainActivity))
                } catch (_: IOException) {
                    Toast.makeText(this@MainActivity, "Couldn't download the photo", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override val trash: ((MediaItem) -> Unit)? = { item ->
            confirmTrash.launch(IntentSenderRequest.Builder(trashRequest(contentResolver, item)).build())
        }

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

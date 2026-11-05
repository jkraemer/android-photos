package net.jkraemer.photos

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.jkraemer.photos.immich.AlbumRepository
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.immich.MediaStoreLocalFiles
import net.jkraemer.photos.immich.PhotoChecks
import net.jkraemer.photos.immich.TimelineRepository
import net.jkraemer.photos.media.ApiKeyInterceptor
import net.jkraemer.photos.media.ExifCaptureOffsets
import net.jkraemer.photos.media.MediaSources
import okhttp3.Call
import okhttp3.OkHttpClient

/**
 * Holds what must exist once per process: the Immich connection, the HTTP
 * client every server request shares, the video cache, which Media3
 * allows only one instance of per directory, the Library's server timeline,
 * whose refreshes and clear must not overlap, the checks stored with it, and
 * the capture offsets read so far. Activities come and go with every rotation.
 */
class PhotosApplication : Application() {
    val connectionStore by lazy { ConnectionStore(noBackupFilesDir) }

    /** The Immich connection in use, null while none is set up; the connection form changes it. */
    val connection: MutableStateFlow<ImmichConnection?> by lazy { MutableStateFlow(connectionStore.load()) }

    private val httpClient = lazy {
        OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { connection.value }).build()
    }
    val http: OkHttpClient by httpClient

    /** Whether [http] exists yet; building it (TLS setup included) is left until a server request needs it. */
    internal val httpBuilt get() = httpClient.isInitialized()

    // Opens its directory only when the first server video plays.
    private val cachedVideoData by lazy {
        val cache = SimpleCache(
            File(cacheDir, "video_cache"),
            LeastRecentlyUsedCacheEvictor(VIDEO_CACHE_BYTES),
            StandaloneDatabaseProvider(this),
        )
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
    }

    /**
     * Talks to whichever server [connection] holds; checking a new connection needs none stored.
     * It builds [http] with its first request, not before.
     */
    val immichClient: ImmichClient by lazy { ImmichClient(Call.Factory { http.newCall(it) }) { connection.value } }

    val albumRepository: AlbumRepository by lazy {
        AlbumRepository(immichClient, MediaStoreLocalFiles(contentResolver), File(filesDir, "immich"), zone)
    }

    private val timelineDir by lazy { File(filesDir, "immich-timeline") }

    /** The Library's server timeline, stored apart from the albums: clearing it empties its directory. */
    val timelineRepository: TimelineRepository by lazy {
        TimelineRepository(immichClient, timelineDir) { connection.value?.serverUrl }
    }

    /** What the server tells about the Library's photos for the month view, stored with the timeline and cleared with it. */
    val photoChecks: PhotoChecks by lazy { PhotoChecks(immichClient, timelineDir) { connection.value?.serverUrl } }

    /**
     * The phone's zone, which follows a change of it (travel) while the app runs: the Library, the
     * camera roll and the albums are ordered in it and the date labels show it, so all take it from here
     * and never mix two zones.
     */
    val zone: StateFlow<ZoneId> by lazy {
        val zone = MutableStateFlow(ZoneId.systemDefault())
        // The announcement names the new zone; the process's default zone may not have been reset yet.
        val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                zone.value = intent.getStringExtra(Intent.EXTRA_TIMEZONE)?.let(ZoneId::of) ?: ZoneId.systemDefault()
            }
        }
        registerReceiver(changes, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), RECEIVER_NOT_EXPORTED)
        zone.asStateFlow()
    }

    /** Capture offsets of phone-only photos; one per process, since it remembers every offset it has read. */
    val captureOffsets by lazy { ExifCaptureOffsets(contentResolver) }

    /** Where items load from while [current] is the connection: without one, server-only items load nothing. */
    fun mediaSources(current: ImmichConnection?) = MediaSources(
        if (current != null) immichClient else null,
        DataSource.Factory { cachedVideoData.createDataSource() },
    )

    companion object {
        /** Images get 1.5 GiB of the cache, videos the remaining 0.5 GiB of 2 GiB. */
        const val IMAGE_CACHE_BYTES = 1536L * 1024 * 1024
        const val VIDEO_CACHE_BYTES = 512L * 1024 * 1024
    }
}

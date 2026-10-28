package net.jkraemer.photos

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.File
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.media.ApiKeyInterceptor
import net.jkraemer.photos.media.MediaSources
import okhttp3.OkHttpClient

/**
 * Holds what must exist once per process: the HTTP client every server
 * request shares, and the video cache, which Media3 allows only one instance
 * of per directory. Activities come and go with every rotation.
 */
class PhotosApplication : Application() {
    /** The stored Immich connection, null until one is set up. */
    val connection: ImmichConnection? by lazy { ConnectionStore(noBackupFilesDir).load() }

    val http: OkHttpClient by lazy { OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { connection }).build() }

    // Opens its directory only when the first server video plays.
    private val cachedVideoData by lazy {
        val cache = SimpleCache(
            File(cacheDir, "video_cache"),
            LeastRecentlyUsedCacheEvictor(VIDEO_CACHE_BYTES),
            StandaloneDatabaseProvider(this),
        )
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
    }

    /** The client for the stored connection, null without one. */
    val immichClient: ImmichClient? by lazy { connection?.let { stored -> ImmichClient(http) { stored } } }

    val mediaSources: MediaSources by lazy {
        MediaSources(
            immichClient,
            DataSource.Factory { cachedVideoData.createDataSource() },
        )
    }

    companion object {
        /** Images get 1.5 GiB of the cache, videos the remaining 0.5 GiB of 2 GiB. */
        const val IMAGE_CACHE_BYTES = 1536L * 1024 * 1024
        const val VIDEO_CACHE_BYTES = 512L * 1024 * 1024
    }
}

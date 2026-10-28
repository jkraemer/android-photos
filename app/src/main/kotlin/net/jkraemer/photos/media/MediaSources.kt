package net.jkraemer.photos.media

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.datasource.DataSource
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Authenticates requests to the Immich server and no other host, so the key never leaks to third parties.
 * A request that already carries a key keeps it: a connection being checked brings its own.
 */
class ApiKeyInterceptor(private val connection: () -> ImmichConnection?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val stored = connection()
        val serverHost = stored?.serverUrl?.toHttpUrlOrNull()?.host
        if (stored == null || request.url.host != serverHost || request.header("x-api-key") != null) {
            return chain.proceed(request)
        }
        return chain.proceed(request.newBuilder().header("x-api-key", stored.apiKey).build())
    }
}

/**
 * Where each item's thumbnail, photo and video come from: the phone's file
 * when the item is local or has a twin there, the Immich server otherwise.
 * Local files never go through the server or its caches. Without a [client]
 * only local items resolve.
 */
class MediaSources(
    private val client: ImmichClient?,
    /** Reads server videos through the video cache; null leaves them to ExoPlayer's default source. */
    private val serverVideoData: DataSource.Factory? = null,
) {
    fun thumbnail(item: MediaItem, sizePx: Int): Any =
        localUriOf(item)?.let { MediaThumbnail(it, sizePx) } ?: server().thumbnailUrl(assetId(item))

    /** The photo to show: the phone's file, or the server's screen-sized preview ([fullSize] for deep zoom). */
    fun photo(item: MediaItem, fullSize: Boolean): Any =
        localUriOf(item) ?: assetId(item).let { if (fullSize) server().fullsizeUrl(it) else server().previewUrl(it) }

    fun video(item: MediaItem): Uri = localUriOf(item) ?: Uri.parse(server().playbackUrl(assetId(item)))

    /** The data source [video] needs; null for a local file, which ExoPlayer's default source reads. */
    fun videoData(item: MediaItem): DataSource.Factory? = if (localUriOf(item) == null) serverVideoData else null

    private fun server() = checkNotNull(client) { "A server-only item without an Immich client" }

    private fun assetId(item: MediaItem) = (item.id as MediaId.Remote).assetId
}

/** The app's [MediaSources]; the default resolves the Library's local items only. */
val LocalMediaSources = staticCompositionLocalOf { MediaSources(null) }

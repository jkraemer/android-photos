package net.jkraemer.photos.media

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.datasource.DataSource
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Authenticates requests to the Immich server and no other origin, so the key
 * never leaks to third parties. It runs as a network interceptor, once per
 * hop: a redirect to another host (a login portal in front of the server)
 * leaves the key behind, which OkHttp itself does only for `Authorization`.
 * A request tagged with an [ImmichConnection] (a connection being checked)
 * carries that one's key; others carry the stored one's.
 */
class ApiKeyInterceptor(private val connection: () -> ImmichConnection?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val meant = request.tag(ImmichConnection::class.java) ?: connection()
        val key = meant?.takeIf { request.url.isOn(it.serverUrl) }?.apiKey
        val authenticated = request.newBuilder()
            .apply { if (key != null) header("x-api-key", key) else removeHeader("x-api-key") }
            .build()
        return chain.proceed(authenticated)
    }

    private fun HttpUrl.isOn(serverUrl: String): Boolean {
        val server = serverUrl.toHttpUrlOrNull() ?: return false
        return scheme == server.scheme && host == server.host && port == server.port
    }
}

/**
 * Where each item's thumbnail, photo and video come from: the phone's file
 * when the item is local or has a twin there, the Immich server otherwise.
 * Local files never go through the server or its caches. Without a [client]
 * (none set up, or disconnected with albums still stored) a server-only item
 * resolves to null, which loads nothing: its cell stays an empty tile.
 */
class MediaSources(
    private val client: ImmichClient?,
    /** Reads server videos through the video cache; null leaves them to ExoPlayer's default source. */
    private val serverVideoData: DataSource.Factory? = null,
) {
    /** A server-only item gets Immich's small thumbnail for a grid cell, its preview for a whole screen. */
    fun thumbnail(item: MediaItem, sizePx: Int): Any? = sized(item, sizePx, SERVER_THUMBNAIL_MAX_PX)

    /** A month collage's tile: Immich's small thumbnail only for a small tile, the preview for half or full width. */
    fun collageTile(item: MediaItem, sizePx: Int): Any? = sized(item, sizePx, COLLAGE_THUMBNAIL_MAX_PX)

    /** The phone's thumbnail at [sizePx], or the server's thumbnail up to [serverThumbnailMaxPx] and its preview beyond. */
    private fun sized(item: MediaItem, sizePx: Int, serverThumbnailMaxPx: Int): Any? =
        localUriOf(item)?.let { MediaThumbnail(it, sizePx) }
            ?: client?.let { if (sizePx > serverThumbnailMaxPx) it.previewUrl(assetId(item)) else it.thumbnailUrl(assetId(item)) }

    /** The photo to show: the phone's file, or the server's screen-sized preview ([fullSize] for deep zoom). */
    fun photo(item: MediaItem, fullSize: Boolean): Any? = localUriOf(item)
        ?: client?.let { if (fullSize) it.fullsizeUrl(assetId(item)) else it.previewUrl(assetId(item)) }

    fun video(item: MediaItem): Uri? = localUriOf(item) ?: client?.let { Uri.parse(it.playbackUrl(assetId(item))) }

    /** The data source [video] needs; null for a local file, which ExoPlayer's default source reads. */
    fun videoData(item: MediaItem): DataSource.Factory? = if (localUriOf(item) == null) serverVideoData else null

    /** An album card's cover: the server's preview of the album thumbnail, null without one or without a server. */
    fun albumCover(album: ImmichAlbum): Any? = album.coverAssetId?.let { id -> client?.previewUrl(id) }

    private fun assetId(item: MediaItem) = (item.id as MediaId.Remote).assetId

    private companion object {
        /**
         * Immich's thumbnail is 250 px. Grid cells (under 500 px even at three
         * columns) and strip slots make do with it; a full-screen video poster
         * needs the preview.
         */
        const val SERVER_THUMBNAIL_MAX_PX = 1024

        /**
         * A collage tile shows a photo large and alone, where the 250 px
         * thumbnail blurs sooner than in a grid; past twice its size the tile
         * takes the preview. A third of the phone's width (about 385 px) still
         * makes do with the thumbnail, a half (about 570 px) does not.
         */
        const val COLLAGE_THUMBNAIL_MAX_PX = 500
    }
}

/** The app's [MediaSources]; the default resolves the Library's local items only. */
val LocalMediaSources = staticCompositionLocalOf { MediaSources(null) }

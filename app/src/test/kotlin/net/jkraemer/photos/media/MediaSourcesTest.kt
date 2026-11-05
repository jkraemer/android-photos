package net.jkraemer.photos.media

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import java.time.Instant
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.remoteItem
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MediaSourcesTest {
    private val at = Instant.parse("2026-10-22T08:00:00Z")
    private val connection = ImmichConnection("https://immich.areca.cx", "secret-key")
    private val serverVideoData: DataSource.Factory = DefaultDataSource.Factory(RuntimeEnvironment.getApplication())
    private val sources = MediaSources(ImmichClient(OkHttpClient()) { connection }, serverVideoData)

    private val local = item(5, at)
    private val twin = remoteItem("abc", at, localTwin = 7)
    private val remote = remoteItem("abc", at)
    private val remoteVideo = remoteItem("abc", at, MediaKind.VIDEO, durationMs = 5_000)

    @Test fun `a local item's thumbnail comes from MediaStore`() =
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/5"), 256), sources.thumbnail(local, 256))

    @Test fun `a remote item with a twin on the phone loads the twin`() {
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/7"), 256), sources.thumbnail(twin, 256))
        assertEquals(Uri.parse("content://media/external/images/media/7"), sources.photo(twin, fullSize = false))
    }

    @Test fun `a remote-only item's thumbnail comes from the server`() =
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=thumbnail", sources.thumbnail(remote, 256))

    @Test fun `a local photo is its MediaStore file`() =
        assertEquals(Uri.parse("content://media/external/images/media/5"), sources.photo(local, fullSize = false))

    @Test fun `a remote-only photo is the preview, or the full size when asked`() {
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", sources.photo(remote, fullSize = false))
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=fullsize", sources.photo(remote, fullSize = true))
    }

    @Test fun `a local video plays from MediaStore with the default data source`() {
        val video = item(5, at, MediaKind.VIDEO)
        assertEquals(Uri.parse("content://media/external/video/media/5"), sources.video(video))
        assertNull(sources.videoData(video))
    }

    @Test fun `a remote-only video streams from the server through the video cache`() {
        assertEquals(Uri.parse("https://immich.areca.cx/api/assets/abc/video/playback"), sources.video(remoteVideo))
        assertSame(serverVideoData, sources.videoData(remoteVideo))
    }

    @Test fun `without a server, local items still resolve`() {
        val libraryOnly = MediaSources(null)
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/5"), 256), libraryOnly.thumbnail(local, 256))
        assertEquals(Uri.parse("content://media/external/images/media/5"), libraryOnly.photo(local, fullSize = true))
    }

    @Test fun `without a server, a server-only item loads nothing`() {
        val libraryOnly = MediaSources(null)
        assertNull(libraryOnly.thumbnail(remote, 256))
        assertNull(libraryOnly.photo(remote, fullSize = false))
        assertNull(libraryOnly.video(remoteVideo))
    }

    @Test fun `a grid cell of a server-only item keeps the small thumbnail`() =
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=thumbnail", sources.thumbnail(remote, 448))

    @Test fun `a screen-sized thumbnail of a server-only item is the preview`() {
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", sources.thumbnail(remoteVideo, 2944))
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/5"), 2944), sources.thumbnail(local, 2944))
    }

    @Test fun `a collage tile of a server-only item is the small thumbnail up to 500 px, the preview beyond`() {
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=thumbnail", sources.collageTile(remote, 500))
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", sources.collageTile(remote, 501))
    }

    @Test fun `a collage tile of a phone file comes from MediaStore at its size`() {
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/5"), 1000), sources.collageTile(local, 1000))
        assertEquals(MediaThumbnail(Uri.parse("content://media/external/images/media/7"), 200), sources.collageTile(twin, 200))
    }

    @Test fun `an album card shows its cover's preview, nothing without a cover or a server`() {
        val album = ImmichAlbum("a1", "Baabe 2026", assetCount = 29, newestAt = at, coverAssetId = "abc")
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", sources.albumCover(album))
        assertNull(sources.albumCover(album.copy(coverAssetId = null)))
        assertNull(MediaSources(null).albumCover(album))
    }
}

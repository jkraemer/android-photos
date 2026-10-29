package net.jkraemer.photos.ui.detail

import android.net.Uri
import androidx.compose.ui.unit.Density
import coil3.memory.MemoryCache
import coil3.request.Options
import java.time.Instant
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.MediaThumbnail
import net.jkraemer.photos.media.MediaThumbnailKeyer
import net.jkraemer.photos.remoteItem
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PhotoRequestTest {
    private val context = RuntimeEnvironment.getApplication()
    private val density = Density(3f)
    private val sources = MediaSources(ImmichClient(OkHttpClient()) { ImmichConnection("https://immich.areca.cx", "secret-key") })

    @Test fun `a photo shows its film strip thumbnail while the full image loads`() {
        val photo = item(7, Instant.parse("2026-10-22T08:00:00Z"))
        val request = photoRequest(context, sources, photo, density)
        val stripKey = MediaThumbnailKeyer().key(stripThumbnail(sources, photo, density) as MediaThumbnail, Options(context))
        assertEquals(Uri.parse("content://media/external/images/media/7"), request.data)
        assertEquals(MemoryCache.Key(stripKey), request.placeholderMemoryCacheKey)
    }

    @Test fun `a server-only photo shows its server thumbnail while the preview loads`() {
        val photo = remoteItem("abc", Instant.parse("2026-10-22T08:00:00Z"))
        val request = photoRequest(context, sources, photo, density)
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", request.data)
        assertEquals(
            MemoryCache.Key("https://immich.areca.cx/api/assets/abc/thumbnail?size=thumbnail"),
            request.placeholderMemoryCacheKey,
        )
    }
}

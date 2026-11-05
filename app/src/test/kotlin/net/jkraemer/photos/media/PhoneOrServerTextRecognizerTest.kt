package net.jkraemer.photos.media

import android.graphics.Bitmap
import coil3.asImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import coil3.size.SizeResolver
import java.time.Instant
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.FakeTextRecognizer
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.remoteItem
import net.jkraemer.photos.useFakeImages
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PhoneOrServerTextRecognizerTest {
    private val at = Instant.parse("2026-10-22T08:00:00Z")
    private val sources = MediaSources(ImmichClient(OkHttpClient()) { ImmichConnection("https://immich.areca.cx", "secret-key") })
    private val requests = mutableListOf<ImageRequest>()
    private val read = mutableListOf<Bitmap>()
    private val recognizer = PhoneOrServerTextRecognizer(
        FakeTextRecognizer(text = { "library text of ${it.id.key}" }),
        RuntimeEnvironment.getApplication(),
        sources,
        readText = { read += it; "server text" },
    )

    @Before fun images() = useFakeImages(width = 1440, height = 1080, requests = requests)

    @Test fun `items on the phone are read from the phone's file`() = runBlocking {
        assertEquals("library text of abc", recognizer.recognise(remoteItem("abc", at, localTwin = 7)))
        assertEquals("library text of 5", recognizer.recognise(item(5, at)))
        assertEquals(emptyList<ImageRequest>(), requests)
    }

    @Test fun `server-only photos are read from the preview the detail view shows`() = runBlocking {
        assertEquals("server text", recognizer.recognise(remoteItem("abc", at)))
        val request = requests.single()
        assertEquals("https://immich.areca.cx/api/assets/abc/thumbnail?size=preview", request.data)
        assertFalse(request.allowHardware)
        assertEquals(SizeResolver(Size(3000, 3000)), request.sizeResolver)
        assertEquals(listOf(1440 to 1080), read.map { it.width to it.height })
        assertEquals(Bitmap.Config.ARGB_8888, read.single().config)
    }

    @Test fun `the preview stays intact in Coil's cache after reading`() = runBlocking {
        val cached = Bitmap.createBitmap(1440, 1080, Bitmap.Config.RGB_565)
        useFakeImages(requests = requests, image = cached.asImage())
        recognizer.recognise(remoteItem("abc", at))
        assertFalse(cached.isRecycled)
        assertNotSame(cached, read.single())
        assertEquals(Bitmap.Config.ARGB_8888, read.single().config)
    }
}

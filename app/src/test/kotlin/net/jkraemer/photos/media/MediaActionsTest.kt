package net.jkraemer.photos.media

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.remoteItem
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MediaActionsTest {
    @Test fun `share intent carries the item uri and mime type`() {
        val chooser = shareIntent(MediaItem(MediaId.Local(7), Instant.EPOCH, MediaKind.IMAGE, "image/jpeg", 0))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("image/jpeg", send.type)
        assertEquals(
            Uri.parse("content://media/external/images/media/7"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun `map intent views the point as a geo link`() {
        val view = mapIntent(GeoPoint(54.5021, 11.2312))
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals(Uri.parse("geo:54.5021,11.2312?q=54.5021,11.2312"), view.data)
    }

    private val context = RuntimeEnvironment.getApplication()
    private val server = MockWebServer()
    private lateinit var connection: ImmichConnection
    private val http = OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { connection }).build()
    private val client = ImmichClient(http) { connection }
    private val photoBytes = ByteArray(5000) { it.toByte() }
    /** Asset ids whose details request fails, as for an asset deleted on the server meanwhile. */
    private val withoutDetails = mutableSetOf<String>()
    /** Asset ids whose details come with a taken time that is no timestamp. */
    private val unreadableDetails = mutableSetOf<String>()
    /** File names the server reports, by asset id; IMG_4661.HEIC for the others. */
    private val fileNames = mutableMapOf<String, String>()

    /**
     * FileProvider caches its roots in a static map for the life of the JVM,
     * while Robolectric gives each test its own cache directory.
     */
    @Before fun forgetFileProviderRoots() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                return when {
                    request.getHeader("x-api-key") != "test-key" -> MockResponse().setResponseCode(401)
                    path.endsWith("/original") && path.contains("/broken/") -> MockResponse().setResponseCode(500)
                    path.endsWith("/original") && path.contains("/slow/") ->
                        MockResponse().setBody(Buffer().write(photoBytes)).setBodyDelay(500, TimeUnit.MILLISECONDS)
                    path.endsWith("/original") && path.contains("/cut/") ->
                        MockResponse().setBody(Buffer().write(photoBytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    path.endsWith("/original") -> MockResponse().setBody(Buffer().write(photoBytes))
                    withoutDetails.any { path == "/api/assets/$it" } -> MockResponse().setResponseCode(404)
                    unreadableDetails.any { path == "/api/assets/$it" } ->
                        MockResponse().setBody(details(path.substringAfterLast('/')).replace("2026-10-13T04:29:57.294Z", "yesterday"))
                    else -> MockResponse().setBody(details(path.substringAfterLast('/')))
                }
            }
        }
        server.start()
        connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
    }

    @After fun stop() = server.shutdown()

    private fun details(assetId: String) = """
        {"id": "$assetId", "originalFileName": "${fileNames[assetId] ?: "IMG_4661.HEIC"}", "originalMimeType": "image/heic",
         "fileCreatedAt": "2026-10-13T04:29:57.294Z", "exifInfo": {}}
    """.trimIndent()

    private fun share(item: MediaItem) = runBlocking { shareFile(item, client, http, context) }
        .getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!

    private fun sharedFile(uri: Uri) = File(context.cacheDir, "shared/" + uri.lastPathSegment)

    @Test fun `remote share downloads the original`() {
        val send = share(remoteItem("abc", Instant.EPOCH))
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals(Uri.parse("content://net.jkraemer.photos.files/shared/IMG_4661.HEIC"), uri)
        assertArrayEquals(photoBytes, sharedFile(uri).readBytes())
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun `a remote share is typed as the server's original, not as the item guessed`() {
        // A Library server item without a search hit is guessed to be a JPEG.
        assertEquals("image/heic", share(remoteItem("abc", Instant.EPOCH)).type)
    }

    @Test fun `a remote share without details keeps the item's type`() {
        withoutDetails += "abc"
        assertEquals("image/jpeg", share(remoteItem("abc", Instant.EPOCH)).type)
    }

    @Test fun `a second remote share deletes the first file`() {
        withoutDetails += "def"
        val first = sharedFile(share(remoteItem("abc", Instant.EPOCH)).getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!)
        val second = sharedFile(share(remoteItem("def", Instant.EPOCH)).getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!)
        assertFalse(first.exists())
        assertTrue(second.exists())
    }

    @Test fun `a remote share without details names the file after the asset`() {
        withoutDetails += "abc"
        val send = share(remoteItem("abc", Instant.EPOCH))
        assertEquals(
            Uri.parse("content://net.jkraemer.photos.files/shared/abc.jpg"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
    }

    @Test fun `a remote share with unreadable details names the file after the asset`() {
        unreadableDetails += "abc"
        val send = share(remoteItem("abc", Instant.EPOCH))
        assertEquals(
            Uri.parse("content://net.jkraemer.photos.files/shared/abc.jpg"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
    }

    @Test fun `a server file name that names no file falls back to the asset id`() {
        for (name in listOf("..", "", "photos/..")) {
            fileNames["abc"] = name
            val send = share(remoteItem("abc", Instant.EPOCH))
            assertEquals(
                name,
                Uri.parse("content://net.jkraemer.photos.files/shared/abc.heic"),
                send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
            )
        }
    }

    @Test fun `a share asked for while one is downloading is ignored`() = runBlocking {
        val shares = Collections.synchronizedList(mutableListOf<Intent>())
        val scope = CoroutineScope(Dispatchers.IO)
        val share: suspend () -> Unit = { shares += shareFile(remoteItem("slow", Instant.EPOCH), client, http, context) }
        val first = startShare(scope, null, share)
        // The first download is under way before the second share is asked for.
        while (server.requestCount < 2) delay(10)
        val second = startShare(scope, first, share)
        second.join()
        first.join()
        assertEquals(1, shares.size)
        val paths = (1..server.requestCount).map { server.takeRequest().path }
        assertEquals(listOf("/api/assets/slow", "/api/assets/slow/original"), paths)
        // Once it is done, the next share starts.
        startShare(scope, first, share).join()
        assertEquals(2, shares.size)
    }

    @Test fun `a refused download throws`() {
        try {
            share(remoteItem("broken", Instant.EPOCH))
            fail("expected an IOException")
        } catch (_: IOException) {
        }
    }

    @Test fun `a download cut off midway throws and leaves no file`() {
        try {
            share(remoteItem("cut", Instant.EPOCH))
            fail("expected an IOException")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<String>(), File(context.cacheDir, "shared").list().orEmpty().toList())
    }

    @Test fun `an item with a phone copy shares that copy without the server`() {
        val send = share(remoteItem("abc", Instant.EPOCH, localTwin = 7))
        assertEquals(
            Uri.parse("content://media/external/images/media/7"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertEquals(0, server.requestCount)
    }
}

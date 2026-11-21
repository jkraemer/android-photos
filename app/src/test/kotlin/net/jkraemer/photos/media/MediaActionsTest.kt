package net.jkraemer.photos.media

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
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
import net.jkraemer.photos.CameraRollProvider
import net.jkraemer.photos.OnePhotoMediaProvider
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MediaActionsTest {
    @Test fun `a phone item's share carries its uri and mime type, readable by the receiver`() {
        val chooser = runBlocking { shareFiles(listOf(localImage), client, http, context) }!!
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

    @Test fun `a trash request names each file in its own collection`() {
        Robolectric.setupContentProvider(OnePhotoMediaProvider::class.java, MediaStore.AUTHORITY)
        CameraRollProvider.trashRequests.clear()
        trashRequest(context.contentResolver, setOf(PhoneFile(1, MediaKind.IMAGE), PhoneFile(2, MediaKind.VIDEO)))
        assertEquals(
            listOf(listOf(Uri.parse("content://media/external/images/media/1"), Uri.parse("content://media/external/video/media/2"))),
            CameraRollProvider.trashRequests.toList(),
        )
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
    /** MIME types the server reports, by asset id; image/heic for the others. */
    private val mimeTypes = mutableMapOf<String, String>()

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
                    path.endsWith("/original") && path.contains("/other/") ->
                        MockResponse().setBody(Buffer().write(photoBytes.reversedArray()))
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
        {"id": "$assetId", "originalFileName": "${fileNames[assetId] ?: "IMG_4661.HEIC"}", "originalMimeType": "${mimeTypes[assetId] ?: "image/heic"}",
         "fileCreatedAt": "2026-10-13T04:29:57.294Z", "exifInfo": {}}
    """.trimIndent()

    private fun share(item: MediaItem) = share(listOf(item))

    private fun share(items: List<MediaItem>, onProgress: (Int, Int) -> Unit = { _, _ -> }) =
        runBlocking { shareFiles(items, client, http, context, onProgress) }!!
            .getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!

    private val localImage = MediaItem(MediaId.Local(7), Instant.EPOCH, MediaKind.IMAGE, "image/jpeg", 0)

    private fun sharedFile(uri: Uri) = File(context.cacheDir, uri.path!!.removePrefix("/"))

    @Test fun `remote share downloads the original`() {
        val send = share(remoteItem("abc", Instant.EPOCH))
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals(Uri.parse("content://net.jkraemer.photos.files/shared/abc/IMG_4661.HEIC"), uri)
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
            Uri.parse("content://net.jkraemer.photos.files/shared/abc/abc.jpg"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
    }

    @Test fun `a remote share with unreadable details names the file after the asset`() {
        unreadableDetails += "abc"
        val send = share(remoteItem("abc", Instant.EPOCH))
        assertEquals(
            Uri.parse("content://net.jkraemer.photos.files/shared/abc/abc.jpg"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
    }

    @Test fun `a server file name that names no file falls back to the asset id`() {
        for (name in listOf("..", "", "photos/..")) {
            fileNames["abc"] = name
            val send = share(remoteItem("abc", Instant.EPOCH))
            assertEquals(
                name,
                Uri.parse("content://net.jkraemer.photos.files/shared/abc/abc.heic"),
                send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
            )
        }
    }

    @Test fun `a share asked for while one is downloading is ignored`() = runBlocking {
        val shares = Collections.synchronizedList(mutableListOf<Intent>())
        val scope = CoroutineScope(Dispatchers.IO)
        val share: suspend () -> Unit = { shares += shareFiles(listOf(remoteItem("slow", Instant.EPOCH)), client, http, context) }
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
        assertEquals(emptyList<File>(), File(context.cacheDir, "shared").walkTopDown().filter { it.isFile }.toList())
    }

    @Test fun `an item with a phone copy shares that copy without the server`() {
        val send = share(remoteItem("abc", Instant.EPOCH, localTwin = 7))
        assertEquals(
            Uri.parse("content://media/external/images/media/7"),
            send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertEquals(0, server.requestCount)
    }

    private fun streams(send: Intent) = send.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)!!

    private fun twoServerPhotosAndALocalOne(): Intent {
        fileNames["a"] = "a.heic"
        fileNames["b"] = "b.heic"
        return share(listOf(localImage, remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH)))
    }

    @Test fun `two server photos with the same name both arrive`() {
        fileNames["abc"] = "IMG_1.HEIC"
        fileNames["other"] = "IMG_1.HEIC"
        val uris = streams(share(listOf(remoteItem("abc", Instant.EPOCH), remoteItem("other", Instant.EPOCH))))
        assertEquals(listOf("IMG_1.HEIC", "IMG_1.HEIC"), uris.map { it.lastPathSegment })
        assertArrayEquals(photoBytes, sharedFile(uris[0]).readBytes())
        assertArrayEquals(photoBytes.reversedArray(), sharedFile(uris[1]).readBytes())
    }

    @Test fun `an asset id that is not a plain name fails the share and writes nothing outside shared`() {
        for (id in listOf("..", "../x", "a/b", ".", "")) {
            try {
                share(remoteItem(id, Instant.EPOCH))
                fail("expected an IOException for '$id'")
            } catch (_: IOException) {
            }
            assertEquals(id, emptyList<File>(), context.cacheDir.walkTopDown().filter { it.isFile }.toList())
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun `several items share as one multiple share with every uri granted`() {
        val send = twoServerPhotosAndALocalOne()
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals(
            listOf(
                Uri.parse("content://media/external/images/media/7"),
                Uri.parse("content://net.jkraemer.photos.files/shared/a/a.heic"),
                Uri.parse("content://net.jkraemer.photos.files/shared/b/b.heic"),
            ),
            streams(send),
        )
        val clip = send.clipData!!
        assertEquals(streams(send), (0 until clip.itemCount).map { clip.getItemAt(it).uri })
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun `a share of photos and videos is typed for any file`() {
        fileNames["a"] = "a.mp4"
        mimeTypes["a"] = "video/mp4"
        fileNames["b"] = "b.heic"
        assertEquals("*/*", share(listOf(remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH))).type)
    }

    @Test fun `photos only share as images`() {
        fileNames["a"] = "a.jpg"
        mimeTypes["a"] = "image/jpeg"
        fileNames["b"] = "b.heic"
        assertEquals("image/*", share(listOf(remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH))).type)
    }

    @Test fun `videos only share as videos`() {
        fileNames["a"] = "a.mp4"
        mimeTypes["a"] = "video/mp4"
        fileNames["b"] = "b.mov"
        mimeTypes["b"] = "video/quicktime"
        assertEquals("video/*", share(listOf(remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH))).type)
    }

    @Test fun `several items of one type share with that type`() {
        fileNames["a"] = "a.heic"
        fileNames["b"] = "b.heic"
        assertEquals("image/heic", share(listOf(remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH))).type)
    }

    @Test fun `the files of one share all stay until the next`() {
        val first = streams(twoServerPhotosAndALocalOne()).drop(1).map { sharedFile(it) }
        assertTrue(first.all { it.exists() })
        fileNames["c"] = "c.heic"
        share(remoteItem("c", Instant.EPOCH))
        assertTrue(first.none { it.exists() })
    }

    @Test fun `progress counts the downloads`() {
        fileNames["a"] = "a.heic"
        fileNames["b"] = "b.heic"
        val progress = mutableListOf<Pair<Int, Int>>()
        share(listOf(localImage, remoteItem("a", Instant.EPOCH), remoteItem("b", Instant.EPOCH))) { done, total ->
            progress += done to total
        }
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progress)
    }

    @Test fun `a share of nothing is no share and leaves the last share's files`() {
        val last = sharedFile(share(remoteItem("abc", Instant.EPOCH)).getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!)
        assertNull(runBlocking { shareFiles(emptyList(), client, http, context) })
        assertTrue(last.exists())
    }

    @Test fun `a failed download fails the whole share and leaves none of its files`() {
        fileNames["a"] = "a.heic"
        try {
            share(listOf(remoteItem("a", Instant.EPOCH), remoteItem("broken", Instant.EPOCH)))
            fail("expected an IOException")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<File>(), File(context.cacheDir, "shared").walkTopDown().filter { it.isFile }.toList())
    }
}

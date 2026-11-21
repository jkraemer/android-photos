package net.jkraemer.photos.media

import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.DeletionPlan
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.deletionPlan
import net.jkraemer.photos.immich.FakeLocalFiles
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.remoteItem
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RawCompanionsTest {
    private val t = Instant.parse("2026-11-20T12:00:00Z")
    private val server = MockWebServer()
    private val local = FakeLocalFiles()
    private lateinit var companions: RawCompanions

    private val cover = "PXL_20261120_120000000.RAW-01.COVER.jpg"
    private val dng = "PXL_20261120_120000000.RAW-02.ORIGINAL.dng"

    @Before fun start() {
        server.start()
        val connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        companions = RawCompanions(local, ImmichClient(OkHttpClient()) { connection })
    }

    @After fun stop() = server.shutdown()

    private fun file(id: Long, name: String, inCameraRoll: Boolean = true) = LocalFile(id, name, 10, t, inCameraRoll)

    private fun asset(id: String, name: String, mime: String = "image/jpeg", trashed: Boolean = false) = """
        {"id":"$id","originalFileName":"$name","originalMimeType":"$mime","fileCreatedAt":"2026-11-20T12:00:00.000Z",
         "localDateTime":"2026-11-20T13:00:00.000Z","updatedAt":"2026-11-20T12:00:01.000Z","isTrashed":$trashed,
         "visibility":"timeline","exifInfo":{"fileSizeInByte":10}}"""

    private fun respond(body: String) = server.enqueue(MockResponse().setBody(body))
    private fun respondHits(vararg hits: String) = respond("""{"assets":{"items":[${hits.joinToString(",")}],"nextCursor":null}}""")

    private fun withCompanions(vararg items: MediaItem): DeletionPlan = runBlocking {
        companions.withRawCompanions(deletionPlan(items.toList()), items.toList())
    }

    /** The next request the server got; a request that never comes fails the test rather than blocking it. */
    private fun nextRequest(): RecordedRequest = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)) { "no request" }

    /** The file names the server was searched for, from the next request. */
    private fun searchedNames(): List<String> {
        val request = nextRequest()
        assertEquals("/api/search/metadata", request.path)
        val names = JSONObject(request.body.readUtf8()).getJSONObject("filter").getJSONObject("originalFileName").getJSONArray("in")
        return (0 until names.length()).map { names.getString(it) }
    }

    @Test fun `a phone cover takes its camera-roll DNG, not a copy outside the camera roll`() {
        local.files = listOf(file(1, cover), file(2, dng), file(3, dng, inCameraRoll = false))
        val plan = withCompanions(item(1, t))
        assertEquals(setOf(PhoneFile(1, MediaKind.IMAGE), PhoneFile(2, MediaKind.IMAGE)), plan.phoneFiles)
        assertEquals(emptySet<String>(), plan.serverAssets)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a server cover takes its DNG asset, not a trashed one or another type`() {
        respond(asset("c", cover))
        respondHits(asset("d", dng, mime = "image/dng"), asset("old", dng, mime = "image/dng", trashed = true), asset("j", dng))
        val plan = withCompanions(remoteItem("c", t))
        assertEquals(setOf("c", "d"), plan.serverAssets)
        assertEquals(emptySet<PhoneFile>(), plan.phoneFiles)
        assertEquals("/api/assets/c", nextRequest().path)
        assertEquals(listOf(dng), searchedNames())
    }

    @Test fun `a twin cover takes its DNG on both sides, named by the phone`() {
        local.files = listOf(file(1, cover), file(2, dng))
        respondHits(asset("d", dng, mime = "image/dng"))
        val plan = withCompanions(item(1, t).copy(twinAssetId = "c"))
        assertEquals(setOf("c", "d"), plan.serverAssets)
        assertEquals(setOf(PhoneFile(1, MediaKind.IMAGE), PhoneFile(2, MediaKind.IMAGE)), plan.phoneFiles)
        assertEquals(listOf(dng), searchedNames())
        assertEquals(1, server.requestCount)
    }

    @Test fun `a server cover with a phone copy elsewhere leaves the phone's DNGs alone`() {
        local.files = listOf(file(7, cover, inCameraRoll = false), file(2, dng))
        respondHits(asset("d", dng, mime = "image/dng"))
        val plan = withCompanions(remoteItem("c", t, localTwin = 7))
        assertEquals(setOf("c", "d"), plan.serverAssets)
        assertEquals(emptySet<PhoneFile>(), plan.phoneFiles)
    }

    @Test fun `a photo that is no RAW cover adds nothing`() {
        local.files = listOf(file(1, "PXL_20261120_120000000.jpg"), file(2, dng))
        respond(asset("r", "IMG_1234.JPG"))
        val items = arrayOf(item(1, t), remoteItem("r", t))
        assertEquals(deletionPlan(items.toList()), withCompanions(*items))
        assertEquals("/api/assets/r", nextRequest().path)
        assertEquals(1, server.requestCount)
    }
}

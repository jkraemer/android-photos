package net.jkraemer.photos.immich

import java.io.File
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Month
import net.jkraemer.photos.core.PhotoCheck
import net.jkraemer.photos.core.Presence
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class PhotoChecksTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var storeDir: File
    private lateinit var client: ImmichClient
    private lateinit var serverUrl: String
    /** The server the checks belong to; a test may switch it without the client noticing. */
    @Volatile private var connectedServer: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var checks: PhotoChecks

    /** What the fake server holds: MIME types by asset id, and the OCR answer of each asset. */
    private val mimes = mutableMapOf<String, String>()
    private val ocr = mutableMapOf<String, String>()
    private val failingOcr = mutableSetOf<String>()
    @Volatile private var holdMimes = false
    @Volatile private var holdOcr = false
    private val held = CountDownLatch(1)
    private val release = CountDownLatch(1)

    /** Requests being answered now, and the most there ever were at once. */
    private var inFlight = 0
    private var mostInFlight = 0

    /** Requests in order: `mimes <gte> <lt>` and `ocr <asset id>`. */
    private val requests = mutableListOf<String>()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        serverUrl = server.url("/").toString().trimEnd('/')
        connectedServer = serverUrl
        val connection = ImmichConnection(serverUrl, "test-key")
        storeDir = File(tmp.root, "immich-timeline")
        client = ImmichClient(OkHttpClient(), { connection })
        checks = newChecks()
    }

    @After fun stop() {
        release.countDown()
        scope.cancel()
        runCatching { server.shutdown() }
    }

    private fun newChecks() = PhotoChecks(client, storeDir, scope) { connectedServer }

    private fun answer(request: RecordedRequest): MockResponse {
        synchronized(this) { mostInFlight = maxOf(mostInFlight, ++inFlight) }
        try {
            return answered(request)
        } finally {
            synchronized(this) { inFlight-- }
        }
    }

    private fun answered(request: RecordedRequest): MockResponse {
        val path = request.path!!
        return when {
            path == "/api/search/metadata" -> {
                val takenAt = JSONObject(request.body.readUtf8()).getJSONObject("filter").getJSONObject("takenAt")
                record("mimes ${takenAt.getString("gte")} ${takenAt.getString("lt")}")
                if (holdMimes) hold()
                val items = JSONArray().apply {
                    mimes.forEach { (id, mime) -> put(JSONObject().put("id", id).put("originalMimeType", mime)) }
                }
                MockResponse().setBody(JSONObject().put("assets", JSONObject().put("items", items).put("nextCursor", JSONObject.NULL)).toString())
            }
            path.startsWith("/api/assets/") && path.endsWith("/ocr") -> {
                val id = path.removePrefix("/api/assets/").removeSuffix("/ocr")
                record("ocr $id")
                if (holdOcr) hold()
                synchronized(this) {
                    if (id in failingOcr) MockResponse().setResponseCode(500) else MockResponse().setBody(ocr[id] ?: "[]")
                }
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun record(request: String) = synchronized(this) { requests += request }

    private fun hold() {
        held.countDown()
        release.await(10, TimeUnit.SECONDS)
    }

    /** Waits for every refinement launched so far. */
    private suspend fun settle() = withTimeout(10_000) { scope.coroutineContext.job.children.forEach { it.join() } }

    private fun requestsMade() = synchronized(this) { requests.toList() }

    /** The months whose MIME types were asked for, in order; each range ends at noon UTC on the next month's first. */
    private fun monthsAsked() = requestsMade().filter { it.startsWith("mimes ") }
        .map { YearMonth.from(Instant.parse(it.split(" ")[2]).atZone(ZoneOffset.UTC)).minusMonths(1) }

    private fun logged() = ShadowLog.getLogsForTag("PhotoChecks").map { it.msg }

    private val october = YearMonth.of(2026, 10)
    private val takenAt = Instant.parse("2026-10-15T12:00:00Z")

    private fun serverOnly(assetId: String) =
        MediaItem(MediaId.Remote(assetId), takenAt, MediaKind.IMAGE, "image/jpeg", 0, presence = Presence.SERVER_ONLY)

    private fun twin(mediaStoreId: Long, assetId: String, mimeType: String = "image/jpeg") =
        MediaItem(MediaId.Local(mediaStoreId), takenAt, MediaKind.IMAGE, mimeType, 0, presence = Presence.PHONE_AND_SERVER, twinAssetId = assetId)

    private fun phoneOnly(mediaStoreId: Long, mimeType: String = "image/jpeg") =
        MediaItem(MediaId.Local(mediaStoreId), takenAt, MediaKind.IMAGE, mimeType, 0, presence = Presence.PHONE_ONLY)

    /** A text line covering a hundredth of the photo. */
    private fun box() = JSONObject()
        .put("x1", 0.1).put("y1", 0.1).put("x2", 0.2).put("y2", 0.1)
        .put("x3", 0.2).put("y3", 0.2).put("x4", 0.1).put("y4", 0.2).put("isVisible", true)

    private fun page() = JSONArray().apply { repeat(15) { put(box()) } }.toString()
    private fun sign() = JSONArray().put(box()).toString()

    @Test fun `refinement asks only for months shown and at most once per photo`() = runBlocking {
        val photo = serverOnly("r1")
        val screenshot = serverOnly("r2")
        val twinned = twin(1, "t")
        val local = phoneOnly(2)
        // The neighbouring month's photo comes back from the widened range.
        mimes += mapOf("r1" to "image/jpeg", "r2" to "image/png", "t" to "image/jpeg", "x" to "image/jpeg")
        ocr["r1"] = sign()
        val month = Month(october, listOf(photo, screenshot, twinned, local))
        val picks = listOf(photo, screenshot, twinned, local)
        holdMimes = true

        checks.refine(month, picks)
        assertTrue(held.await(10, TimeUnit.SECONDS))
        checks.refine(month, picks)
        release.countDown()
        settle()

        // From the month's start at UTC+14 up to the next one's at UTC-12, so every photo's own clock is covered;
        // a screenshot needs no OCR, and a phone-only photo no request at all.
        assertEquals(listOf("mimes 2026-09-30T10:00:00Z 2026-11-01T12:00:00Z", "ocr r1", "ocr t"), requestsMade())
        assertEquals(
            mapOf(
                MediaId.Remote("r1") to PhotoCheck(isScreenshot = false, isDocument = false),
                MediaId.Remote("r2") to PhotoCheck(isScreenshot = true, isDocument = null),
                MediaId.Remote("t") to PhotoCheck(isScreenshot = false, isDocument = null),
                MediaId.Remote("x") to PhotoCheck(isScreenshot = false, isDocument = null),
                MediaId.Local(1) to PhotoCheck(isScreenshot = false, isDocument = false),
            ),
            checks.checks.value,
        )

        checks.refine(month, picks)
        settle()
        assertEquals(3, requestsMade().size)
    }

    @Test fun `a month of checked server photos and phone photos asks nothing`() = runBlocking {
        val local = phoneOnly(2, "image/png")
        checks.refine(Month(october, listOf(local)), listOf(local))
        settle()
        assertEquals(emptyList<String>(), requestsMade())
        assertEquals(emptyMap<MediaId, PhotoCheck>(), checks.checks.value)
    }

    @Test fun `a pick found to be a document is checked and stored`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        ocr["d"] = page()

        checks.refine(Month(october, listOf(document)), listOf(document))
        settle()

        assertEquals(mapOf(MediaId.Remote("d") to PhotoCheck(isScreenshot = false, isDocument = true)), checks.checks.value)
        assertTrue(File(storeDir, "checks.json").exists())
    }

    @Test fun `checks survive a restart`() = runBlocking {
        val document = serverOnly("d")
        val twinned = twin(1, "t")
        mimes["d"] = "image/jpeg"
        ocr["d"] = page()
        val month = Month(october, listOf(document, twinned))
        checks.refine(month, month.items)
        settle()

        val restarted = newChecks()
        restarted.load()
        assertEquals(checks.checks.value, restarted.checks.value)

        requests.clear()
        restarted.refine(month, month.items)
        settle()
        assertEquals(emptyList<String>(), requestsMade())
    }

    @Test fun `clear of the timeline removes the checks`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        checks.refine(Month(october, listOf(document)), listOf(document))
        settle()

        TimelineRepository(client, storeDir) { connectedServer }.clear()

        val restarted = newChecks()
        restarted.load()
        assertEquals(emptyMap<MediaId, PhotoCheck>(), restarted.checks.value)
    }

    @Test fun `clear forgets the checks, in memory and stored`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        val month = Month(october, listOf(document))
        checks.refine(month, listOf(document))
        settle()

        checks.clear()

        assertEquals(emptyMap<MediaId, PhotoCheck>(), checks.checks.value)
        assertFalse(File(storeDir, "checks.json").exists())
        requests.clear()
        checks.refine(month, listOf(document))
        settle()
        assertEquals(listOf("mimes 2026-09-30T10:00:00Z 2026-11-01T12:00:00Z", "ocr d"), requestsMade())
    }

    @Test fun `a refinement running across a clear stores nothing`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        ocr["d"] = page()
        holdOcr = true

        checks.refine(Month(october, listOf(document)), listOf(document))
        assertTrue(held.await(10, TimeUnit.SECONDS))
        checks.clear()
        release.countDown()
        settle()

        assertEquals(emptyMap<MediaId, PhotoCheck>(), checks.checks.value)
        assertFalse(File(storeDir, "checks.json").exists())
    }

    @Test fun `a failed request is retried later`() = runBlocking {
        val photo = serverOnly("r1")
        val other = serverOnly("r3")
        mimes += mapOf("r1" to "image/jpeg", "r3" to "image/jpeg")
        failingOcr += setOf("r1", "r3")
        val month = Month(october, listOf(photo, other))

        checks.refine(month, month.items)
        settle()

        assertEquals(1, logged().size)
        assertTrue(logged().single(), logged().single().startsWith("Checking 2026-10 failed, trying again later: "))
        // What was found before the failure is kept, so the MIME types are not asked again.
        assertEquals(PhotoCheck(isScreenshot = false, isDocument = null), checks.checks.value[MediaId.Remote("r1")])

        synchronized(this@PhotoChecksTest) { failingOcr.clear() }
        requests.clear()
        checks.refine(month, month.items)
        settle()

        assertEquals(listOf("ocr r1", "ocr r3"), requestsMade())
        assertEquals(PhotoCheck(isScreenshot = false, isDocument = false), checks.checks.value[MediaId.Remote("r1")])
        assertEquals(1, logged().size)
    }

    @Test fun `a call for a month being checked runs once that check ends`() = runBlocking {
        val first = serverOnly("a")
        val replacement = serverOnly("b")
        mimes += mapOf("a" to "image/jpeg", "b" to "image/jpeg")
        ocr["a"] = page()
        ocr["b"] = page()
        val month = Month(october, listOf(first, replacement))
        holdOcr = true

        checks.refine(month, listOf(first))
        assertTrue(held.await(10, TimeUnit.SECONDS))
        // The picks recomputed after the first turned out to be a document.
        checks.refine(month, listOf(replacement))
        release.countDown()
        settle()

        assertEquals(listOf("mimes 2026-09-30T10:00:00Z 2026-11-01T12:00:00Z", "ocr a", "ocr b"), requestsMade())
        assertEquals(PhotoCheck(isScreenshot = false, isDocument = true), checks.checks.value[MediaId.Remote("b")])
    }

    @Test fun `only a few months are checked at once`() = runBlocking {
        mimes["x"] = "image/jpeg"
        holdMimes = true
        val months = (6..9).map { m -> Month(YearMonth.of(2026, m), listOf(serverOnly("m$m"))) }

        months.forEach { checks.refine(it, it.items) }
        withTimeout(10_000) { while (synchronized(this@PhotoChecksTest) { inFlight } < 2) delay(10) }
        // Time for a third request to arrive, were it let through.
        delay(300)
        assertEquals(2, synchronized(this@PhotoChecksTest) { inFlight })
        release.countDown()
        settle()

        assertEquals(4, requestsMade().count { it.startsWith("mimes") })
        assertEquals(2, mostInFlight)
    }

    @Test fun `the months asked for last are checked first, and those waiting longest are dropped`() = runBlocking {
        mimes["x"] = "image/jpeg"
        holdMimes = true
        val months = (1..12).map { m -> Month(YearMonth.of(2026, m), listOf(serverOnly("m$m"))) }

        months.take(2).forEach { checks.refine(it, it.items) }
        withTimeout(10_000) { while (synchronized(this@PhotoChecksTest) { inFlight } < 2) delay(10) }
        // A fling past ten more months while the first two are checked.
        months.drop(2).forEach { checks.refine(it, it.items) }
        release.countDown()
        settle()

        val asked = monthsAsked()
        assertEquals((1..2).map { YearMonth.of(2026, it) }.toSet(), asked.take(2).toSet())
        assertEquals((7..12).map { YearMonth.of(2026, it) }.toSet(), asked.drop(2).toSet())
        assertTrue(asked.toString(), asked.indexOf(YearMonth.of(2026, 12)) < asked.indexOf(YearMonth.of(2026, 7)))
    }

    @Test fun `checks are stored a little after they are found, and at once when no month is left to check`() = runBlocking {
        val document = serverOnly("d")
        val screenshot = serverOnly("s")
        mimes += mapOf("d" to "image/jpeg", "s" to "image/png")
        ocr["d"] = page()
        holdOcr = true
        val file = File(storeDir, "checks.json")

        checks.refine(Month(october, listOf(document)), listOf(document))
        assertTrue(held.await(10, TimeUnit.SECONDS))
        // A screenshot needs no OCR, so September is checked while October waits for its answer.
        checks.refine(Month(YearMonth.of(2026, 9), listOf(screenshot)), listOf(screenshot))
        withTimeout(10_000) { checks.checks.first { MediaId.Remote("s") in it } }
        assertFalse(file.exists())
        withTimeout(10_000) { while (!file.exists()) delay(20) }
        assertEquals(checks.checks.value, newChecks().apply { load() }.checks.value)

        release.countDown()
        withTimeout(10_000) { checks.checks.first { it[MediaId.Remote("d")]?.isDocument == true } }
        // Well before the next write would be due.
        withTimeout(1_000) { while (newChecks().apply { load() }.checks.value != checks.checks.value) delay(20) }
    }

    @Test fun `a load before the server is known loads once it is`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        checks.refine(Month(october, listOf(document)), listOf(document))
        settle()

        connectedServer = null
        val restarted = newChecks()
        restarted.load()
        assertEquals(emptyMap<MediaId, PhotoCheck>(), restarted.checks.value)

        connectedServer = serverUrl
        restarted.load()
        assertEquals(checks.checks.value, restarted.checks.value)
    }

    @Test fun `checks stored for another server are not loaded`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        checks.refine(Month(october, listOf(document)), listOf(document))
        settle()

        connectedServer = "https://other.example"
        val restarted = newChecks()
        restarted.load()

        assertEquals(emptyMap<MediaId, PhotoCheck>(), restarted.checks.value)
    }

    @Test fun `a refinement whose server changed meanwhile stores nothing`() = runBlocking {
        val document = serverOnly("d")
        mimes["d"] = "image/jpeg"
        ocr["d"] = page()
        holdOcr = true

        checks.refine(Month(october, listOf(document)), listOf(document))
        assertTrue(held.await(10, TimeUnit.SECONDS))
        connectedServer = "https://other.example"
        release.countDown()
        settle()

        assertEquals(emptyMap<MediaId, PhotoCheck>(), checks.checks.value)
        assertFalse(File(storeDir, "checks.json").exists())
    }
}

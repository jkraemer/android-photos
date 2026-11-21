package net.jkraemer.photos.immich

import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class TimelineRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var storeDir: File
    private lateinit var client: ImmichClient
    private lateinit var repository: TimelineRepository
    /** The connection in use; a test may switch it to [otherServer] or drop it. */
    private var connection: ImmichConnection? = null

    /** What the fake server holds; tests change it between refreshes. */
    private var overviewEtag = "\"o1\""
    private val months = linkedMapOf<String, List<String>>()
    private val monthEtags = mutableMapOf<String, String>()
    private var changed = listOf<String>()
    private val named = mutableListOf<String>()
    private var dngs = listOf<String>()
    private var stacks = "[]"
    private var failingMonth: String? = null
    private var holdMonths = false
    private val monthEntered = CountDownLatch(1)
    private val releaseMonth = CountDownLatch(1)

    /** Requests in order: the overview, months, stacks, and searches by the filter they use. */
    private val requests = mutableListOf<String>()
    private val changedSinceAfter = mutableListOf<String>()
    private val namesAsked = mutableListOf<List<String>>()

    private val date = "Thu, 29 Oct 2026 10:00:00 GMT"

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this@TimelineRepositoryTest) {
                answer(request)
            }
        }
        server.start()
        connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        storeDir = File(tmp.root, "immich-timeline")
        client = ImmichClient(OkHttpClient(), { connection })
        repository = newRepository()
    }

    @After fun stop() {
        releaseMonth.countDown()
        runCatching { server.shutdown() }
        runCatching { otherServer.shutdown() }
    }

    private fun newRepository() = TimelineRepository(client, storeDir, { connection?.serverUrl })

    /** Another Immich: one month with asset `other-1`, no stacks, no search hits. */
    private val otherServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this@TimelineRepositoryTest) {
                val path = request.path!!
                when {
                    path.startsWith("/api/timeline/buckets?") -> {
                        otherRequests += "overview ${request.getHeader("If-None-Match") ?: "-"}"
                        MockResponse().setHeader("Date", date).setHeader("ETag", "\"other\"")
                            .setBody("""[{"timeBucket":"2026-08-01","count":1}]""")
                    }
                    path.startsWith("/api/timeline/bucket?") -> MockResponse().setHeader("Date", date).setBody(bucket(listOf("other-1")))
                    path == "/api/stacks" -> MockResponse().setBody("[]")
                    path == "/api/search/metadata" -> MockResponse().setBody("""{"assets":{"items":[],"nextCursor":null}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
    }
    private val otherRequests = mutableListOf<String>()

    private fun switchToOtherServer() {
        otherServer.start()
        connection = ImmichConnection(otherServer.url("/").toString().trimEnd('/'), "test-key")
    }

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.path!!
        val ifNoneMatch = request.getHeader("If-None-Match")
        return when {
            path.startsWith("/api/timeline/buckets?") -> {
                requests += "overview"
                if (ifNoneMatch == overviewEtag) {
                    MockResponse().setResponseCode(304).setHeader("Date", date)
                } else {
                    val counts = JSONArray().apply {
                        months.forEach { (month, ids) -> put(JSONObject().put("timeBucket", month).put("count", ids.size)) }
                    }
                    MockResponse().setHeader("Date", date).setHeader("ETag", overviewEtag).setBody(counts.toString())
                }
            }
            path.startsWith("/api/timeline/bucket?") -> {
                val month = path.substringAfter("timeBucket=").substringBefore('&')
                requests += "month $month ${ifNoneMatch ?: "-"}"
                if (holdMonths) {
                    monthEntered.countDown()
                    releaseMonth.await(10, TimeUnit.SECONDS)
                }
                when {
                    month == failingMonth -> MockResponse().setResponseCode(500)
                    ifNoneMatch != null && ifNoneMatch == monthEtags[month] ->
                        MockResponse().setResponseCode(304).setHeader("Date", date)
                    else -> MockResponse().setHeader("Date", date).setHeader("ETag", monthEtags.getValue(month))
                        .setBody(bucket(months.getValue(month)))
                }
            }
            path == "/api/stacks" -> {
                requests += "stacks"
                MockResponse().setBody(stacks)
            }
            path == "/api/search/metadata" -> {
                val filter = JSONObject(request.body.readUtf8()).getJSONObject("filter")
                val items = when {
                    filter.has("updatedAt") -> {
                        requests += "changed"
                        changedSinceAfter += filter.getJSONObject("updatedAt").getString("gt")
                        changed
                    }
                    filter.getJSONObject("originalFileName").has("in") -> {
                        requests += "named"
                        val names = filter.getJSONObject("originalFileName").getJSONArray("in")
                        val asked = (0 until names.length()).map { names.getString(it) }
                        namesAsked += asked
                        named.filter { item -> asked.any { item.contains("\"originalFileName\":\"$it\"") } }
                    }
                    else -> {
                        requests += "dngs"
                        dngs
                    }
                }
                MockResponse().setBody("""{"assets":{"items":[${items.joinToString(",")}],"nextCursor":null}}""")
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun bucket(ids: List<String>) = JSONObject()
        .put("id", JSONArray(ids))
        .put("fileCreatedAt", JSONArray(ids.map { "2026-10-15T13:14:22" }))
        .put("isImage", JSONArray(ids.map { true }))
        .put("duration", JSONArray(ids.map { JSONObject.NULL }))
        .put("localOffsetHours", JSONArray(ids.map { 1 }))
        .toString()

    private fun searchItem(id: String, name: String, month: String = "2026-10", mime: String = "image/jpeg") = """
        {"id":"$id","originalFileName":"$name","originalMimeType":"$mime","fileCreatedAt":"$month-26T10:03:06.256Z",
         "localDateTime":"$month-26T11:03:06.256Z","updatedAt":"2026-10-28T10:03:57.626Z","isTrashed":false,
         "visibility":"timeline","exifInfo":{"fileSizeInByte":10}}"""

    private fun serve(month: String, etag: String, vararg ids: String) {
        months[month] = ids.toList()
        monthEtags[month] = etag
    }

    private fun twoMonths() {
        serve("2026-10-01", "\"m10\"", "a", "b")
        serve("2026-09-01", "\"m09\"", "c", "raw")
        dngs = listOf(searchItem("raw", "IMG_2.dng", "2026-09", "image/dng"))
        stacks = """[{"primaryAssetId":"a","assets":[{"id":"a"},{"id":"hidden"}]}]"""
    }

    private fun storedFiles(): Map<String, ByteArray> =
        storeDir.listFiles().orEmpty().associate { it.name to it.readBytes() }

    private fun assetIds() = repository.timeline.value!!.assets.map { it.id }

    @Test fun `the first refresh loads every month and stores it`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg"))

        val loaded = repository.timeline.value!!
        assertEquals(listOf("a", "b", "c", "raw"), loaded.assets.map { it.id })
        assertEquals(setOf("raw"), loaded.dngIds)
        assertEquals(mapOf("hidden" to "a"), loaded.stackMembers)
        assertEquals(listOf("a"), loaded.hits.map { it.details.id })
        assertTrue(File(storeDir, "month-2026-10-01.json").exists())

        val reread = newRepository()
        assertNull(reread.timeline.value)
        reread.load()
        assertEquals(loaded, reread.timeline.value)
    }

    @Test fun `an unchanged server costs one overview and one search`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg"))
        val before = repository.timeline.value
        requests.clear()

        repository.refresh(setOf("IMG_1.jpg"))

        assertEquals(listOf("overview", "changed", "stacks"), requests)
        // The server's clock at the first overview, less a minute of overlap.
        assertEquals(listOf("2026-10-29T09:59:00Z"), changedSinceAfter)
        assertEquals(before, repository.timeline.value)
    }

    @Test fun `a changed month is reloaded with its etag`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        requests.clear()
        overviewEtag = "\"o2\""
        serve("2026-10-01", "\"m10b\"", "a", "b", "d")

        repository.refresh(emptySet())

        assertEquals(listOf("month 2026-10-01 \"m10\""), requests.filter { it.startsWith("month") })
        assertEquals(listOf("a", "b", "d", "c", "raw"), assetIds())

        val reread = newRepository()
        reread.load()
        assertEquals(repository.timeline.value, reread.timeline.value)
    }

    @Test fun `a same-month swap is caught by the change search`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        requests.clear()
        // Same count, so the overview's ETag and counts do not change; only the change search tells.
        serve("2026-10-01", "\"m10b\"", "a", "e")
        changed = listOf(searchItem("e", "IMG_5.jpg", "2026-10"))

        repository.refresh(emptySet())

        assertEquals(listOf("overview", "changed", "month 2026-10-01 \"m10\"", "stacks"), requests)
        assertEquals(listOf("a", "e", "c", "raw"), assetIds())
    }

    @Test fun `a changed dng joins the dng ids and one that is no longer a dng leaves`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        changed = listOf(
            searchItem("c", "IMG_3.dng", "2026-09", "image/dng"),
            searchItem("raw", "IMG_2.jpg", "2026-09", "image/jpeg"),
        )

        repository.refresh(emptySet())

        assertEquals(setOf("c"), repository.timeline.value!!.dngIds)
    }

    @Test fun `a month gone from the overview is dropped`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        overviewEtag = "\"o2\""
        months.remove("2026-09-01")

        repository.refresh(emptySet())

        assertEquals(listOf("a", "b"), assetIds())
        assertEquals(false, File(storeDir, "month-2026-09-01.json").exists())
    }

    @Test fun `a refresh failing midway keeps everything stored`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        val files = storedFiles()
        val before = repository.timeline.value
        overviewEtag = "\"o2\""
        serve("2026-10-01", "\"m10b\"", "a", "b", "d")
        failingMonth = "2026-10-01"

        repository.refresh(setOf("IMG_9.jpg"))

        assertEquals(files.keys, storedFiles().keys)
        files.forEach { (name, bytes) -> assertArrayEquals(name, bytes, storedFiles().getValue(name)) }
        assertEquals(before, repository.timeline.value)

        failingMonth = null
        changedSinceAfter.clear()
        repository.refresh(emptySet())
        assertEquals(listOf("2026-10-29T09:59:00Z"), changedSinceAfter)
    }

    @Test fun `a month key that is not a date is refused`() = runBlocking {
        serve("../escape", "\"x\"", "a")

        repository.refresh(emptySet())

        assertNull(repository.timeline.value)
        assertEquals(listOf("overview"), requests)
        assertEquals(emptyList<String>(), tmp.root.walk().filter { it.isFile }.map { it.name }.toList())
    }

    @Test fun `clear waits for a running refresh and leaves nothing`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        overviewEtag = "\"o2\""
        serve("2026-10-01", "\"m10b\"", "a", "b", "d")
        holdMonths = true

        val refreshing = launch(Dispatchers.IO) { repository.refresh(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })
        val clearing = launch(Dispatchers.IO) { repository.clear() }
        delay(300)
        assertTrue("clear returned while the refresh still ran", clearing.isActive)

        releaseMonth.countDown()
        withTimeout(10_000) {
            clearing.join()
            refreshing.join()
        }

        assertEquals(emptyMap<String, ByteArray>(), storedFiles())
        assertNull(repository.timeline.value)
    }

    @Test fun `a refresh asked for while clear runs is refused and writes nothing`() = runBlocking {
        twoMonths()
        holdMonths = true
        val refreshing = launch(Dispatchers.IO) { repository.refresh(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })
        val clearing = launch(Dispatchers.IO) { repository.clear() }
        delay(300)

        withTimeout(5_000) { repository.refresh(emptySet()) }

        releaseMonth.countDown()
        withTimeout(10_000) {
            clearing.join()
            refreshing.join()
        }
        assertEquals(1, requests.count { it == "overview" })
        assertEquals(emptyMap<String, ByteArray>(), storedFiles())
        assertNull(repository.timeline.value)
    }

    @Test fun `a month that could not be stored is fetched again by the next refresh`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        overviewEtag = "\"o2\""
        serve("2026-10-01", "\"m10b\"", "a", "b", "d")
        storeDir.setWritable(false)
        try {
            repository.refresh(emptySet())
            // Shown even though it could not be stored.
            assertEquals(listOf("a", "b", "d", "c", "raw"), assetIds())
        } finally {
            storeDir.setWritable(true)
        }

        repository.refresh(emptySet())

        val reread = newRepository()
        reread.load()
        assertEquals(listOf("a", "b", "d", "c", "raw"), reread.timeline.value!!.assets.map { it.id })
    }

    @Test fun `without a connection refresh does nothing`() = runBlocking {
        twoMonths()
        connection = null

        repository.refresh(setOf("IMG_1.jpg"))

        assertEquals(emptyList<String>(), requests)
        assertNull(repository.timeline.value)
    }

    @Test fun `a refresh that started for another server stores nothing, and the new server is refreshed`() = runBlocking {
        twoMonths()
        holdMonths = true
        val refreshing = launch(Dispatchers.IO) { repository.refresh(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })
        switchToOtherServer()
        releaseMonth.countDown()
        withTimeout(10_000) { refreshing.join() }

        assertEquals(listOf("overview -"), otherRequests)
        assertEquals(listOf("other-1"), assetIds())
        assertEquals(setOf("state.json", "month-2026-08-01.json"), storedFiles().keys)
        val reread = newRepository()
        reread.load()
        assertEquals(listOf("other-1"), reread.timeline.value!!.assets.map { it.id })
    }

    @Test fun `another server's stored timeline is neither shown nor refreshed from`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        switchToOtherServer()

        val reread = newRepository()
        reread.load()
        assertNull(reread.timeline.value)

        // The repository that stored it does not ask the new server for changes since the old one's state either.
        repository.refresh(emptySet())
        assertEquals(listOf("overview -"), otherRequests)
        assertEquals(listOf("other-1"), assetIds())
        assertEquals(setOf("state.json", "month-2026-08-01.json"), storedFiles().keys)
    }

    @Test fun `another refresh while one runs returns at once`() = runBlocking {
        twoMonths()
        holdMonths = true
        val first = launch(Dispatchers.IO) { repository.refresh(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })

        withTimeout(5_000) { repository.refresh(emptySet()) }

        assertEquals(1, requests.count { it == "overview" })
        releaseMonth.countDown()
        withTimeout(10_000) { first.join() }
        assertEquals(listOf("a", "b", "c", "raw"), assetIds())
    }

    @Test fun `refreshed waits for a running refresh and then asks again`() = runBlocking {
        twoMonths()
        holdMonths = true
        val first = launch(Dispatchers.IO) { repository.refresh(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })

        val refreshed = async(Dispatchers.IO) { repository.refreshed(emptySet()) }
        delay(300)
        assertTrue("refreshed returned while another refresh still ran", refreshed.isActive)
        assertEquals(1, requests.count { it == "overview" })

        releaseMonth.countDown()
        assertTrue(withTimeout(10_000) { refreshed.await() })
        withTimeout(10_000) { first.join() }
        assertEquals(2, requests.count { it == "overview" })
    }

    @Test fun `refreshed is false when the server cannot be reached`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        val files = storedFiles()
        val before = repository.timeline.value
        server.shutdown()

        assertFalse(repository.refreshed(emptySet()))

        assertEquals(files.keys, storedFiles().keys)
        files.forEach { (name, bytes) -> assertArrayEquals(name, bytes, storedFiles().getValue(name)) }
        assertEquals(before, repository.timeline.value)
        assertTrue(ShadowLog.getLogsForTag("TimelineRepository").any { it.msg.startsWith("Refresh failed, keeping stored data") })
    }

    @Test fun `refreshed without a server is true and asks nothing`() = runBlocking {
        twoMonths()
        connection = null

        assertTrue(repository.refreshed(setOf("IMG_1.jpg")))

        assertEquals(emptyList<String>(), requests)
        assertNull(repository.timeline.value)
    }

    @Test fun `refreshed is false when clear cancels it or runs`() = runBlocking {
        twoMonths()
        holdMonths = true
        val refreshed = async(Dispatchers.IO) { repository.refreshed(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })
        val clearing = launch(Dispatchers.IO) { repository.clear() }
        delay(300)

        // Asked while clear runs, it does not wait for the store to be gone.
        assertFalse(withTimeout(5_000) { repository.refreshed(emptySet()) })

        releaseMonth.countDown()
        assertFalse(withTimeout(10_000) { refreshed.await() })
        withTimeout(10_000) { clearing.join() }
        assertEquals(1, requests.count { it == "overview" })
        assertEquals(emptyMap<String, ByteArray>(), storedFiles())
        assertNull(repository.timeline.value)
    }

    @Test fun `refreshed is false when the server is switched meanwhile`() = runBlocking {
        twoMonths()
        holdMonths = true
        val refreshed = async(Dispatchers.IO) { repository.refreshed(emptySet()) }
        assertTrue(withContext(Dispatchers.IO) { monthEntered.await(10, TimeUnit.SECONDS) })
        switchToOtherServer()
        releaseMonth.countDown()

        assertFalse(withTimeout(10_000) { refreshed.await() })
        assertNull(repository.timeline.value)
        assertEquals(emptyMap<String, ByteArray>(), storedFiles())
    }

    @Test fun `new phone names are looked up once`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        named += searchItem("b", "IMG_7.jpg")
        repository.refresh(setOf("IMG_1.jpg"))
        repository.refresh(setOf("IMG_1.jpg", "IMG_7.jpg"))
        repository.refresh(setOf("IMG_1.jpg", "IMG_7.jpg"))

        assertEquals(listOf(listOf("IMG_1.jpg"), listOf("IMG_7.jpg")), namesAsked)
        assertEquals(setOf("a", "b"), repository.timeline.value!!.hits.map { it.details.id }.toSet())
    }

    @Test fun `a changed phone file is looked up again and replaces its hit`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg"))
        named.clear()
        named += searchItem("a2", "IMG_1.jpg")
        changed = listOf(searchItem("a2", "IMG_1.jpg"))

        repository.refresh(setOf("IMG_1.jpg"))

        assertEquals(listOf(listOf("IMG_1.jpg"), listOf("IMG_1.jpg")), namesAsked)
        assertEquals(listOf("a2"), repository.timeline.value!!.hits.map { it.details.id })
    }

    @Test fun `a change hit replaces the stored hit with its id`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg", "IMG_9.jpg"))
        // Renamed on the server to another phone file's name, which the name search does not find yet.
        changed = listOf(searchItem("a", "IMG_9.jpg"))

        repository.refresh(setOf("IMG_1.jpg", "IMG_9.jpg"))

        assertEquals(listOf("IMG_9.jpg"), repository.timeline.value!!.hits.map { it.details.originalFileName })
    }

    @Test fun `a hit renamed to no phone file's name is dropped`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg"))
        changed = listOf(searchItem("a", "renamed.jpg"))

        repository.refresh(setOf("IMG_1.jpg"))

        assertEquals(emptyList<String>(), repository.timeline.value!!.hits.map { it.details.id })
    }

    @Test fun `an asset deleted for good drops its hit and its name is looked up again`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        repository.refresh(setOf("IMG_1.jpg"))
        // Deleted without the trash: the month shrinks, and no change search finds it. Its stack, of two,
        // goes with it, as Immich deletes a stack whose primary is deleted when one asset would be left.
        overviewEtag = "\"o2\""
        serve("2026-10-01", "\"m10b\"", "b")
        stacks = "[]"
        named.clear()

        repository.refresh(setOf("IMG_1.jpg"))

        assertEquals(emptyList<String>(), repository.timeline.value!!.hits.map { it.details.id })
        assertEquals(listOf(listOf("IMG_1.jpg"), listOf("IMG_1.jpg")), namesAsked)
    }

    @Test fun `an archived twin deleted for good is looked up again and its hit dropped`() = runBlocking {
        twoMonths()
        // Archived: the name search finds it, the timeline does not hold it.
        named += searchItem("archived", "IMG_5.jpg")
        repository.refresh(setOf("IMG_5.jpg"))
        assertEquals(listOf("archived"), repository.timeline.value!!.hits.map { it.details.id })
        // Deleted without the trash: nothing on the server changes that a refresh would see otherwise.
        named.clear()

        repository.refresh(setOf("IMG_5.jpg"))

        assertEquals(listOf(listOf("IMG_5.jpg"), listOf("IMG_5.jpg")), namesAsked)
        assertEquals(emptyList<String>(), repository.timeline.value!!.hits.map { it.details.id })
    }

    @Test fun `an archived twin that still exists is looked up again and kept`() = runBlocking {
        twoMonths()
        named += searchItem("archived", "IMG_5.jpg")
        repository.refresh(setOf("IMG_5.jpg"))

        repository.refresh(setOf("IMG_5.jpg"))

        assertEquals(listOf(listOf("IMG_5.jpg"), listOf("IMG_5.jpg")), namesAsked)
        assertEquals(listOf("archived"), repository.timeline.value!!.hits.map { it.details.id })
    }

    @Test fun `a hidden stack member's hit is kept without another lookup`() = runBlocking {
        twoMonths()
        named += searchItem("hidden", "IMG_3.jpg")
        repository.refresh(setOf("IMG_3.jpg"))

        repository.refresh(setOf("IMG_3.jpg"))

        assertEquals(listOf(listOf("IMG_3.jpg")), namesAsked)
        assertEquals(listOf("hidden"), repository.timeline.value!!.hits.map { it.details.id })
    }

    @Test fun `names and hits of files gone from the phone are forgotten`() = runBlocking {
        twoMonths()
        named += searchItem("a", "IMG_1.jpg")
        named += searchItem("x", "IMG_7.jpg")
        repository.refresh(setOf("IMG_1.jpg", "IMG_7.jpg"))

        repository.refresh(setOf("IMG_1.jpg"))
        assertEquals(listOf("a"), repository.timeline.value!!.hits.map { it.details.id })

        // Back on the phone, it is looked up again.
        repository.refresh(setOf("IMG_1.jpg", "IMG_7.jpg"))
        assertEquals(listOf(listOf("IMG_1.jpg", "IMG_7.jpg"), listOf("IMG_7.jpg")), namesAsked)
        assertEquals(setOf("a", "x"), repository.timeline.value!!.hits.map { it.details.id }.toSet())
    }

    @Test fun `a stored month missing its file counts as nothing stored`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        File(storeDir, "month-2026-09-01.json").delete()

        val reread = newRepository()
        reread.load()

        assertNull(reread.timeline.value)
    }

    /** Rewrites every stored month the way a store from before photo facts holds it: assets without `facts`. */
    private fun storeWithoutFacts() {
        storeDir.listFiles { file -> file.name.startsWith("month-") }!!.forEach { file ->
            val month = JSONObject(file.readText())
            val assets = month.getJSONArray("assets")
            for (i in 0 until assets.length()) assets.getJSONObject(i).remove("facts")
            file.writeText(month.toString())
        }
    }

    @Test fun `a stored timeline from before photo facts is loaded fresh`() = runBlocking {
        twoMonths()
        repository.refresh(emptySet())
        storeWithoutFacts()

        val reread = newRepository()
        reread.load()
        assertNull(reread.timeline.value)

        requests.clear()
        reread.refresh(emptySet())
        assertEquals(
            listOf("overview", "dngs", "month 2026-10-01 -", "month 2026-09-01 -", "stacks"),
            requests,
        )
        assertEquals(listOf("a", "b", "c", "raw"), reread.timeline.value!!.assets.map { it.id })
    }

    @Test fun `a stored timeline with the facts key is kept, also where it is null`() = runBlocking {
        // The buckets carry no fact columns, so every asset is stored with `"facts": null`.
        twoMonths()
        repository.refresh(emptySet())
        val stored = JSONObject(File(storeDir, "month-2026-10-01.json").readText()).getJSONArray("assets").getJSONObject(0)
        assertTrue(stored.has("facts") && stored.isNull("facts"))

        val reread = newRepository()
        reread.load()
        assertEquals(repository.timeline.value, reread.timeline.value)

        requests.clear()
        reread.refresh(emptySet())
        assertEquals(listOf("overview", "changed", "stacks"), requests)
    }
}

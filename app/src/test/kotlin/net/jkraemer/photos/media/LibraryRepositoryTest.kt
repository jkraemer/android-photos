package net.jkraemer.photos.media

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.jkraemer.photos.FakeMediaRepository
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.inTimelineOrder
import net.jkraemer.photos.immich.FakeLocalFiles
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.immich.LocalFiles
import net.jkraemer.photos.immich.TimelineRepository
import net.jkraemer.photos.item
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var timelines: TimelineRepository

    private val t1 = Instant.parse("2026-10-15T13:14:22Z")
    private val t2 = Instant.parse("2026-10-16T08:00:00Z")
    private val t3 = Instant.parse("2026-10-17T09:30:00Z")
    private val shot = item(1, t1)
    private val unsynced = item(2, t3)
    private val cameraRoll = FakeMediaRepository(listOf(shot, unsynced))
    private val phoneFiles = FakeLocalFiles(
        listOf(
            LocalFile(1, "PXL_1.jpg", 10, t1, inCameraRoll = true),
            LocalFile(2, "PXL_2.jpg", 20, t3, inCameraRoll = true),
        ),
    )
    private val offsetsAsked = mutableListOf<Long>()
    private val pixelOffset = ZoneOffset.ofHours(8)
    private val zone = MutableStateFlow<ZoneId>(ZoneOffset.UTC)

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        val connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        timelines = TimelineRepository(ImmichClient(OkHttpClient(), { connection }), File(tmp.root, "timeline"), { connection.serverUrl })
    }

    @After fun stop() {
        runCatching { server.shutdown() }
    }

    /** Whether the phone's PXL_1.jpg is on the server yet; tests that back it up later start without it. */
    @Volatile private var photo1BackedUp = true

    /**
     * The server holds "a", the phone's PXL_1.jpg, once [photo1BackedUp], and "b", a photo only it has.
     * Its change search finds "a" too, as it would right after the upload.
     */
    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.path!!
        val date = "Thu, 29 Oct 2026 10:00:00 GMT"
        val ids = if (photo1BackedUp) listOf("a", "b") else listOf("b")
        val createdAt = mapOf("a" to "2026-10-15T13:14:22", "b" to "2026-10-16T08:00:00")
        return when {
            path.startsWith("/api/timeline/buckets?") -> MockResponse().setHeader("Date", date).setHeader("ETag", "\"o1\"")
                .setBody(JSONArray().put(JSONObject().put("timeBucket", "2026-10-01").put("count", ids.size)).toString())
            path.startsWith("/api/timeline/bucket?") -> MockResponse().setHeader("Date", date).setHeader("ETag", "\"m10\"")
                .setBody(
                    JSONObject()
                        .put("id", JSONArray(ids))
                        .put("fileCreatedAt", JSONArray(ids.map(createdAt::getValue)))
                        .put("isImage", JSONArray(ids.map { true }))
                        .put("duration", JSONArray(ids.map { JSONObject.NULL }))
                        .toString(),
                )
            path == "/api/stacks" -> MockResponse().setBody("[]")
            path == "/api/search/metadata" -> {
                val filter = JSONObject(request.body.readUtf8()).getJSONObject("filter")
                val asksForPhoto1 = filter.optJSONObject("originalFileName")?.optJSONArray("in")?.toString()?.contains("PXL_1.jpg") == true
                val items = if (photo1BackedUp && (asksForPhoto1 || filter.has("updatedAt"))) {
                    """{"id":"a","originalFileName":"PXL_1.jpg","originalMimeType":"image/jpeg","fileCreatedAt":"2026-10-15T13:14:22Z",
                       "localDateTime":"2026-10-15T14:14:22Z","updatedAt":"2026-10-28T10:03:57.626Z","isTrashed":false,
                       "visibility":"timeline","exifInfo":{"fileSizeInByte":10}}"""
                } else {
                    ""
                }
                MockResponse().setBody("""{"assets":{"items":[$items],"nextCursor":null}}""")
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun library(local: LocalFiles = phoneFiles, offsetOf: (Long) -> ZoneOffset? = { pixelOffset }) = LibraryRepository(
        cameraRoll = cameraRoll,
        server = timelines,
        local = local,
        offsets = { id, _ ->
            synchronized(offsetsAsked) { offsetsAsked += id }
            offsetOf(id)
        },
        zone = zone,
    )

    private suspend fun CountDownLatch.awaitBriefly() =
        assertTrue(withContext(Dispatchers.IO) { await(5, TimeUnit.SECONDS) })

    /** What [watching] was shown last, with the zone it is ordered in. */
    private val shownTimeline = MutableStateFlow<Timeline?>(null)

    /** Collects [library]'s timeline while [block] runs; [block] waits on the items it has shown last. */
    private fun watching(library: LibraryRepository, block: suspend (Flow<List<MediaItem>?>) -> Unit) = runBlocking {
        val collecting = launch {
            library.timeline().collect {
                // Whatever is shown, its labels' zone is the one it is ordered in.
                assertEquals(it.items.inTimelineOrder(it.zone), it.items)
                shownTimeline.value = it
            }
        }
        try {
            withTimeout(5_000) { block(shownTimeline.map { it?.items }) }
        } finally {
            collecting.cancel()
        }
    }

    @Test fun `before the first load the library is the camera roll as is`() {
        // Phone files that never arrive: the camera roll must not wait for them.
        val silent = object : LocalFiles {
            override suspend fun named(names: Collection<String>): List<LocalFile> = awaitCancellation()
            override suspend fun all(): List<LocalFile> = awaitCancellation()
            override fun changes() = flowOf(Unit)
        }
        watching(library(silent)) { shown ->
            val items = shown.first { it != null }!!
            assertEquals(listOf(shot, unsynced), items)
            assertEquals(listOf(null, null), items.map { it.presence })
        }
    }

    @Test fun `after a refresh server photos join and twins show once`() {
        val library = library()
        watching(library) { shown ->
            library.refresh()
            val items = shown.first { it.orEmpty().size == 3 }!!
            assertEquals(listOf(MediaId.Local(1), MediaId.Remote("b"), MediaId.Local(2)), items.map { it.id })
            assertEquals(
                listOf(Presence.PHONE_AND_SERVER, Presence.SERVER_ONLY, Presence.PHONE_ONLY),
                items.map { it.presence },
            )
            // Only the photo the server does not know is read for its offset.
            assertEquals(pixelOffset, items.last().utcOffset)
            assertEquals(setOf(2L), synchronized(offsetsAsked) { offsetsAsked.toSet() })
        }
    }

    @Test fun `a new camera-roll photo shows at once, before any refresh`() {
        watching(library()) { shown ->
            shown.first { it != null }
            val video = item(3, t3.plusSeconds(60), MediaKind.VIDEO)
            cameraRoll.set(listOf(shot, unsynced, video))
            assertEquals(listOf(shot, unsynced, video), shown.first { it.orEmpty().size == 3 })
        }
    }

    @Test fun `the phone's files are not read while there is no server timeline`() {
        watching(library()) { shown ->
            shown.first { it != null }
            phoneFiles.changed.emit(Unit)
            cameraRoll.set(listOf(shot))
            shown.first { it == listOf(shot) }
            assertEquals(0, phoneFiles.listed)
        }
    }

    @Test fun `a new camera-roll photo does not wait for a slow offset read`() {
        val later = item(4, t3.plusSeconds(10))
        phoneFiles.files += LocalFile(4, "PXL_4.jpg", 40, later.takenAt, inCameraRoll = true)
        cameraRoll.set(listOf(shot, unsynced, later))
        val reading = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Photo 2's file hangs until released, as a slow one would.
        val library = library { id ->
            if (id == 2L) {
                reading.countDown()
                try {
                    release.await(5, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                    throw e
                }
            }
            pixelOffset
        }
        watching(library) { shown ->
            library.refresh()
            reading.awaitBriefly()

            val video = item(5, t3.plusSeconds(60), MediaKind.VIDEO)
            cameraRoll.set(listOf(shot, unsynced, later, video))
            interrupted.awaitBriefly()
            // The cancelled pass stops at the slow file: photo 4 is not read for it.
            assertEquals(listOf(2L), synchronized(offsetsAsked) { offsetsAsked.toList() })

            release.countDown()
            val items = shown.first { it.orEmpty().any { item -> item.id == video.id } }!!
            assertEquals(MediaId.Remote("b"), items[1].id)
            assertEquals(listOf(2L, 2L, 4L, 5L), synchronized(offsetsAsked) { offsetsAsked.toList() })
        }
    }

    @Test fun `a new zone re-sorts the camera roll with no new data`() {
        // 10:00 on its own clock; the other, without an offset, is 12:00 in UTC and 07:00 in New York.
        val withOffset = item(1, Instant.parse("2026-10-20T10:00:00Z")).copy(utcOffset = ZoneOffset.UTC)
        val withoutOffset = item(2, Instant.parse("2026-10-20T12:00:00Z"))
        cameraRoll.set(listOf(withOffset, withoutOffset))
        watching(library()) { shown ->
            shown.first { it == listOf(withOffset, withoutOffset) }
            zone.value = ZoneId.of("America/New_York")
            shown.first { it == listOf(withoutOffset, withOffset) }
            assertEquals(ZoneId.of("America/New_York"), shownTimeline.value!!.zone)
        }
    }

    @Test fun `a new zone re-sorts the merged library with no new data`() {
        // Photo 2 is read as 21:30 on 16 Oct on its own clock; "b", without an offset, is 08:00 in UTC
        // and 22:00 in Kiribati.
        val library = library(offsetOf = { ZoneOffset.ofHours(-12) })
        watching(library) { shown ->
            library.refresh()
            val merged = shown.first { it.orEmpty().size == 3 }!!
            assertEquals(listOf(MediaId.Local(1), MediaId.Remote("b"), MediaId.Local(2)), merged.map { it.id })
            zone.value = ZoneId.of("Pacific/Kiritimati")
            shown.first { it.orEmpty().map { item -> item.id } == listOf(MediaId.Local(1), MediaId.Local(2), MediaId.Remote("b")) }
        }
    }

    @Test fun `the zone shown changes only with the list ordered in it`() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hold = AtomicBoolean(false)
        // Photo 2's offset read hangs once [hold] is set, as a slow file's would.
        val library = library { id ->
            if (id == 2L && hold.get()) {
                reading.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            ZoneOffset.ofHours(-12)
        }
        watching(library) { shown ->
            library.refresh()
            shown.first { it.orEmpty().size == 3 }
            val utc = shownTimeline.value!!
            hold.set(true)
            zone.value = ZoneId.of("Pacific/Kiritimati")
            reading.awaitBriefly()

            // The new zone is not shown before the list ordered in it.
            assertEquals(utc, shownTimeline.value)

            release.countDown()
            val kiritimati = shownTimeline.first { it!!.zone == ZoneId.of("Pacific/Kiritimati") }!!
            assertEquals(listOf(MediaId.Local(1), MediaId.Local(2), MediaId.Remote("b")), kiritimati.items.map { it.id })
        }
    }

    @Test fun `a fresh timeline shows a photo backed up since the last refresh as a twin`() = runBlocking {
        photo1BackedUp = false
        val library = library()
        library.refresh()
        assertEquals(emptyList<String>(), timelines.timeline.value!!.hits.map { it.details.id })
        photo1BackedUp = true

        val photo = library.freshTimeline()!!.items.single { it.id == MediaId.Local(1) }

        assertEquals(Presence.PHONE_AND_SERVER, photo.presence)
        assertEquals("a", photo.twinAssetId)
    }

    @Test fun `a fresh timeline is null when the refresh fails`() = runBlocking {
        server.shutdown()

        assertNull(library().freshTimeline())
    }
}

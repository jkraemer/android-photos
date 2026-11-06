package net.jkraemer.photos.ui.months

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import coil3.request.ImageRequest
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.Month
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhotoCheck
import net.jkraemer.photos.core.PhotoFacts
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.MediaThumbnail
import net.jkraemer.photos.remoteItem
import net.jkraemer.photos.useFakeImages
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** As many threads as Dispatchers.Default has: one per core, at least two. */
private val DEFAULT_THREADS = maxOf(2, Runtime.getRuntime().availableProcessors())

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class MonthScreenTest {
    @get:Rule val compose = createComposeRule()
    private val zone = ZoneId.of("Europe/Berlin")
    private val labels = DateLabels(Locale.UK, zone)

    @Before fun images() = useFakeImages()

    /**
     * An event of nine photos a minute apart on each of [days] of [yearMonth], so each earns picks. The
     * photo at noon, a favourite, is the day's [idOf] and the event's first pick; with six days it is
     * the only pick of its event.
     */
    private fun photos(yearMonth: YearMonth, vararg days: Int): List<MediaItem> = days.flatMap { day ->
        (-4..4).map { minute ->
            val photo = item(if (minute == 0) idOf(yearMonth, day) else fillerId(yearMonth, day, minute), at(yearMonth, day).plusSeconds(minute * 60L))
            if (minute == 0) photo.copy(facts = favourite) else photo
        }
    }

    private val favourite = PhotoFacts(ratio = null, city = null, country = null, isFavorite = true, thumbhash = null)

    private fun idOf(yearMonth: YearMonth, day: Int) = yearMonth.year * 10_000L + yearMonth.monthValue * 100L + day

    /** The photo of [day]'s event [minute] minutes from noon. */
    private fun fillerId(yearMonth: YearMonth, day: Int, minute: Int) = idOf(yearMonth, day) + (minute + 5) * 1_000_000_000L

    /** Documents among [day]'s photos, enough of them (the middle one and the first) that fewer than eight are left. */
    private fun documentsOn(yearMonth: YearMonth, day: Int): Map<MediaId, PhotoCheck> =
        listOf(idOf(yearMonth, day), fillerId(yearMonth, day, -4)).associate {
            MediaId.Local(it) to PhotoCheck(isScreenshot = false, isDocument = true)
        }

    private fun at(yearMonth: YearMonth, day: Int): Instant = LocalDateTime.of(yearMonth.atDay(day), LocalTime.NOON).atZone(zone).toInstant()

    /** Two years of months, Nov 2024 to Oct 2026, each with six photos. */
    private val twoYears by lazy {
        (0L until 24L).flatMap { photos(YearMonth.of(2024, 11).plusMonths(it), 2, 6, 10, 14, 18, 22) }
    }

    private val shown = mutableListOf<Pair<Month, List<MediaItem>>>()

    private fun show(
        items: List<MediaItem>,
        checks: () -> Map<MediaId, PhotoCheck> = { emptyMap() },
        initialMonth: YearMonth? = null,
        onOpen: (MediaId) -> Unit = {},
        onPinchIn: (YearMonth) -> Unit = {},
    ) {
        compose.setContent {
            MonthScreen(
                Timeline(items, zone), checks(), labels,
                onShown = { month, picks -> shown += month to picks },
                onOpen = onOpen, onPinchIn = onPinchIn, initialMonth = initialMonth,
            )
        }
    }

    /** Months and picks are worked out off the main thread, which the test clock does not track. */
    private fun awaitTag(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test fun `each month shows its heading, and each tile its day of the month`() {
        val feb = YearMonth.of(2026, 2)
        val mar = YearMonth.of(2026, 3)
        show(photos(feb, 4, 11, 21) + photos(mar, 22, 30))
        awaitTag("tile-${idOf(feb, 4)}")
        compose.onNodeWithText("Feb 2026").assertIsDisplayed()
        compose.onNodeWithText("Mar 2026").assertIsDisplayed()
        compose.onNodeWithTag("day-${idOf(feb, 11)}", useUnmergedTree = true).assertTextEquals("11")
        compose.onNodeWithTag("day-${idOf(mar, 30)}", useUnmergedTree = true).assertTextEquals("30")
    }

    @Test fun `a month of only videos does not appear`() {
        val sep = YearMonth.of(2026, 9)
        val video = item(1, at(sep, 3), MediaKind.VIDEO, durationMs = 5_000)
        show(listOf(video) + photos(YearMonth.of(2026, 10), 1))
        awaitTag("month-2026-10")
        compose.onNodeWithTag("month-2026-09").assertDoesNotExist()
    }

    @Test fun `opens with the newest month at the bottom`() {
        show(twoYears)
        awaitTag("month-2026-10")
        val month = bounds("month-2026-10")
        assertEquals(915f, month.bottom, 1f)
        compose.onNodeWithTag("month-2024-11").assertDoesNotExist()
    }

    @Test fun `opens at the month asked for`() {
        show(twoYears, initialMonth = YearMonth.of(2025, 3))
        awaitTag("month-2025-03")
        compose.onNodeWithTag("month-2025-03").assertIsDisplayed()
        compose.onNodeWithTag("month-2026-10").assertDoesNotExist()
    }

    @Test fun `tapping a tile opens its photo`() {
        var opened: MediaId? = null
        val oct = YearMonth.of(2026, 10)
        show(photos(oct, 1, 5, 9), onOpen = { opened = it })
        awaitTag("tile-${idOf(oct, 5)}")
        compose.onNodeWithTag("tile-${idOf(oct, 5)}").performClick()
        assertEquals(MediaId.Local(idOf(oct, 5)), opened)
    }

    @Test fun `a sideways drag across the tiles opens nothing`() {
        var opened: MediaId? = null
        val oct = YearMonth.of(2026, 10)
        show(photos(oct, 1, 5, 9), onOpen = { opened = it })
        awaitTag("tile-${idOf(oct, 1)}")
        val from = bounds("tile-${idOf(oct, 1)}").center
        val to = bounds("tile-${idOf(oct, 9)}").center
        compose.onNodeWithTag("months").performTouchInput { swipe(from, to, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(null, opened)
    }

    private fun pinch(around: Offset, from: Float, to: Float) =
        compose.onNodeWithTag("months").performTouchInput {
            pinch(
                start0 = around - Offset(from, 0f), end0 = around - Offset(to, 0f),
                start1 = around + Offset(from, 0f), end1 = around + Offset(to, 0f),
                durationMillis = 400,
            )
        }

    @Test fun `spreading the fingers asks for the month under them, and opens nothing`() {
        val pinchedIn = mutableListOf<YearMonth>()
        var opened: MediaId? = null
        show(twoYears, onOpen = { opened = it }, onPinchIn = { pinchedIn += it })
        awaitTag("month-2026-09")
        pinch(bounds("month-2026-09").center, from = 40f, to = 150f)
        compose.waitForIdle()
        assertEquals(listOf(YearMonth.of(2026, 9)), pinchedIn)
        assertEquals(null, opened)
    }

    @Test fun `the month under the fingers is found at the top of the screen too`() {
        val pinchedIn = mutableListOf<YearMonth>()
        show(twoYears, onPinchIn = { pinchedIn += it })
        awaitTag("month-2026-10")
        // The topmost month on screen, cut off by the top edge.
        val top = compose.onAllNodes(hasTestTag("months")).fetchSemanticsNodes().single().boundsInRoot.top
        val topMonth = twoYears.map { YearMonth.from(it.takenAt.atZone(zone)) }.distinct().first { month ->
            compose.onAllNodes(hasTestTag("month-$month")).fetchSemanticsNodes().isNotEmpty() && bounds("month-$month").bottom > top + 20f
        }
        pinch(Offset(206f, top + 10f), from = 40f, to = 150f)
        compose.waitForIdle()
        assertEquals(listOf(topMonth), pinchedIn)
    }

    @Test fun `closing the fingers asks for nothing`() {
        val pinchedIn = mutableListOf<YearMonth>()
        show(twoYears, onPinchIn = { pinchedIn += it })
        awaitTag("month-2026-09")
        pinch(bounds("month-2026-09").center, from = 150f, to = 40f)
        compose.waitForIdle()
        assertEquals(emptyList<YearMonth>(), pinchedIn)
    }

    @Test fun `only months on screen are reported as shown, each once`() {
        show(twoYears)
        awaitTag("month-2026-10")
        compose.waitForIdle()
        val reported = shown.map { it.first.yearMonth }
        assertTrue(YearMonth.of(2026, 10) in reported)
        assertEquals(reported.distinct(), reported)
        // Grey placeholders, shorter than collages, fit a few more months on screen at first.
        assertTrue(reported.all { it >= YearMonth.of(2026, 5) })
        val october = shown.single { it.first.yearMonth == YearMonth.of(2026, 10) }
        assertEquals(6, october.second.size)
    }

    @Test fun `a month is reported again when it comes back on screen`() {
        val oct = YearMonth.of(2026, 10)
        show(twoYears)
        awaitTag("tile-${idOf(oct, 2)}")
        compose.waitForIdle()
        compose.onNodeWithTag("months").performScrollToKey("2025-06")
        awaitTag("tile-${idOf(YearMonth.of(2025, 6), 2)}")
        compose.waitForIdle()
        compose.onNodeWithTag("months").performScrollToKey("2026-10")
        awaitTag("tile-${idOf(oct, 2)}")
        compose.waitForIdle()
        // Its check may have been dropped while it was off screen.
        assertEquals(2, shown.count { it.first.yearMonth == oct })
    }

    @Test fun `a month is reported again when its picks change`() {
        val oct = YearMonth.of(2026, 10)
        var checks by mutableStateOf(emptyMap<MediaId, PhotoCheck>())
        show(photos(oct, 1, 5, 9), checks = { checks })
        awaitTag("tile-${idOf(oct, 5)}")
        compose.waitForIdle()
        checks = documentsOn(oct, 5)
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("tile-${idOf(oct, 5)}")).fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        assertEquals(2, shown.size)
        // The event of the 5th has too few photos left to earn picks; the 1st and the 9th keep theirs.
        assertEquals(4, shown.last().second.size)
        assertTrue(shown.last().second.none { (it.id as MediaId.Local).mediaStoreId % 100 == 5L })
    }

    @Test fun `a month whose picks change keeps the month in view`() {
        var checks by mutableStateOf(emptyMap<MediaId, PhotoCheck>())
        show(twoYears, checks = { checks })
        awaitTag("month-2026-10")
        compose.onNodeWithTag("months").performScrollToKey("2025-06")
        awaitTag("tile-${idOf(YearMonth.of(2025, 6), 2)}")
        compose.waitForIdle()
        val before = bounds("month-2025-06")
        // Four of the six events lose their picks: six picks in two rows of thirds become four, in two
        // taller rows of halves. The month below it, off screen, changes too.
        val dropped = listOf(6, 10, 14, 18)
        checks = dropped.flatMap { documentsOn(YearMonth.of(2025, 6), it).toList() + documentsOn(YearMonth.of(2025, 7), it).toList() }.toMap()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("tile-${idOf(YearMonth.of(2025, 6), 6)}")).fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
        val after = bounds("month-2025-06")
        assertTrue(after.height > before.height)
        assertEquals(before.bottom, after.bottom, 0.5f)
        compose.onNodeWithTag("heading-2025-06").assertIsDisplayed()
    }

    @Test fun `a collage gone off screen does not hold on to the checks it was picked with`() {
        val oct = YearMonth.of(2026, 10)
        var checks by mutableStateOf(mapOf<MediaId, PhotoCheck>(MediaId.Remote("first") to PhotoCheck(isScreenshot = false, isDocument = null)))
        val first = WeakReference(checks)
        show(twoYears, checks = { checks })
        awaitTag("tile-${idOf(oct, 2)}")
        compose.waitForIdle()
        compose.onNodeWithTag("months").performScrollToKey("2025-06")
        awaitTag("tile-${idOf(YearMonth.of(2025, 6), 2)}")
        compose.waitForIdle()
        // Each refinement emits a new map; the months on screen are picked anew, October's collage stays cached.
        for (n in 1..3) {
            checks = mapOf(MediaId.Remote("later-$n") to PhotoCheck(isScreenshot = false, isDocument = null))
            compose.waitForIdle()
        }
        repeat(20) {
            if (first.get() == null) return@repeat
            System.gc()
            Thread.sleep(50)
        }
        assertNull(first.get())
    }

    @Test fun `months seen before show their picks at once when the view comes back`() {
        val oct = YearMonth.of(2026, 10)
        val timeline = Timeline(photos(oct, 1, 5, 9), zone)
        var visible by mutableStateOf(true)
        compose.setContent {
            // Held above the view, the way the Library holds it across a change of zoom level.
            val cache = rememberMonthViewCache()
            if (visible) {
                MonthScreen(timeline, emptyMap(), labels, onShown = { _, _ -> }, onOpen = {}, onPinchIn = {}, initialMonth = null, cache = cache)
            }
        }
        awaitTag("tile-${idOf(oct, 5)}")
        visible = false
        compose.waitForIdle()
        // With every thread of Dispatchers.Default busy, nothing can be worked out anew.
        val busy = CountDownLatch(DEFAULT_THREADS)
        val release = CountDownLatch(1)
        val blockers = List(DEFAULT_THREADS) {
            CoroutineScope(Dispatchers.Default).launch { busy.countDown(); release.await() }
        }
        try {
            assertTrue(busy.await(5, TimeUnit.SECONDS))
            visible = true
            compose.waitForIdle()
            compose.onNodeWithTag("tile-${idOf(oct, 5)}").assertExists()
        } finally {
            release.countDown()
            runBlocking { blockers.joinAll() }
        }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun `small tiles of server photos load the small thumbnail, a full-width one the preview`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        val sep = YearMonth.of(2026, 9)
        val oct = YearMonth.of(2026, 10)
        // Six events of nine photos, the favourite "sep-N" in each: one pick each, in thirds.
        val septemberSix = (1..6).flatMap { n ->
            (-4..4).map { minute ->
                val photo = remoteItem(if (minute == 0) "sep-$n" else "sep-$n-$minute", at(sep, n * 4).plusSeconds(minute * 60L))
                if (minute == 0) photo.copy(facts = favourite) else photo
            }
        }
        val octoberOne = remoteItem("oct-1", at(oct, 3))
        val connection = ImmichConnection("https://immich.areca.cx", "secret-key")
        val sources = MediaSources(ImmichClient(OkHttpClient()) { connection })
        compose.setContent {
            CompositionLocalProvider(LocalMediaSources provides sources) {
                MonthScreen(Timeline(septemberSix + octoberOne, zone), emptyMap(), labels, { _, _ -> }, {}, {}, null)
            }
        }
        awaitTag("tile-oct-1")
        compose.waitForIdle()
        val loaded = synchronized(requests) { requests.map { it.data } }
        // At density 3, 412 dp less 16 dp each side is 1140 px: full width needs the preview; thirds of 372 px make do with thumbnails.
        assertTrue("https://immich.areca.cx/api/assets/oct-1/thumbnail?size=preview" in loaded)
        assertTrue("https://immich.areca.cx/api/assets/sep-1/thumbnail?size=thumbnail" in loaded)
    }

    @Test fun `a phone photo's tile loads its MediaStore thumbnail at the tile's width`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        val oct = YearMonth.of(2026, 10)
        show(photos(oct, 1, 5, 9))
        awaitTag("tile-${idOf(oct, 5)}")
        compose.waitForIdle()
        val tile = synchronized(requests) { requests.map { it.data as MediaThumbnail }.first { it.uri.toString().endsWith("/${idOf(oct, 5)}") } }
        // A third of 380 px less two 4 px gaps.
        assertEquals(124, tile.sizePx)
    }
}

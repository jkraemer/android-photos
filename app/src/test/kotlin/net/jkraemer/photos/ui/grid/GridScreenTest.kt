package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertTextEquals
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.item
import net.jkraemer.photos.useFakeImages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class GridScreenTest {
    @get:Rule val compose = createComposeRule()
    private val labels = DateLabels(Locale.UK, ZoneId.of("Europe/Berlin"))
    private val newest = Instant.parse("2026-10-22T12:00:00Z")
    private val bottom = GridAnchor(itemId = null, pinnedToBottom = true)

    /** [count] photos one day apart, ids 1 (oldest) to [count] (taken [newest]). */
    private fun daily(count: Int): List<MediaItem> =
        (1..count).map { item(it.toLong(), newest.minus(Duration.ofDays((count - it).toLong()))) }

    @Before fun images() = useFakeImages()

    private fun show(
        items: List<MediaItem>,
        level: ZoomLevel = ZoomLevel.LARGE,
        anchor: GridAnchor = bottom,
        onOpen: (MediaId) -> Unit = {},
    ) {
        compose.setContent {
            GridScreen(items, level, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = onOpen)
        }
        awaitGrid()
    }

    /** The grid is built off the main thread, which the test clock does not track. */
    private fun awaitGrid() = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag("grid")).fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodes(hasTestTag("empty")).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTag(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun `opens at the newest items`() {
        show(daily(200))
        compose.onNodeWithTag("cell-200").assertIsDisplayed()
        compose.onNodeWithTag("cell-1").assertDoesNotExist()
    }

    @Test fun `floating label shows the newest fully visible day`() {
        show(daily(200))
        compose.onNodeWithTag("floating-date").assertTextEquals("22 Oct 2026")
    }

    @Test fun `MEDIUM floats the month`() {
        show(daily(200), ZoomLevel.MEDIUM)
        compose.onNodeWithTag("floating-date").assertTextEquals("October 2026")
    }

    @Test fun `SMALL shows month headers and no floating label`() {
        show(daily(200), ZoomLevel.SMALL)
        compose.onNodeWithText("Oct 2026").assertIsDisplayed()
        compose.onNodeWithTag("floating-date").assertDoesNotExist()
    }

    @Test fun `SMALL headers show the year in a darker shade than the month`() {
        show(daily(200), ZoomLevel.SMALL)
        val text = compose.onNodeWithText("Oct 2026").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val year = text.spanStyles.single { text.substring(it.start, it.end) == "2026" }
        assertEquals(Color.LightGray, year.item.color)
    }

    @Test fun `SMALL draws the month label over its first photos instead of a row of its own`() {
        show(daily(200), ZoomLevel.SMALL)
        // daily(200) ends on 22 Oct, so id 179 is the first October photo.
        val firstOfOctober = compose.onNodeWithTag("cell-179").fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithText("Oct 2026").fetchSemanticsNode().boundsInRoot
        assertTrue("label at ${label.top}, first photo at ${firstOfOctober.top}", label.top >= firstOfOctober.top)
    }

    @Test fun `SMALL keeps the month pinned at the top after its header row scrolled off`() {
        // 1,000 photos half an hour apart, all in October: far more rows than
        // fit, so at the bottom the month's header row is long out of view.
        val october = (1..1000L).map { item(it, newest.minus(Duration.ofMinutes(30 * (1000 - it)))) }
        show(october, ZoomLevel.SMALL)
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithText("Oct 2026").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("label at ${label.top}, grid at ${grid.top}", label.top - grid.top < 30f)
    }

    @Test fun `TINY shows year headers`() {
        show(daily(400), ZoomLevel.TINY)
        compose.onNodeWithText("2026").assertIsDisplayed()
        compose.onNodeWithText("2025").assertIsDisplayed()
        compose.onNodeWithTag("floating-date").assertDoesNotExist()
    }

    @Test fun `stays at the bottom when a new photo arrives`() {
        var items by mutableStateOf(daily(200))
        compose.setContent { GridScreen(items, ZoomLevel.LARGE, labels, bottom, onAnchorChange = {}, onLevelChange = {}, onOpen = {}) }
        awaitGrid()
        // Ten new photos start rows below the old bottom edge.
        items = items + (201L..210L).map { item(it, newest.plusSeconds(it)) }
        awaitTag("cell-210")
        compose.onNodeWithTag("cell-210").assertIsDisplayed()
    }

    @Test fun `keeps position when scrolled up and a photo arrives`() {
        var items by mutableStateOf(daily(200))
        compose.setContent { GridScreen(items, ZoomLevel.LARGE, labels, bottom, onAnchorChange = {}, onLevelChange = {}, onOpen = {}) }
        awaitGrid()
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        items = items + item(201, newest.plusSeconds(60))
        compose.waitForIdle()
        compose.onNodeWithTag("cell-1").assertIsDisplayed()
        compose.onNodeWithTag("cell-201").assertDoesNotExist()
    }

    @Test fun `opens at the anchored item`() {
        show(daily(200), anchor = GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false))
        compose.onNodeWithTag("cell-100").assertIsDisplayed()
        compose.onNodeWithTag("cell-200").assertDoesNotExist()
    }

    @Test fun `empty timeline shows the empty state`() {
        show(emptyList())
        compose.onNodeWithText("No photos yet").assertIsDisplayed()
        compose.onNodeWithTag("floating-date").assertDoesNotExist()
    }

    @Test fun `video shows its duration at LARGE`() {
        show(daily(10) + item(11, newest.plusSeconds(60), MediaKind.VIDEO, durationMs = 65_000))
        compose.onNodeWithText("1:05").assertIsDisplayed()
    }

    @Test fun `video duration is hidden at SMALL`() {
        show(daily(10) + item(11, newest.plusSeconds(60), MediaKind.VIDEO, durationMs = 65_000), ZoomLevel.SMALL)
        compose.onNodeWithTag("cell-11").assertIsDisplayed()
        compose.onNodeWithText("1:05").assertDoesNotExist()
    }

    @Test fun `tapping a cell opens it`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        compose.onNodeWithTag("cell-20").performClick()
        assertEquals(MediaId.Local(20), opened)
    }

    /** Hosts the grid with its level in state, the way the activity does. */
    private fun showZoomable(items: List<MediaItem>, start: ZoomLevel, anchor: GridAnchor = bottom): () -> ZoomLevel {
        var level by mutableStateOf(start)
        compose.setContent {
            GridScreen(items, level, labels, anchor, onAnchorChange = {}, onLevelChange = { level = it }, onOpen = {})
        }
        awaitGrid()
        return { level }
    }

    private fun pinch(around: Offset, from: Float, to: Float) =
        compose.onNodeWithTag("grid").performTouchInput {
            pinch(
                start0 = around - Offset(from, 0f), end0 = around - Offset(to, 0f),
                start1 = around + Offset(from, 0f), end1 = around + Offset(to, 0f),
                durationMillis = 400,
            )
        }

    private fun centreOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center

    @Test fun `pinching in switches to the month label`() {
        val level = showZoomable(daily(200), ZoomLevel.LARGE)
        pinch(centreOf("grid"), from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level())
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("October 2026")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("floating-date").assertTextEquals("October 2026")
    }

    @Test fun `spreading at LARGE stays LARGE`() {
        val level = showZoomable(daily(200), ZoomLevel.LARGE)
        pinch(centreOf("grid"), from = 40f, to = 180f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.LARGE, level())
    }

    @Test fun `pinch keeps the item under the fingers visible`() {
        // At MEDIUM with item 100 in the top row, item 148 (middle column) sits
        // ten rows down near the bottom edge; after spreading to LARGE it must
        // still be on screen.
        val level = showZoomable(daily(200), ZoomLevel.MEDIUM, GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false))
        val focus = centreOf("cell-148")
        pinch(focus, from = 40f, to = 150f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.LARGE, level())
        awaitTag("cell-148")
        compose.onNodeWithTag("cell-148").assertIsDisplayed()
    }

    @Test fun `pinch at the bottom stays at the bottom`() {
        val level = showZoomable(daily(200), ZoomLevel.MEDIUM)
        pinch(centreOf("grid"), from = 40f, to = 150f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.LARGE, level())
        compose.waitForIdle()
        compose.onNodeWithTag("cell-200").assertIsDisplayed()
    }

    @Test fun `reports its position as the user scrolls`() {
        val reports = mutableListOf<GridAnchor>()
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, bottom, onAnchorChange = { reports += it }, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        compose.waitForIdle()
        assertEquals(GridAnchor(itemId = MediaId.Local(200), pinnedToBottom = true), reports.last())
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        compose.waitForIdle()
        val scrolled = reports.last()
        assertEquals(false, scrolled.pinnedToBottom)
        compose.onNodeWithTag("cell-${scrolled.itemId?.key}").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w892dp-h412dp")
    fun `column change keeps the anchored item`() {
        var width by mutableStateOf(412.dp)
        compose.setContent {
            Box(Modifier.width(width)) {
                GridScreen(daily(200), ZoomLevel.LARGE, labels, GridAnchor(MediaId.Local(100), false), onAnchorChange = {}, onLevelChange = {}, onOpen = {})
            }
        }
        awaitGrid()
        compose.onNodeWithTag("cell-100").assertIsDisplayed()
        width = 892.dp
        compose.waitForIdle()
        compose.onNodeWithTag("cell-100").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w892dp-h412dp")
    fun `column change at the bottom stays at the bottom`() {
        var width by mutableStateOf(412.dp)
        compose.setContent {
            Box(Modifier.width(width)) {
                GridScreen(daily(200), ZoomLevel.LARGE, labels, bottom, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
            }
        }
        awaitGrid()
        width = 892.dp
        compose.waitForIdle()
        compose.onNodeWithTag("cell-200").assertIsDisplayed()
    }

    @Test fun `scrolls to a new anchor that is off screen`() {
        var anchor by mutableStateOf(bottom)
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        anchor = GridAnchor(itemId = MediaId.Local(20), pinnedToBottom = false)
        compose.waitForIdle()
        compose.onNodeWithTag("cell-20").assertIsDisplayed()
    }
}

package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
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
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.size.SizeResolver
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.RevealAt
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.item
import net.jkraemer.photos.media.MediaThumbnail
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
        selected: Set<MediaId>? = null,
        onLongPress: ((MediaId) -> Unit)? = null,
    ) {
        compose.setContent {
            GridScreen(
                items, level, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = onOpen,
                selected = selected, onLongPress = onLongPress,
            )
        }
        awaitGrid()
    }

    /** The grid shows once its model is built, in a coroutine after its first composition. */
    private fun awaitGrid() = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag("grid")).fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodes(hasTestTag("empty")).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTag(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun `a local-only photo shows the cloud-off badge`() {
        val items = daily(3).mapIndexed { i, it ->
            it.copy(presence = if (i == 2) Presence.PHONE_ONLY else Presence.PHONE_AND_SERVER)
        }
        show(items, ZoomLevel.LARGE)
        compose.onNodeWithTag("local-only-3", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("local-only-2", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `a stack shows its count`() {
        show(daily(2).let { it.dropLast(1) + it.last().copy(stackCount = 5) })
        compose.onNodeWithTag("stack-2", useUnmergedTree = true).assertTextEquals("5")
        compose.onNodeWithTag("stack-1", useUnmergedTree = true).assertDoesNotExist()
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

    @Test fun `tapping a cell opens it`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        compose.onNodeWithTag("cell-20").performClick()
        assertEquals(MediaId.Local(20), opened)
    }

    @Test fun `a tap on the grid opens the cell under it`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val cell = centreOf("cell-14") - grid.topLeft
        compose.onNodeWithTag("grid").performTouchInput { click(cell) }
        assertEquals(MediaId.Local(14), opened)
    }

    @Test fun `a sideways drag from one cell to another opens nothing`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        // 13, 14 and 15 share a row; the grid scrolls only vertically, so nothing consumes the drag.
        val from = centreOf("cell-13") - grid.topLeft
        val to = centreOf("cell-15") - grid.topLeft
        compose.onNodeWithTag("grid").performTouchInput { swipe(from, to, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(null, opened)
    }

    @Test fun `a tap that slides onto the neighbouring cell within the slop opens neither`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val left = compose.onNodeWithTag("cell-13").fetchSemanticsNode().boundsInRoot
        val start = Offset(left.right - 1f, left.center.y) - grid.topLeft
        compose.onNodeWithTag("grid").performTouchInput {
            down(start)
            // Across the 2 px gap into cell 14, still within the slop.
            moveBy(Offset(minOf(5f, viewConfiguration.touchSlop - 1f), 0f))
            up()
        }
        assertEquals(null, opened)
    }

    @Test fun `a wobble within the touch slop still opens the cell`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val cell = centreOf("cell-14") - grid.topLeft
        compose.onNodeWithTag("grid").performTouchInput {
            down(cell)
            moveBy(Offset(viewConfiguration.touchSlop / 3, viewConfiguration.touchSlop / 3))
            up()
        }
        assertEquals(MediaId.Local(14), opened)
    }

    @Test fun `a drag past the touch slop that comes back to its cell opens nothing`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val cell = centreOf("cell-14") - grid.topLeft
        compose.onNodeWithTag("grid").performTouchInput {
            down(cell)
            moveBy(Offset(viewConfiguration.touchSlop * 2, 0f))
            moveBy(Offset(-viewConfiguration.touchSlop * 2, 0f))
            up()
        }
        assertEquals(null, opened)
    }

    @Test fun `a cell is an image that accessibility services can open`() {
        var opened: MediaId? = null
        show(daily(20), onOpen = { opened = it })
        compose.onNodeWithTag("cell-20")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(MediaId.Local(20), opened)
    }

    @Test fun `a swipe across the cells opens nothing`() {
        var opened: MediaId? = null
        show(daily(200), onOpen = { opened = it })
        compose.onNodeWithTag("grid").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(null, opened)
    }

    @Test fun `a pinch opens nothing`() {
        var opened: MediaId? = null
        var level by mutableStateOf(ZoomLevel.LARGE)
        compose.setContent {
            GridScreen(daily(200), level, labels, bottom, onAnchorChange = {}, onLevelChange = { level = it }, onOpen = { opened = it })
        }
        awaitGrid()
        pinch(centreOf("grid"), from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level)
        assertEquals(null, opened)
    }

    @Test fun `a long press on a cell reports it and opens nothing`() {
        var opened: MediaId? = null
        val pressed = mutableListOf<MediaId>()
        show(daily(3), onOpen = { opened = it }, onLongPress = { pressed += it })
        val cell = centreOf("cell-3") - topLeftOf("grid")
        compose.onNodeWithTag("grid").performTouchInput { longClick(cell) }
        compose.waitForIdle()
        assertEquals(listOf(MediaId.Local(3)), pressed)
        assertEquals(null, opened)
    }

    @Test fun `without a long-press handler a held press opens the cell`() {
        var opened: MediaId? = null
        show(daily(3), onOpen = { opened = it })
        val cell = centreOf("cell-3") - topLeftOf("grid")
        compose.onNodeWithTag("grid").performTouchInput { longClick(cell) }
        compose.waitForIdle()
        assertEquals(MediaId.Local(3), opened)
    }

    @Test fun `a press that moves past the slop before the timeout is no long press`() {
        val pressed = mutableListOf<MediaId>()
        show(daily(3), onLongPress = { pressed += it })
        val cell = centreOf("cell-3") - topLeftOf("grid")
        compose.onNodeWithTag("grid").performTouchInput {
            down(cell)
            // Sideways, which the grid does not scroll with, so only the slop ends it.
            advanceEventTime(50)
            moveBy(Offset(-20f, 0f))
            advanceEventTime(50)
            moveBy(Offset(-20f, 0f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<MediaId>(), pressed)
    }

    @Test fun `a swipe across the cells reports no long press`() {
        val pressed = mutableListOf<MediaId>()
        show(daily(200), anchor = GridAnchor(MediaId.Local(100), pinnedToBottom = false), onLongPress = { pressed += it })
        // Slower than the long-press timeout, so only the scroll ends it.
        compose.onNodeWithTag("grid").performTouchInput { swipeUp(durationMillis = viewConfiguration.longPressTimeoutMillis * 2) }
        compose.waitForIdle()
        assertEquals(emptyList<MediaId>(), pressed)
    }

    @Test fun `a press on a flinging grid is no long press`() {
        val pressed = mutableListOf<MediaId>()
        show(daily(200), anchor = GridAnchor(MediaId.Local(100), pinnedToBottom = false), onLongPress = { pressed += it })
        compose.onNodeWithTag("grid").performTouchInput {
            swipeUp(durationMillis = 100)
            // Still flinging when the finger comes down: the grid takes the press to stop.
            advanceEventTime(50)
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<MediaId>(), pressed)
    }

    @Test fun `a pinch reports no long press`() {
        val pressed = mutableListOf<MediaId>()
        var level by mutableStateOf(ZoomLevel.LARGE)
        compose.setContent {
            GridScreen(
                daily(200), level, labels, bottom, onAnchorChange = {}, onLevelChange = { level = it }, onOpen = {},
                onLongPress = { pressed += it },
            )
        }
        awaitGrid()
        // Slower than the long-press timeout, so only the second finger and the pinch end it.
        pinch(centreOf("grid"), from = 180f, to = 60f, durationMillis = 1_000)
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level)
        assertEquals(emptyList<MediaId>(), pressed)
    }

    @Test fun `accessibility services can long-press a cell`() {
        val pressed = mutableListOf<MediaId>()
        show(daily(3), onLongPress = { pressed += it })
        compose.onNodeWithTag("cell-3").performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(listOf(MediaId.Local(3)), pressed)
    }

    @Test fun `selected cells show their tick`() {
        show(daily(3), selected = setOf(MediaId.Local(2)))
        compose.onNodeWithTag("selected-2", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("selected-1", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("cell-2").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag("cell-1").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        // The tick sits 4 dp inside the photo's corner, which the selection moves 8 dp into the cell.
        assertEquals(Offset(12f, 12f), topLeftOf("selected-2", useUnmergedTree = true) - topLeftOf("cell-2"))
    }

    @Test fun `a cell asks for its thumbnail at its own size up front`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        show(daily(3))
        compose.waitForIdle()
        val request = synchronized(requests) { requests.last { (it.data as MediaThumbnail).uri.toString().endsWith("/3") } }
        // 412 px less two 2 px gaps, in three columns; MediaStore's thumbnail keeps its 64 px step.
        assertEquals(192, (request.data as MediaThumbnail).sizePx)
        assertEquals(SizeResolver(Size(136, 136)), request.sizeResolver)
    }

    @Test fun `a grid kept composed but out of layout builds its items, and shows them in its first frame`() {
        var shown by mutableStateOf(false)
        var items by mutableStateOf(daily(20))
        compose.setContent {
            // Like the activity's hidden section: composed, but not measured.
            Box(Modifier.layout { measurable, constraints ->
                if (!shown) return@layout layout(0, 0) {}
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }) {
                GridScreen(items, ZoomLevel.LARGE, labels, bottom, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
            }
        }
        compose.waitForIdle()
        // Nothing shows while hidden.
        items = daily(30)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        shown = true
        compose.mainClock.advanceTimeByFrame()
        assertTrue(compose.onAllNodes(hasTestTag("cell-30")).fetchSemanticsNodes().isNotEmpty())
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

    private fun pinch(around: Offset, from: Float, to: Float, durationMillis: Long = 400) =
        compose.onNodeWithTag("grid").performTouchInput {
            pinch(
                start0 = around - Offset(from, 0f), end0 = around - Offset(to, 0f),
                start1 = around + Offset(from, 0f), end1 = around + Offset(to, 0f),
                durationMillis = durationMillis,
            )
        }

    private fun centreOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center

    private fun topLeftOf(tag: String, useUnmergedTree: Boolean = false) =
        compose.onNodeWithTag(tag, useUnmergedTree).fetchSemanticsNode().boundsInRoot.topLeft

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

    @Test fun `closing the fingers at MEDIUM asks for the month view at the photo under them`() {
        val asked = mutableListOf<MediaId>()
        var level by mutableStateOf(ZoomLevel.MEDIUM)
        compose.setContent {
            GridScreen(
                daily(200), level, labels, GridAnchor(MediaId.Local(100), pinnedToBottom = false),
                onAnchorChange = {}, onLevelChange = { level = it }, onOpen = {}, onShowMonths = { asked += it },
            )
        }
        awaitGrid()
        // Item 100 ends the top row; 148 is the middle column ten rows down.
        pinch(centreOf("cell-148"), from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(listOf(MediaId.Local(148)), asked)
        assertEquals(ZoomLevel.MEDIUM, level)
    }

    @Test fun `pinching out at MEDIUM stays MEDIUM`() {
        val level = showZoomable(daily(200), ZoomLevel.MEDIUM)
        pinch(centreOf("grid"), from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level())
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
        anchor = GridAnchor(itemId = MediaId.Local(20), pinnedToBottom = false, revealRequest = 1)
        compose.waitForIdle()
        compose.onNodeWithTag("cell-20").assertIsDisplayed()
    }

    /** How far the centre of the cell tagged [tag] sits from the grid's vertical centre. */
    private fun offCentre(tag: String) = centreOf(tag).y - centreOf("grid").y

    /** A row at LARGE: a 412 px wide grid's 136 px cells and the 2 px gap. */
    private val largeRow = 138f

    @Test fun `a centred reveal puts the item's row at the vertical centre`() {
        var anchor by mutableStateOf(bottom)
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        anchor = GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false, revealRequest = 1, revealAt = RevealAt.CENTRE)
        compose.waitForIdle()
        assertEquals(0f, offCentre("cell-100"), largeRow)
    }

    @Test fun `a grid opening at a centred anchor shows the item at the vertical centre`() {
        show(daily(200), anchor = GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false, revealAt = RevealAt.CENTRE))
        compose.waitForIdle()
        assertEquals(0f, offCentre("cell-100"), largeRow)
    }

    @Test fun `a centred reveal of the first or last item stops at the grid's end`() {
        var anchor by mutableStateOf(GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false))
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        anchor = GridAnchor(itemId = MediaId.Local(1), pinnedToBottom = false, revealRequest = 1, revealAt = RevealAt.CENTRE)
        compose.waitForIdle()
        assertEquals(topOf("grid"), topOf("cell-1"), 1f)
        anchor = GridAnchor(itemId = MediaId.Local(200), pinnedToBottom = false, revealRequest = 2, revealAt = RevealAt.CENTRE)
        compose.waitForIdle()
        assertEquals(bottomOf("grid"), bottomOf("cell-200"), 1f)
    }

    @Test fun `a reveal at the bottom puts the item's row at the bottom edge`() {
        var anchor by mutableStateOf(bottom)
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        anchor = GridAnchor(itemId = MediaId.Local(100), pinnedToBottom = false, revealRequest = 1, revealAt = RevealAt.BOTTOM)
        compose.waitForIdle()
        assertEquals(bottomOf("grid"), bottomOf("cell-100"), 1f)
    }

    @Test fun `a grid opening at a bottom anchor shows the item's row at the bottom edge, its day floating`() {
        // Item 102 ends its row, so it is the newest photo fully on screen.
        show(daily(200), anchor = GridAnchor(itemId = MediaId.Local(102), pinnedToBottom = false, revealAt = RevealAt.BOTTOM))
        compose.waitForIdle()
        assertEquals(bottomOf("grid"), bottomOf("cell-102"), 1f)
        compose.onNodeWithTag("floating-date").assertTextEquals(labels.floating(ZoomLevel.LARGE, daily(200)[101])!!)
    }

    @Test fun `an echo of an earlier report does not move the grid`() {
        val reports = mutableListOf<GridAnchor>()
        var anchor by mutableStateOf(bottom)
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, anchor, onAnchorChange = { reports += it }, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        compose.waitForIdle()
        val atBottom = reports.last()
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        compose.waitForIdle()
        // The caller hands back the report from before the scroll, the way a stored report lags a fling.
        anchor = atBottom
        compose.waitForIdle()
        compose.onNodeWithTag("cell-1").assertIsDisplayed()
        compose.onNodeWithTag("cell-200").assertDoesNotExist()
    }

    @Test fun `a report carries the anchor's reveal request`() {
        val reports = mutableListOf<GridAnchor>()
        compose.setContent {
            GridScreen(daily(200), ZoomLevel.LARGE, labels, bottom.copy(revealRequest = 7), onAnchorChange = { reports += it }, onLevelChange = {}, onOpen = {})
        }
        awaitGrid()
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        compose.waitForIdle()
        assertTrue(reports.isNotEmpty())
        assertTrue(reports.all { it.revealRequest == 7 })
    }

    private val top = GridAnchor(itemId = null, pinnedToBottom = false)

    /** A 300 dp block above the cells, the way the album shows its cover. */
    private val hero: @Composable () -> Unit = { Box(Modifier.fillMaxWidth().height(300.dp).testTag("hero")) }

    private fun topOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    private fun bottomOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }

    @Test fun `header sits above the cells and anchors ignore it`() {
        var anchor by mutableStateOf(top)
        var level by mutableStateOf(ZoomLevel.LARGE)
        val reports = mutableListOf<GridAnchor>()
        compose.setContent {
            GridScreen(
                daily(100), level, labels, anchor,
                onAnchorChange = { reports += it }, onLevelChange = { level = it }, onOpen = {}, header = hero,
            )
        }
        awaitGrid()
        awaitTag("hero")
        compose.waitForIdle()
        assertEquals(topOf("grid"), topOf("hero"), 0.5f)

        // The report names the newest fully visible cell, not its neighbour.
        val gridBottom = bottomOf("grid")
        val newestFullyVisible = (1..100).last { id ->
            compose.onAllNodes(hasTestTag("cell-$id")).fetchSemanticsNodes().isNotEmpty() && bottomOf("cell-$id") <= gridBottom
        }
        assertEquals(MediaId.Local(newestFullyVisible.toLong()), reports.last().itemId)

        // Closing the detail view on item 20 brings it back on screen.
        anchor = GridAnchor(MediaId.Local(20), pinnedToBottom = false, revealRequest = 1)
        compose.waitForIdle()
        compose.onNodeWithTag("cell-20").assertIsDisplayed()

        // Item 25 ends its row at MEDIUM, so its neighbour 26 would land a row lower.
        val focus = centreOf("cell-25")
        compose.onNodeWithTag("grid").performTouchInput {
            pinch(
                start0 = focus - Offset(0f, 150f), end0 = focus - Offset(0f, 40f),
                start1 = focus + Offset(0f, 150f), end1 = focus + Offset(0f, 40f),
                durationMillis = 400,
            )
        }
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level)
        compose.waitForIdle()
        val pinchedTop = topOf("cell-25")
        val pinchedBottom = bottomOf("cell-25")
        assertTrue("cell 25 at $pinchedTop..$pinchedBottom, finger at ${focus.y}", focus.y in pinchedTop..pinchedBottom)
    }

    @Test fun `a short list with a header stays at the top when the list grows`() {
        var items by mutableStateOf(daily(4))
        compose.setContent {
            GridScreen(items, ZoomLevel.LARGE, labels, top, onAnchorChange = {}, onLevelChange = {}, onOpen = {}, header = hero)
        }
        awaitGrid()
        awaitTag("hero")
        // Stored items first, then the server's longer list.
        items = daily(60)
        awaitTag("cell-10")
        compose.waitForIdle()
        compose.onNodeWithTag("hero").assertIsDisplayed()
        assertEquals(topOf("grid"), topOf("hero"), 0.5f)
    }

    @Test fun `a tap on the header opens nothing`() {
        var opened: MediaId? = null
        compose.setContent {
            GridScreen(daily(100), ZoomLevel.LARGE, labels, top, onAnchorChange = {}, onLevelChange = {}, onOpen = { opened = it }, header = hero)
        }
        awaitTag("hero")
        compose.onNodeWithTag("hero").performClick()
        assertEquals(null, opened)
    }

    @Test fun `the floating date waits until the header has scrolled off`() {
        compose.setContent {
            GridScreen(daily(100), ZoomLevel.LARGE, labels, top, onAnchorChange = {}, onLevelChange = {}, onOpen = {}, header = hero)
        }
        awaitTag("cell-1")
        compose.waitForIdle()
        compose.onNodeWithTag("floating-date").assertDoesNotExist()
        compose.onNodeWithTag("grid").performScrollToIndex(60)
        compose.waitForIdle()
        compose.onNodeWithTag("hero").assertDoesNotExist()
        compose.onNodeWithTag("floating-date").assertIsDisplayed()
    }

    @Test fun `the floating date sits below the caller's controls`() {
        compose.setContent {
            GridScreen(
                daily(100), ZoomLevel.LARGE, labels, top, onAnchorChange = {}, onLevelChange = {}, onOpen = {},
                header = hero, controlsHeight = 64.dp,
            )
        }
        awaitTag("cell-1")
        compose.onNodeWithTag("grid").performScrollToIndex(60)
        compose.waitForIdle()
        assertTrue("floating date at ${topOf("floating-date")}", topOf("floating-date") >= 64f)
    }

    @Test fun `a header shows before its items arrive and stays the same one`() {
        var items by mutableStateOf(emptyList<MediaItem>())
        var mounts = 0
        compose.setContent {
            GridScreen(items, ZoomLevel.LARGE, labels, top, onAnchorChange = {}, onLevelChange = {}, onOpen = {}) {
                remember { mounts++ }
                hero()
            }
        }
        awaitTag("hero")
        compose.onNodeWithTag("empty").assertDoesNotExist()
        items = daily(30)
        awaitTag("cell-1")
        compose.onNodeWithTag("hero").assertIsDisplayed()
        assertEquals(1, mounts)
    }
}

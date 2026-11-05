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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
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
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.size.SizeResolver
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GridLine
import net.jkraemer.photos.core.GridRows
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.TimelineGrid
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.item
import net.jkraemer.photos.media.MediaThumbnail
import net.jkraemer.photos.useFakeImages
import net.jkraemer.photos.usePendingImages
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

    @Test fun `a local-only photo shows the cloud-off badge at large and medium only`() {
        val items = daily(3).mapIndexed { i, it ->
            it.copy(presence = if (i == 2) Presence.PHONE_ONLY else Presence.PHONE_AND_SERVER)
        }
        show(items, ZoomLevel.LARGE)
        compose.onNodeWithTag("local-only-3", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("local-only-2", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `the cloud-off badge is left out at small`() {
        show(daily(3).map { it.copy(presence = Presence.PHONE_ONLY) }, ZoomLevel.SMALL)
        compose.onNodeWithTag("local-only-3", useUnmergedTree = true).assertDoesNotExist()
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
        val firstOfOctober = compose.onNodeWithTag("row-179").fetchSemanticsNode().boundsInRoot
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
        compose.onNodeWithTag("row-1").assertIsDisplayed()
        compose.onNodeWithText("1:05").assertDoesNotExist()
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

    /** daily(1000) at SMALL ends with October's 22 photos, in rows starting at ids 979 and 994. */
    private val thousand by lazy { daily(1000) }

    /** At SMALL, the tag of the drawn row holding item [id], and its column there. */
    private fun rowOf(items: List<MediaItem>, id: Long, columns: Int = 15): Pair<String, Int> {
        val rows = GridRows(TimelineGrid(items, ZoomLevel.SMALL, labels.zone), columns)
        val index = items.indexOfFirst { it.id == MediaId.Local(id) }
        val row = rows.lines[rows.lineIndexOf(index)] as GridLine.Row
        return "row-${items[row.firstItemIndex].id.key}" to index - row.firstItemIndex
    }

    /** The centre of [column] in the row tagged [rowTag], 15 columns across, in root coordinates. */
    private fun centreIn(rowTag: String, column: Int): Offset {
        val row = compose.onNodeWithTag(rowTag).fetchSemanticsNode().boundsInRoot
        return Offset(row.left + row.width * (column + 0.5f) / 15, row.top + row.width / 15 / 2)
    }

    private fun centreOf(items: List<MediaItem>, id: Long) = rowOf(items, id).let { (tag, column) -> centreIn(tag, column) }

    /**
     * The layout nodes directly inside the node tagged [tag]. Compose keeps
     * the children list Kotlin-internal; its JVM accessor is public, and a
     * Compose upgrade that renames it fails here instead of passing silently.
     */
    private fun layoutChildren(tag: String): Int {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().layoutInfo
        return (node.javaClass.getMethod("getChildrenInfo").invoke(node) as List<*>).size
    }

    @Test fun `SMALL composes one node per row, not per cell`() {
        show(thousand, ZoomLevel.SMALL)
        awaitTag("row-994")
        compose.onNodeWithTag("row-979").assertExists()
        compose.onNodeWithTag("row-980").assertDoesNotExist()
        val cells = compose.onAllNodes(SemanticsMatcher("tagged as a cell") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("cell-") == true
        }, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(0, cells.size)
        // A drawn row is one layout node, with nothing laid out inside it.
        assertEquals(0, layoutChildren("row-979"))
    }

    @Test fun `a cell at MEDIUM has layout nodes inside, which a drawn row does without`() {
        show(daily(20), ZoomLevel.MEDIUM)
        assertTrue(layoutChildren("cell-20") > 0)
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
        items = daily(30)
        // The entries are built off the main thread, which the test clock does not track; nothing shows while hidden.
        Thread.sleep(300)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        shown = true
        compose.mainClock.advanceTimeByFrame()
        assertTrue(compose.onAllNodes(hasTestTag("cell-30")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun `a level change into drawn rows that is not a pinch keeps the top row's items in view`() {
        var level by mutableStateOf(ZoomLevel.MEDIUM)
        val items = thousand
        compose.setContent {
            GridScreen(items, level, labels, GridAnchor(MediaId.Local(500), pinnedToBottom = false), onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        // 500 ends the top row at MEDIUM, which starts with 496.
        awaitTag("cell-496")
        compose.waitForIdle()
        assertEquals(0f, topOf("cell-496"), 1f)
        level = ZoomLevel.SMALL
        val (tag, _) = rowOf(items, 496)
        awaitTag(tag)
        compose.waitForIdle()
        assertEquals(0f, topOf(tag), 1f)
    }

    @Test fun `a level change out of drawn rows that is not a pinch keeps the top row's items in view`() {
        var level by mutableStateOf(ZoomLevel.SMALL)
        val items = thousand
        compose.setContent {
            GridScreen(items, level, labels, GridAnchor(MediaId.Local(500), pinnedToBottom = false), onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        val (tag, _) = rowOf(items, 500)
        awaitTag(tag)
        compose.waitForIdle()
        assertEquals(0f, topOf(tag), 1f)
        level = ZoomLevel.MEDIUM
        val first = tag.removePrefix("row-")
        awaitTag("cell-$first")
        compose.waitForIdle()
        compose.onNodeWithTag("cell-$first").assertIsDisplayed()
        compose.onNodeWithTag("cell-500").assertIsDisplayed()
    }

    @Test fun `SMALL opens with the newest row at the bottom`() {
        show(thousand, ZoomLevel.SMALL)
        awaitTag("row-994")
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val newestRow = compose.onNodeWithTag("row-994").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(grid.bottom, newestRow.bottom, 1f)
        compose.onNodeWithTag("row-1").assertDoesNotExist()
    }

    @Test fun `SMALL rows keep the cell geometry of a 15-column grid`() {
        show(thousand, ZoomLevel.SMALL)
        awaitTag("row-994")
        // 412 px less 14 one-pixel gaps: cells 27 px (the first eight) and 26 px, rows a pixel apart.
        val full = compose.onNodeWithTag("row-979").fetchSemanticsNode().boundsInRoot
        val partial = compose.onNodeWithTag("row-994").fetchSemanticsNode().boundsInRoot
        assertEquals(412f, full.width)
        assertEquals(27f, full.height)
        assertEquals(full.bottom + 1f, partial.top)
    }

    @Test fun `a tap at SMALL opens the cell under it`() {
        var opened: MediaId? = null
        show(thousand, ZoomLevel.SMALL, onOpen = { opened = it })
        awaitTag("row-994")
        compose.onNodeWithTag("grid").performTouchInput { click(centreIn("row-979", 4)) }
        assertEquals(MediaId.Local(983), opened)
        compose.onNodeWithTag("grid").performTouchInput { click(centreIn("row-994", 6)) }
        assertEquals(MediaId.Local(1000), opened)
    }

    @Test fun `a tap past the end of a partial row opens nothing`() {
        var opened: MediaId? = null
        show(thousand, ZoomLevel.SMALL, onOpen = { opened = it })
        awaitTag("row-994")
        compose.onNodeWithTag("grid").performTouchInput { click(centreIn("row-994", 7)) }
        assertEquals(null, opened)
    }

    @Test fun `a tap on the gap between two drawn cells opens nothing`() {
        var opened: MediaId? = null
        show(thousand, ZoomLevel.SMALL, onOpen = { opened = it })
        awaitTag("row-994")
        val row = compose.onNodeWithTag("row-979").fetchSemanticsNode().boundsInRoot
        // The first cell is 27 px wide; the gap after it is the pixel column at x = 27.
        compose.onNodeWithTag("grid").performTouchInput { click(Offset(row.left + 27.5f, row.center.y)) }
        assertEquals(null, opened)
    }

    @Test fun `spreading SMALL to MEDIUM keeps the cell under the fingers`() {
        val items = thousand
        val level = showZoomable(items, ZoomLevel.SMALL, GridAnchor(MediaId.Local(500), pinnedToBottom = false))
        val (tag, _) = rowOf(items, 650)
        awaitTag(tag)
        // Item 650's row sits well below the top; its eighth cell is near the middle of the screen's width.
        val id = items[items.indexOfFirst { it.id.key == tag.removePrefix("row-") } + 7].id.key.toLong()
        val focus = centreOf(items, id)
        pinch(focus, from = 40f, to = 150f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.MEDIUM, level())
        awaitTag("cell-$id")
        compose.waitForIdle()
        val cell = compose.onNodeWithTag("cell-$id").fetchSemanticsNode().boundsInRoot
        assertTrue("cell $id at ${cell.top}..${cell.bottom}, finger at ${focus.y}", focus.y in cell.top..cell.bottom)
    }

    @Test fun `pinching MEDIUM to SMALL keeps the row of the cell under the fingers in place`() {
        val items = thousand
        val level = showZoomable(items, ZoomLevel.MEDIUM, GridAnchor(MediaId.Local(500), pinnedToBottom = false))
        // 500 ends the top row at MEDIUM; 533 is the middle column seven rows down.
        val cell = compose.onNodeWithTag("cell-533").fetchSemanticsNode().boundsInRoot
        pinch(cell.center, from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.SMALL, level())
        val (tag, _) = rowOf(items, 533)
        awaitTag(tag)
        compose.waitForIdle()
        // The smaller row starts where the cell's row started, as at every level change.
        assertEquals(cell.top, compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun `a reveal request at SMALL scrolls to the item's row`() {
        var anchor by mutableStateOf(bottom)
        compose.setContent {
            GridScreen(thousand, ZoomLevel.SMALL, labels, anchor, onAnchorChange = {}, onLevelChange = {}, onOpen = {})
        }
        awaitTag("row-994")
        val (tag, _) = rowOf(thousand, 20)
        compose.onNodeWithTag(tag).assertDoesNotExist()
        anchor = GridAnchor(itemId = MediaId.Local(20), pinnedToBottom = false, revealRequest = 1)
        compose.waitForIdle()
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun `SMALL reports the newest fully visible item`() {
        val reports = mutableListOf<GridAnchor>()
        compose.setContent {
            GridScreen(thousand, ZoomLevel.SMALL, labels, bottom, onAnchorChange = { reports += it }, onLevelChange = {}, onOpen = {})
        }
        awaitTag("row-994")
        compose.waitForIdle()
        assertEquals(GridAnchor(itemId = MediaId.Local(1000), pinnedToBottom = true), reports.last())
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        compose.waitForIdle()
        val scrolled = reports.last()
        assertEquals(false, scrolled.pinnedToBottom)
        // The newest item of a fully visible row ends that row: the next item starts the row below.
        val id = scrolled.itemId!!.key.toLong()
        val (tag, column) = rowOf(thousand, id)
        val (nextTag, nextColumn) = rowOf(thousand, id + 1)
        assertTrue("$id at $tag/$column, ${id + 1} at $nextTag/$nextColumn", nextTag != tag && nextColumn == 0)
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        assertTrue(compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.bottom <= grid.bottom)
        // Bounds in root are clipped to the grid; the row's own size is not.
        val next = compose.onAllNodes(hasTestTag(nextTag)).fetchSemanticsNodes().singleOrNull()?.let { it.positionInRoot.y + it.size.height }
        assertTrue("next row ends at $next", next == null || next > grid.bottom)
    }

    @Test fun `a row asks for each thumbnail like a cell does`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        show(daily(3), ZoomLevel.SMALL)
        compose.waitForIdle()
        val request = synchronized(requests) { requests.last { (it.data as MediaThumbnail).uri.toString().endsWith("/3") } }
        // 27 px cells keep MediaStore's 64 px step; the narrowest cell is 26 px wide.
        assertEquals(64, (request.data as MediaThumbnail).sizePx)
        assertEquals(SizeResolver(Size(26, 26)), request.sizeResolver)
        // What AsyncImage fills in for a cropped image, which decides whether a memory-cache entry fits.
        assertEquals(Scale.FILL, request.scale)
        assertEquals(Precision.INEXACT, request.precision)
    }

    @Test fun `a row that leaves the screen cancels its requests`() {
        val started = mutableListOf<ImageRequest>()
        val cancelled = mutableListOf<ImageRequest>()
        usePendingImages(started, cancelled)
        show(thousand, ZoomLevel.SMALL)
        awaitTag("row-994")
        val isNewest = { request: ImageRequest -> (request.data as MediaThumbnail).uri.toString().endsWith("/1000") }
        compose.waitUntil(5_000) { synchronized(started) { started.any(isNewest) } }
        assertTrue(synchronized(cancelled) { cancelled.none(isNewest) })
        compose.onNodeWithTag("grid").performScrollToIndex(0)
        compose.waitForIdle()
        assertTrue(synchronized(cancelled) { cancelled.any(isNewest) })
    }

    @Test @Config(qualifiers = "w892dp-h412dp")
    fun `a column change at SMALL keeps the top row's items in view`() {
        // 2,000 photos a quarter of an hour apart, all in October.
        val october = (1..2000L).map { item(it, newest.minus(Duration.ofMinutes(15 * (2000 - it)))) }
        var width by mutableStateOf(412.dp)
        compose.setContent {
            Box(Modifier.width(width)) {
                GridScreen(october, ZoomLevel.SMALL, labels, GridAnchor(MediaId.Local(1000), false), onAnchorChange = {}, onLevelChange = {}, onOpen = {})
            }
        }
        val (narrow, _) = rowOf(october, 1000)
        awaitTag(narrow)
        compose.onNodeWithTag(narrow).assertIsDisplayed()
        width = 892.dp
        val (wide, _) = rowOf(october, 1000, columns = 32)
        awaitTag(wide)
        compose.waitForIdle()
        compose.onNodeWithTag(wide).assertIsDisplayed()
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

    @Test fun `pinching out at SMALL stays SMALL`() {
        val level = showZoomable(daily(200), ZoomLevel.SMALL)
        pinch(centreOf("grid"), from = 180f, to = 60f)
        compose.waitForIdle()
        assertEquals(ZoomLevel.SMALL, level())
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

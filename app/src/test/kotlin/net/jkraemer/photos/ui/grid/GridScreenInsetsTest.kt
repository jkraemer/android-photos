package net.jkraemer.photos.ui.grid

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.size.SizeResolver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.item
import net.jkraemer.photos.media.MediaThumbnail
import net.jkraemer.photos.useFakeImages
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The grid under system bars that inset its content, as a navigation bar at the side does in landscape. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w892dp-h412dp")
class GridScreenInsetsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val newest = Instant.parse("2026-10-22T12:00:00Z")

    @Before fun images() = useFakeImages()

    private val items = (1..60L).map { item(it, newest.minus(Duration.ofDays(60 - it))) }

    /** Shows the grid with a 48 px navigation bar at its left. */
    private fun showUnderLeftNavigationBar(onOpen: (MediaId) -> Unit = {}) {
        compose.setContent {
            GridScreen(
                items, ZoomLevel.LARGE, DateLabels(Locale.UK, ZoneId.of("Europe/Berlin")),
                GridAnchor(itemId = null, pinnedToBottom = true), onAnchorChange = {}, onLevelChange = {}, onOpen = onOpen,
            )
        }
        val root = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                root,
                WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(48, 0, 0, 0)).build(),
            )
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("cell-60")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test fun `with a navigation bar at the left a tap opens the cell under it`() {
        var opened: MediaId? = null
        showUnderLeftNavigationBar(onOpen = { opened = it })
        val grid = compose.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        val cell = compose.onNodeWithTag("cell-58").fetchSemanticsNode().boundsInRoot
        // Just inside the cell's right edge: off by the inset, the tap would land on its right neighbour.
        compose.onNodeWithTag("grid").performTouchInput { click(Offset(cell.right - 4f, cell.center.y) - grid.topLeft) }
        assertEquals(MediaId.Local(58), opened)
    }

    @Test fun `with a navigation bar at the left a cell asks for its thumbnail at its own width`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        showUnderLeftNavigationBar()
        val width = compose.onNodeWithTag("cell-58").fetchSemanticsNode().size.width
        val request = synchronized(requests) { requests.last { (it.data as MediaThumbnail).uri.toString().endsWith("/58") } }
        assertEquals(SizeResolver(Size(width, width)), request.sizeResolver)
    }
}

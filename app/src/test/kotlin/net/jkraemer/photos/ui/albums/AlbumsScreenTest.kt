package net.jkraemer.photos.ui.albums

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.time.Instant
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.useFakeImages
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AlbumsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val at = Instant.parse("2026-10-22T12:00:00Z")
    private val albums = listOf(
        ImmichAlbum("a1", "Baabe 2026", assetCount = 29, newestAt = at, coverAssetId = "c1"),
        ImmichAlbum("a2", "Norway 2026", assetCount = 112, newestAt = at.minusSeconds(86_400), coverAssetId = "c2"),
        // An album without a cover (empty, or its cover was deleted).
        ImmichAlbum("a3", "Vilnius 2026", assetCount = 0, newestAt = null, coverAssetId = null),
    )
    private val events = mutableListOf<String>()

    @Before fun images() = useFakeImages()

    private fun show(albums: List<ImmichAlbum>?) = compose.setContent {
        AlbumsScreen(
            albums,
            coverModel = { album -> album.coverAssetId?.let { "https://immich.example.org/$it" } },
            onOpen = { events += "open $it" },
            onServerSettings = { events += "settings" },
        )
    }

    @Test fun `shows each album as a card, in the given order`() {
        show(albums)
        compose.onNodeWithText("Albums").assertIsDisplayed()
        val cards = compose.onAllNodesWithTag("album-card").fetchSemanticsNodes()
        assertEquals(
            listOf("Baabe 2026", "Norway 2026", "Vilnius 2026"),
            cards.map { node -> node.config[SemanticsProperties.Text].joinToString { it.text } },
        )
    }

    @Test fun `tapping a card opens its album`() {
        show(albums)
        compose.onNodeWithText("Norway 2026").performClick()
        compose.onNodeWithText("Vilnius 2026").performClick()
        assertEquals(listOf("open a2", "open a3"), events)
    }

    @Test fun `the menu opens the server settings`() {
        show(albums)
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Immich server…").performClick()
        assertEquals(listOf("settings"), events)
    }

    @Test fun `no albums yet shows no cards`() {
        show(null)
        compose.onNodeWithText("Albums").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("album-card").fetchSemanticsNodes().size)
    }
}

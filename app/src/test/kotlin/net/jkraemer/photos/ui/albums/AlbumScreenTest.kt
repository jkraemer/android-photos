package net.jkraemer.photos.ui.albums

import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.disk.DiskCache
import coil3.request.ImageRequest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.FakeInfoSource
import net.jkraemer.photos.FakeTextRecognizer
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichConnection
import net.jkraemer.photos.item
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.localUriOf
import net.jkraemer.photos.remoteItem
import net.jkraemer.photos.ui.detail.DetailActions
import net.jkraemer.photos.useFailingImages
import net.jkraemer.photos.useFakeImages
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AlbumScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    private val labels = DateLabels(Locale.UK, ZoneId.of("Europe/Berlin"))
    private val at = Instant.parse("2026-10-22T12:00:00Z")
    private val client = ImmichClient(OkHttpClient()) { ImmichConnection("https://immich.example.org", "secret-key") }
    private val sources = MediaSources(client)

    /** a and b are on the phone too; c is only on the server. */
    private val a = remoteItem("a", at, localTwin = 1)
    private val b = remoteItem("b", at.plusSeconds(3600), localTwin = 2)
    private val c = remoteItem("c", at.plusSeconds(7200))
    private val album = ImmichAlbum("album-1", "Baabe 2026", assetCount = 3, newestAt = c.takenAt, coverAssetId = "a")

    private var backs = 0
    private var trashed = 0
    private var selectionsEnded = 0
    private var selectionsShared = 0
    private val actions = object : DetailActions {
        override fun share(item: MediaItem) {}
        override val trash: ((MediaItem) -> Unit)? = { trashed++ }
        override fun showOnMap(point: GeoPoint) {}
        override fun panelOpened() {}
        override fun showLocation() {}
        override fun openLink(uri: String) {}
    }

    /** Hosts the album the way the activity does, with its open item in state; [selected] is ticked. */
    private fun show(
        items: List<MediaItem>?,
        candidates: List<MediaId>,
        album: ImmichAlbum = this.album,
        shown: Boolean = true,
        selected: Set<MediaId>? = null,
    ) = show({ items }, candidates, album, shown, selected)

    private fun show(
        items: () -> List<MediaItem>?,
        candidates: List<MediaId>,
        album: ImmichAlbum = this.album,
        shown: Boolean = true,
        selected: Set<MediaId>? = null,
    ) {
        compose.setContent {
            var openItemId by remember { mutableStateOf<MediaId?>(null) }
            CompositionLocalProvider(LocalMediaSources provides sources) {
                AlbumScreen(
                    album,
                    items(),
                    ZoomLevel.LARGE,
                    labels,
                    GridAnchor(itemId = null, pinnedToBottom = false),
                    onAnchorChange = {},
                    onLevelChange = {},
                    openItemId = openItemId,
                    onOpen = { openItemId = it },
                    onCloseItem = { openItemId = null },
                    actions = actions,
                    info = FakeInfoSource(),
                    text = FakeTextRecognizer(),
                    locationGranted = true,
                    coverCandidates = candidates,
                    onBack = { backs++ },
                    selected = selected,
                    onLongPress = {},
                    onEndSelection = { selectionsEnded++ },
                    onShareSelection = { selectionsShared++ },
                    shareProgress = null,
                    shown = shown,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test fun `shows the album's name and item count over its cover, then its items`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList())
        compose.onNodeWithText("Baabe 2026").assertIsDisplayed()
        compose.onNodeWithText("3 items").assertIsDisplayed()
        awaitTag("cell-c")
        compose.onNodeWithTag("cell-a").assertIsDisplayed()
    }

    @Test fun `opens on its cover with no floating date over it`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList())
        awaitTag("cell-c")
        compose.onNodeWithTag("floating-date").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test fun `the cover shows before the items arrive and stays as they do`() {
        useFakeImages()
        var items by mutableStateOf<List<MediaItem>?>(null)
        show({ items }, candidates = emptyList())
        awaitTag("cover-a")
        compose.onNodeWithText("Baabe 2026").assertIsDisplayed()
        compose.onNodeWithText("No photos yet").assertDoesNotExist()
        items = listOf(a, b, c)
        awaitTag("cell-c")
        compose.onNodeWithTag("cover-a").assertIsDisplayed()
    }

    @Test fun `an album of one says 1 item`() {
        useFakeImages()
        show(listOf(a), candidates = emptyList(), album = album.copy(assetCount = 1))
        compose.onNodeWithText("1 item").assertIsDisplayed()
    }

    @Test fun `the cover rotates every 2 s`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        show(listOf(a, b, c), candidates = listOf(a.id, b.id))
        awaitTag("cover-a")
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(1_500)
        assertTrue(exists("cover-a"))
        assertFalse(exists("cover-b"))
        // Past 2 s and the 400 ms crossfade, only the new cover is left.
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(exists("cover-b"))
        assertFalse(exists("cover-a"))
        // The cover is the twin's file on the phone, not a download.
        assertTrue(synchronized(requests) { requests.any { it.data == localUriOf(b) } })
    }

    @Test fun `a single candidate stays the cover`() {
        useFakeImages()
        show(null, candidates = listOf(a.id))
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(4_000)
        assertTrue(exists("cover-a"))
    }

    @Test fun `the cover stays while a photo is open`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = listOf(a.id, b.id))
        awaitTag("cell-b")
        compose.onNodeWithTag("cell-b").performClick()
        // The photo is open once the click has been composed; only then is the clock held.
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        // Past one turn and its crossfade; two candidates would come back to a after 4 s.
        compose.mainClock.advanceTimeBy(2_500)
        assertTrue(exists("cover-a"))
        assertFalse(exists("cover-b"))
    }

    @Test fun `an album that is not on the phone starts with the server's preview of its cover`() {
        val requests = mutableListOf<ImageRequest>()
        useFakeImages(requests = requests)
        show(listOf(a, b, c), candidates = emptyList(), album = album.copy(coverAssetId = "c"))
        assertTrue(synchronized(requests) { requests.any { it.data == client.previewUrl("c") } })
    }

    @Test fun `offline, stored items show as grey cells`() {
        useFailingImages()
        show(listOf(a, b, c), candidates = listOf(a.id, b.id))
        awaitTag("cell-c")
        compose.onNodeWithTag("cell-a").assertIsDisplayed()
        compose.onNodeWithTag("cell-b").assertIsDisplayed()
        compose.onNodeWithTag("cell-c").assertIsDisplayed()
        compose.onNodeWithText("Baabe 2026").assertIsDisplayed()
    }

    @Test fun `back returns to the albums`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList())
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
        compose.activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(2, backs)
    }

    @Test fun `hidden, it leaves back to others and keeps its cover`() {
        useFakeImages()
        var passedOn = 0
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.addCallback { passedOn++ } }
        show(listOf(a, b, c), candidates = listOf(a.id, b.id), shown = false)
        awaitTag("cover-a")
        compose.activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(0, backs)
        assertEquals(1, passedOn)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(2_500)
        assertTrue(exists("cover-a"))
        assertFalse(exists("cover-b"))
    }

    @Test fun `an album's selection offers share but no delete`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList(), selected = setOf(b.id))
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithText("Share").performClick()
        assertEquals(1, selectionsShared)
        // The selection's close button takes the back button's place.
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithContentDescription("End selection").performClick()
        assertEquals(1, selectionsEnded)
    }

    @Test fun `back while selecting ends the selection and stays in the album`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList(), selected = setOf(b.id))
        compose.activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(1, selectionsEnded)
        assertEquals(0, backs)
    }

    @Test fun `tapping an item opens it without trash, and back returns to the album`() {
        useFakeImages()
        show(listOf(a, b, c), candidates = emptyList())
        awaitTag("cell-b")
        compose.onNodeWithTag("cell-b").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("timestamp").assertIsDisplayed()
        compose.onNodeWithContentDescription("Share").assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete").assertDoesNotExist()
        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        compose.onNodeWithTag("timestamp").assertDoesNotExist()
        assertEquals(0, backs)
    }

    @OptIn(DelicateCoilApi::class)
    @Test fun `cover candidates are photos on the phone and server photos whose preview is cached`() {
        val cache = DiskCache.Builder().directory(tmp.newFolder("images").toOkioPath()).build()
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(RuntimeEnvironment.getApplication()).diskCache { cache }.build())
        val cached = remoteItem("cached", at.plusSeconds(1))
        // Only the grid's thumbnail is cached: blurry at full width, so no candidate.
        val thumbnailOnly = remoteItem("thumbnail-only", at.plusSeconds(2))
        val localVideo = remoteItem("video", at.plusSeconds(3), MediaKind.VIDEO, durationMs = 5_000, localTwin = 3)
        val phoneOnly = item(4, at.plusSeconds(4))
        for (url in listOf(client.previewUrl("cached"), client.thumbnailUrl("thumbnail-only"))) {
            cache.openEditor(url)!!.apply {
                cache.fileSystem.write(data) { writeUtf8("jpeg") }
                cache.fileSystem.write(metadata) { writeUtf8("meta") }
            }.commit()
        }
        val items = listOf(a, cached, thumbnailOnly, localVideo, phoneOnly, c)
        var candidates: List<MediaId>? = null
        compose.setContent {
            CompositionLocalProvider(LocalMediaSources provides sources) { candidates = rememberCoverCandidates(items) }
        }
        compose.waitUntil(5_000) { candidates?.isNotEmpty() == true }
        assertEquals(listOf(a.id, cached.id, phoneOnly.id), candidates)
    }
}

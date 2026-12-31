package net.jkraemer.photos

import android.Manifest
import android.app.PendingIntent
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * MediaStore with a camera roll of [photos] photos a day apart, MediaStore ids 1 (newest) to [photos],
 * named `PXL_<id>.jpg`; every query gets them all, in the columns it asks for. A trash request is
 * answered with an intent for Android's dialog, and the URIs it names are added to [trashRequests].
 */
abstract class CameraRollProvider(private val photos: Int, private val newestMs: Long = NEWEST_PHOTO_MS) : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "create_trash_request") return null
        val clip = extras!!.getParcelable("clip_data", ClipData::class.java)!!
        trashRequests += (0 until clip.itemCount).map { clip.getItemAt(it).uri }
        val dialog = PendingIntent.getActivity(context, 0, Intent("trash dialog"), PendingIntent.FLAG_IMMUTABLE)
        return Bundle().apply { putParcelable("result", dialog) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
        MatrixCursor(projection!!).apply {
            for (id in 1L..photos) {
                val takenMs = newestMs - (id - 1) * 86_400_000L
                val row = mapOf(
                    FileColumns._ID to id,
                    FileColumns.MEDIA_TYPE to FileColumns.MEDIA_TYPE_IMAGE,
                    FileColumns.MIME_TYPE to "image/jpeg",
                    FileColumns.DATE_TAKEN to takenMs,
                    FileColumns.DATE_MODIFIED to takenMs / 1000,
                    FileColumns.DURATION to null,
                    FileColumns.DISPLAY_NAME to "PXL_$id.jpg",
                    FileColumns.SIZE to 1_000_000L,
                    FileColumns.RELATIVE_PATH to "DCIM/Camera/",
                )
                addRow(projection.map(row::getValue))
            }
        }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        /** The URIs of each trash request so far; static, as Robolectric creates the provider itself. */
        val trashRequests: MutableList<List<Uri>> = Collections.synchronizedList(mutableListOf())
    }
}

class OnePhotoMediaProvider : CameraRollProvider(1)

class TwoPhotosMediaProvider : CameraRollProvider(2)

/** When the camera roll's newest photo, id 1, was taken. */
private const val NEWEST_PHOTO_MS = 1_792_000_000_000L

/** One photo taken at 20:00 UTC on 30 September, which is 1 October in Tokyo. */
class MonthEndPhotoMediaProvider : CameraRollProvider(1, MONTH_END_PHOTO.toEpochMilli())

private val MONTH_END_PHOTO: Instant = Instant.parse("2026-09-30T20:00:00Z")

/** One photo; the query for all of the phone's files, the Library refresh's first step, waits for [refreshQuery]. */
class RefreshHeldMediaProvider : CameraRollProvider(1) {
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
        if (FileColumns.DISPLAY_NAME in projection.orEmpty()) refreshQuery.await()
        return super.query(uri, projection, selection, args, order)
    }

    companion object {
        var refreshQuery = CountDownLatch(1)
    }
}

/** Enough photos to scroll through several screens at every zoom level. */
class ManyPhotosMediaProvider : CameraRollProvider(300)

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class MainActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as PhotosApplication
    private var server: MockWebServer? = null

    @After fun stopServer() {
        server?.shutdown()
    }

    @Test fun `shows no title bar`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { assertNull(it.actionBar) }
        }
    }

    @Test fun `declares the media location permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.ACCESS_MEDIA_LOCATION in info.requestedPermissions.orEmpty())
    }

    @Test fun `declares the internet permission the system geocoder demands`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.INTERNET in info.requestedPermissions.orEmpty())
    }

    @Test fun `declares media management, with which Android trashes without its own dialog`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.MANAGE_MEDIA in info.requestedPermissions.orEmpty())
    }

    /** Launches with full media access and the fake Immich [immich], stored as the connection when [connected]. */
    private fun launch(connected: Boolean, immich: MockWebServer = fakeImmichServer()): ActivityScenario<MainActivity> {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        server = immich
        if (connected) ConnectionStore(app.noBackupFilesDir).save(ImmichConnection(immich.serverUrl(), "test-key"))
        return ActivityScenario.launch(MainActivity::class.java)
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private val albumsFile get() = File(app.filesDir, "immich/albums.json")

    private fun awaitTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    /** The grid cells on screen, top-left to bottom-right. */
    private fun visibleCells(): List<String> {
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        return compose.onAllNodes(SemanticsMatcher("is a cell") { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("cell-") == true })
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.bottom > screen.top && it.boundsInRoot.top < screen.bottom }
            .sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
            .map { it.config[SemanticsProperties.TestTag] }
    }

    /** Switches to Albums and back to the Library, as the user would with the pill. */
    private fun visitAlbums() {
        compose.onNodeWithTag("section-albums").performClick()
        awaitText("Trip 2026")
        compose.onNodeWithTag("section-library").performClick()
        compose.waitForIdle()
    }

    @Test fun `albums without a connection shows the form, and cancel returns to the library`() {
        launch(connected = false).use {
            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("Server URL").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Server URL").assertDoesNotExist()
            compose.onNodeWithTag("section-library").assertIsSelected()
        }
    }

    @Test fun `a connection made in the form loads the albums at once`() {
        launch(connected = false).use {
            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("Server URL").performTextInput(server!!.serverUrl())
            compose.onNodeWithText("API key").performTextInput("test-key")
            compose.onNodeWithText("Connect").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithText("Building Site").assertIsDisplayed()
        }
    }

    @Test fun `back from albums returns to the library`() {
        launch(connected = true).use { scenario ->
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Trip 2026").assertDoesNotExist()
            compose.onNodeWithTag("section-library").assertIsSelected()
        }
    }

    @Test fun `the switch is hidden while a library photo is open`() {
        useFakeImages()
        Robolectric.setupContentProvider(OnePhotoMediaProvider::class.java, MediaStore.AUTHORITY)
        launch(connected = false).use {
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("cell-1")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("section-library").assertIsDisplayed()
            compose.onNodeWithTag("cell-1").performClick()
            compose.onNodeWithTag("section-library").assertDoesNotExist()
            compose.onNodeWithTag("section-albums").assertDoesNotExist()
        }
    }

    @Test fun `dates show in the new zone after a time zone change`() {
        val defaultZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            useFakeImages()
            Robolectric.setupContentProvider(MonthEndPhotoMediaProvider::class.java, MediaStore.AUTHORITY)
            launch(connected = false).use { scenario ->
                awaitTag("cell-1")
                val photo = item(1, MONTH_END_PHOTO)
                val locale = app.resources.configuration.locales[0]
                val utc = DateLabels(locale, ZoneOffset.UTC)
                val tokyo = DateLabels(locale, ZoneId.of("Asia/Tokyo"))
                fun day(labels: DateLabels) = labels.floating(ZoomLevel.LARGE, photo)!!
                awaitText(day(utc))
                compose.onNodeWithTag("cell-1").performClick()
                compose.onNodeWithTag("timestamp").assertTextEquals(utc.timestamp(photo))

                changeTimeZone(app, TimeZone.getTimeZone("Asia/Tokyo"))
                // The Library is ordered in the new zone on a background thread, which Compose does not wait for.
                awaitText(tokyo.timestamp(photo))
                compose.onNodeWithTag("timestamp").assertTextEquals(tokyo.timestamp(photo))
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                // The grid dates the photo on the new zone's day.
                awaitText(day(tokyo))
                compose.onNodeWithText(day(utc)).assertDoesNotExist()
            }
        } finally {
            TimeZone.setDefault(defaultZone)
        }
    }

    /** The month the camera roll's photo [id] was taken in, a day before photo `id - 1`. */
    private fun monthOf(id: Long): YearMonth =
        YearMonth.from(Instant.ofEpochMilli(NEWEST_PHOTO_MS - (id - 1) * 86_400_000L).atZone(app.zone.value))

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun boundsOf(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** Spreads (when [from] < [to]) or closes two fingers on the node tagged [tag], around [around]. */
    private fun pinch(tag: String, around: Offset, from: Float, to: Float) =
        compose.onNodeWithTag(tag).performTouchInput {
            pinch(
                start0 = around - Offset(from, 0f), end0 = around - Offset(to, 0f),
                start1 = around + Offset(from, 0f), end1 = around + Offset(to, 0f),
                durationMillis = 400,
            )
        }

    private fun zoomLevel(scenario: ActivityScenario<MainActivity>): ZoomLevel {
        var level: ZoomLevel? = null
        scenario.onActivity { level = ViewModelProvider(it)[PhotosViewModel::class.java].zoomLevel.value }
        return level!!
    }

    private fun monthsAt(scenario: ActivityScenario<MainActivity>): YearMonth? {
        var month: YearMonth? = null
        scenario.onActivity { month = ViewModelProvider(it)[PhotosViewModel::class.java].monthsAt.value }
        return month
    }

    @Test fun `past 5 columns the library shows its months, and comes back to the month or photo picked there`() {
        useFakeImages()
        Robolectric.setupContentProvider(ManyPhotosMediaProvider::class.java, MediaStore.AUTHORITY)
        launch(connected = false).use { scenario ->
            awaitTag("cell-1")
            pinch("grid", boundsOf("grid").center, from = 180f, to = 60f)
            compose.waitForIdle()
            assertEquals(ZoomLevel.MEDIUM, zoomLevel(scenario))
            // Halfway back, five months from the newest.
            compose.onNodeWithTag("grid").performScrollToIndex(150)
            compose.waitForIdle()
            // The fingers close around the middle of the screen, over the cell nearest to it.
            val middle = boundsOf("grid").center
            val focus = visibleCells().minBy { (boundsOf(it).center - middle).getDistanceSquared() }
            val month = monthOf(focus.removePrefix("cell-").toLong())

            pinch("grid", middle, from = 180f, to = 60f)
            awaitTag("month-$month")
            assertEquals(ZoomLevel.MONTHS, zoomLevel(scenario))
            compose.onNodeWithTag("month-$month").assertIsDisplayed()
            compose.onNodeWithTag("month-${monthOf(1)}").assertDoesNotExist()

            // Spreading the fingers over it shows the month at 5 columns, its newest photo in the bottom row.
            pinch("months", boundsOf("month-$month").center, from = 40f, to = 150f)
            val newestOfMonth = (1L..300L).first { monthOf(it) == month }
            awaitTag("cell-$newestOfMonth")
            compose.waitForIdle()
            assertEquals(ZoomLevel.MEDIUM, zoomLevel(scenario))
            assertEquals(boundsOf("grid").bottom, boundsOf("cell-$newestOfMonth").bottom, 1f)
            // A month of photos a day apart is six rows, less than a screen: all of it shows above that row's bottom.
            val oldestOfMonth = (1L..300L).last { monthOf(it) == month }
            compose.onNodeWithTag("cell-$oldestOfMonth").assertIsDisplayed()

            // Closing the fingers again at the screen's middle comes back to the same month.
            pinch("grid", boundsOf("grid").center, from = 180f, to = 60f)
            awaitTag("month-$month")
            assertEquals(month, monthsAt(scenario))

            // A photo tapped there shows at 3 columns, its row about the screen's centre.
            compose.waitUntil(10_000) { (1L..300L).any { monthOf(it) == month && exists("tile-$it") } }
            val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val tapped = (1L..300L).first { id ->
                monthOf(id) == month && exists("tile-$id") && boundsOf("tile-$id").let { it.top >= screen.top && it.bottom <= screen.bottom }
            }
            compose.onNodeWithTag("tile-$tapped").performClick()
            awaitTag("cell-$tapped")
            compose.waitForIdle()
            assertEquals(ZoomLevel.LARGE, zoomLevel(scenario))
            // A row at 3 columns is 412 px less two 2 px gaps, over three, and one gap.
            assertEquals(screen.center.y, boundsOf("cell-$tapped").center.y, 138f)
        }
    }

    /** Launches into the one-photo Library and waits for its cell. */
    private fun showOnePhotoLibrary(connected: Boolean): ActivityScenario<MainActivity> {
        useFakeImages()
        Robolectric.setupContentProvider(OnePhotoMediaProvider::class.java, MediaStore.AUTHORITY)
        return launch(connected).also {
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("cell-1")).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
        }
    }

    @Test fun `the library shows without building the HTTP client`() {
        showOnePhotoLibrary(connected = false).use { assertFalse(app.httpBuilt) }
    }

    @Test fun `the library shows without building the HTTP client while connected`() {
        // The refresh builds it off the main thread; held before it does, the Library alone is left to build it.
        RefreshHeldMediaProvider.refreshQuery = CountDownLatch(1)
        useFakeImages()
        Robolectric.setupContentProvider(RefreshHeldMediaProvider::class.java, MediaStore.AUTHORITY)
        try {
            launch(connected = true).use {
                awaitTag("cell-1")
                compose.waitForIdle()
                assertFalse(app.httpBuilt)
            }
        } finally {
            RefreshHeldMediaProvider.refreshQuery.countDown()
        }
    }

    private var libraryOverviews = 0

    /**
     * How often the fake server was asked for the Library's timeline overview so far. It drains
     * MockWebServer's request queue, so it keeps the count and is the only reader of that queue.
     */
    private fun libraryOverviewRequests(): Int {
        while (true) {
            val path = server!!.takeRequest(0, TimeUnit.MILLISECONDS)?.path ?: return libraryOverviews
            if (path.startsWith("/api/timeline/buckets?") && "visibility=timeline" in path) libraryOverviews++
        }
    }

    @Test fun `returning to the app refreshes the library`() {
        showOnePhotoLibrary(connected = true).use { scenario ->
            // The server's photo shows once the first refresh is stored; one still running when the
            // app returns would make the next wait for the return after.
            awaitTag("cell-$LIBRARY_ASSET")
            assertEquals(1, libraryOverviewRequests())
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(10_000) { libraryOverviewRequests() == 2 }
        }
    }

    @Test fun `the library shows the server's photos with the phone's`() {
        showOnePhotoLibrary(connected = true).use {
            awaitTag("cell-$LIBRARY_ASSET")
            compose.onNodeWithTag("cell-1").assertExists()
        }
    }

    /** PXL_1.jpg as the camera roll has it (same name, size and capture time), so photo 1 is backed up as `twin-1`. */
    private val twinOfPhoto1 = """
        {"id":"twin-1","originalFileName":"PXL_1.jpg","originalMimeType":"image/jpeg","fileCreatedAt":"2026-10-14T17:46:40Z",
         "localDateTime":"2026-10-14T19:46:40Z","updatedAt":"2026-10-14T18:00:00Z","isTrashed":false,
         "exifInfo":{"fileSizeInByte":1000000}}"""

    /** Bodies of the fake server's trash requests; its dispatcher adds them on the server's thread. */
    private val trashBodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Launches connected into the two-photo Library, photo 1 backed up, and waits for the server's photo. */
    private fun showBackedUpLibrary(): ActivityScenario<MainActivity> {
        useFakeImages()
        Robolectric.setupContentProvider(TwoPhotosMediaProvider::class.java, MediaStore.AUTHORITY)
        CameraRollProvider.trashRequests.clear()
        return launch(connected = true, fakeImmichServer(namedHits = listOf(twinOfPhoto1), trashBodies = trashBodies)).also {
            awaitTag("cell-$LIBRARY_ASSET")
            compose.waitForIdle()
        }
    }

    private fun longPress(tag: String) {
        val cell = boundsOf(tag).center - boundsOf("grid").topLeft
        compose.onNodeWithTag("grid").performTouchInput { longClick(cell) }
        compose.waitForIdle()
    }

    /** The last haptic feedback each view under [view] performed; Robolectric records Compose's on an ancestor of its view. */
    private fun lastHapticsIn(view: View): Set<Int> =
        setOf(shadowOf(view).lastHapticFeedbackPerformed()) + ((view as? ViewGroup)?.children?.flatMap { lastHapticsIn(it) } ?: emptySequence())

    private fun isTicked(id: String) = compose.onAllNodes(hasTestTag("selected-$id"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun `a backed-up photo can be deleted from the detail view, and a phone-only one offers Delete too`() {
        showBackedUpLibrary().use { scenario ->
            compose.onNodeWithTag("cell-2").performClick()
            compose.onNodeWithContentDescription("Share").assertIsDisplayed()
            compose.onNodeWithContentDescription("Delete").assertIsDisplayed()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

            compose.onNodeWithTag("cell-1").performClick()
            compose.onNodeWithContentDescription("Share").assertIsDisplayed()
            compose.onNodeWithContentDescription("Delete").performClick()
            awaitText("Delete 1 photo?")
            compose.onNodeWithText("They go to the Immich trash, and the phone copies to Android's trash.").assertIsDisplayed()
        }
    }

    @Test fun `a long press starts selecting and hides the section switch`() {
        showOnePhotoLibrary(connected = false).use { scenario ->
            longPress("cell-1")
            assertTrue(isTicked("1"))
            compose.onNodeWithText("1 selected").assertIsDisplayed()
            compose.onNodeWithText("Share").assertIsDisplayed()
            compose.onNodeWithText("Delete").assertIsDisplayed()
            compose.onNodeWithTag("section-library").assertDoesNotExist()
            var haptics = emptySet<Int>()
            scenario.onActivity { haptics = lastHapticsIn(it.window.decorView) }
            assertTrue(HapticFeedbackConstants.LONG_PRESS in haptics)
        }
    }

    @Test fun `back ends selecting`() {
        showOnePhotoLibrary(connected = false).use { scenario ->
            longPress("cell-1")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            assertFalse(isTicked("1"))
            compose.onNodeWithText("1 selected").assertDoesNotExist()
            compose.onNodeWithTag("section-library").assertIsSelected()
        }
    }

    @Test fun `tapping while selecting ticks instead of opening`() {
        showBackedUpLibrary().use {
            longPress("cell-1")
            compose.onNodeWithTag("cell-2").performClick()
            compose.onNodeWithText("2 selected").assertIsDisplayed()
            assertTrue(isTicked("1") && isTicked("2"))
            compose.onNodeWithTag("timestamp").assertDoesNotExist()
        }
    }

    @Test fun `deleting a selection trashes it on the server`() {
        showBackedUpLibrary().use {
            longPress("cell-1")
            compose.onNodeWithTag("cell-2").performClick()
            compose.onNodeWithText("Delete").performClick()
            awaitText("Delete 2 photos?")
            compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("2 selected")).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf("""{"ids":["twin-1"],"force":false}"""), trashBodies.toList())
            // And the phone's files go to Android's trash, each in its own collection.
            assertEquals(
                listOf(setOf(Uri.parse("content://media/external/images/media/1"), Uri.parse("content://media/external/images/media/2"))),
                CameraRollProvider.trashRequests.map { it.toSet() },
            )
        }
    }

    /** Waits for a toast; it may be all that changes, so the condition itself runs the main looper, where a share ends. */
    private fun awaitToast(): String {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowToast.getTextOfLatestToast() != null
        }
        return ShadowToast.getTextOfLatestToast()
    }

    @Test fun `a failed share of one says the photo could not be downloaded`() {
        showBackedUpLibrary().use {
            // The server's photo has no original to download.
            longPress("cell-$LIBRARY_ASSET")
            compose.onNodeWithText("Share").performClick()
            assertEquals("Couldn't download the photo", awaitToast())
        }
    }

    @Test fun `a failed share of several says the photos could not be downloaded`() {
        showBackedUpLibrary().use {
            // The server's photo has no original to download.
            longPress("cell-1")
            compose.onNodeWithTag("cell-$LIBRARY_ASSET").performClick()
            compose.onNodeWithText("Share").performClick()
            assertEquals("Couldn't download the photos", awaitToast())
            // A share leaves the selection, for sharing the same photos again.
            compose.onNodeWithText("2 selected").assertIsDisplayed()
        }
    }

    @Test fun `rotation keeps the selection`() {
        showOnePhotoLibrary(connected = false).use { scenario ->
            longPress("cell-1")
            scenario.recreate()
            awaitTag("cell-1")
            assertTrue(isTicked("1"))
            compose.onNodeWithText("1 selected").assertIsDisplayed()
        }
    }

    @Test fun `rotation keeps the delete confirmation`() {
        showBackedUpLibrary().use { scenario ->
            longPress("cell-1")
            compose.onNodeWithText("Delete").performClick()
            awaitText("Delete 1 photo?")
            scenario.recreate()
            awaitText("Delete 1 photo?")
            compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
            // Confirming asks the server again, after the refresh the recreated Library started; nothing
            // in Compose changes meanwhile, so the condition itself runs the main looper that refresh needs.
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                CameraRollProvider.trashRequests.isNotEmpty()
            }
            assertEquals(listOf("""{"ids":["twin-1"],"force":false}"""), trashBodies.toList())
            assertEquals(
                listOf(setOf(Uri.parse("content://media/external/images/media/1"))),
                CameraRollProvider.trashRequests.map { it.toSet() },
            )
        }
    }

    @Test fun `a connection made in the form refreshes the library`() {
        launch(connected = false).use {
            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("Server URL").performTextInput(server!!.serverUrl())
            compose.onNodeWithText("API key").performTextInput("test-key")
            compose.onNodeWithText("Connect").performClick()
            // The album list shows once the screen has the connection, and with it the Library.
            awaitText("Trip 2026")
            compose.waitUntil(10_000) { libraryOverviewRequests() == 1 }
        }
    }

    @Test fun `the library keeps its scroll position while albums show`() {
        useFakeImages()
        Robolectric.setupContentProvider(ManyPhotosMediaProvider::class.java, MediaStore.AUTHORITY)
        launch(connected = true).use {
            awaitTag("cell-1")
            compose.onNodeWithTag("grid").performScrollToIndex(150)
            compose.waitForIdle()
            val before = visibleCells()
            assertTrue(before.isNotEmpty() && "cell-1" !in before)
            visitAlbums()
            assertEquals(before, visibleCells())
        }
    }

    @Test fun `an open album keeps its scroll position while the library shows`() {
        useFakeImages()
        launch(connected = true, fakeImmichServer(bucket = dailyBucket(200))).use {
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithText("Trip 2026").performClick()
            awaitTag("cell-asset-200")
            compose.onNodeWithTag("grid").performScrollToIndex(80)
            compose.waitForIdle()
            val before = visibleCells()
            assertTrue(before.isNotEmpty() && "cell-asset-200" !in before)
            compose.onNodeWithTag("section-library").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("section-albums").performClick()
            compose.waitForIdle()
            assertEquals(before, visibleCells())
        }
    }

    @Test fun `cancel and back in the server form from the menu return to the album list`() {
        launch(connected = true).use { scenario ->
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNodeWithText("Immich server…").performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Trip 2026").assertIsDisplayed()
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNodeWithText("Immich server…").performClick()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Trip 2026").assertIsDisplayed()
            compose.onNodeWithTag("section-albums").assertIsSelected()
        }
    }

    @Test fun `disconnect clears the stored albums and the connection, and returns to the library`() {
        launch(connected = true).use {
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.waitUntil(10_000) { albumsFile.exists() }
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNodeWithText("Immich server…").performClick()
            compose.onNodeWithText("Disconnect").performClick()
            // Nothing on screen changes, so the condition itself runs the main looper, where the disconnect continues.
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                !albumsFile.exists() && ConnectionStore(app.noBackupFilesDir).load() == null
            }
            compose.onNodeWithTag("section-library").assertIsSelected()
            compose.onNodeWithText("Trip 2026").assertDoesNotExist()
        }
    }

    @Test fun `an album opens from the list, and back leaves its photo, then the album`() {
        useFakeImages()
        launch(connected = true).use { scenario ->
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithText("Trip 2026").performClick()
            val cell = "cell-ca982e34-a685-4cb8-9768-da50f8630d60"
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(cell)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("14 items").assertIsDisplayed()
            compose.onNodeWithTag("section-albums").assertIsDisplayed()

            compose.onNodeWithTag(cell).performClick()
            compose.onNodeWithContentDescription("Share").assertIsDisplayed()
            compose.onNodeWithContentDescription("Delete").assertDoesNotExist()
            compose.onNodeWithTag("section-albums").assertDoesNotExist()

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag(cell).assertIsDisplayed()
            compose.onNodeWithTag("section-albums").assertIsDisplayed()

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("14 items").assertDoesNotExist()
            compose.onNodeWithText("Building Site").assertIsDisplayed()
            compose.onNodeWithTag("section-albums").assertIsSelected()
        }
    }

    @Test fun `Albums tapped in an open album leads back to the list`() {
        useFakeImages()
        launch(connected = true).use {
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithText("Trip 2026").performClick()
            awaitText("14 items")

            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("14 items").assertDoesNotExist()
            compose.onNodeWithText("Building Site").assertIsDisplayed()
            compose.onNodeWithTag("section-albums").assertIsSelected()
        }
    }
}

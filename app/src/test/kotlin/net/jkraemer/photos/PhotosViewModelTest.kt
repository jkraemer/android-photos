package net.jkraemer.photos

import java.time.Instant
import java.time.YearMonth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.media.MediaRepository

@OptIn(ExperimentalCoroutinesApi::class)
class PhotosViewModelTest {
    private val t = Instant.parse("2026-10-22T12:00:00Z")
    private val items = listOf(item(1, t), item(2, t.plusSeconds(1)), item(3, t.plusSeconds(2)))

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `timeline follows the repository`() {
        val repository = FakeMediaRepository(items)
        val viewModel = PhotosViewModel(repository)
        assertEquals(items, viewModel.timeline.value?.items)
        repository.set(items.take(1))
        assertEquals(items.take(1), viewModel.timeline.value?.items)
    }

    @Test fun `close pins to bottom when the newest item was last viewed`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(items))
        viewModel.open(MediaId.Local(3))
        assertEquals(MediaId.Local(3), viewModel.openItemId.value)
        viewModel.close(MediaId.Local(3))
        assertEquals(null, viewModel.openItemId.value)
        assertEquals(GridAnchor(MediaId.Local(3), pinnedToBottom = true, revealRequest = 1), viewModel.gridAnchor.value)
        viewModel.close(MediaId.Local(2))
        assertEquals(GridAnchor(MediaId.Local(2), pinnedToBottom = false, revealRequest = 2), viewModel.gridAnchor.value)
        viewModel.close(null)
        assertEquals(GridAnchor(null, pinnedToBottom = true, revealRequest = 3), viewModel.gridAnchor.value)
    }

    @Test fun `a report older than close is dropped`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(items))
        viewModel.close(MediaId.Local(2))
        val closed = viewModel.gridAnchor.value
        viewModel.anchorGrid(GridAnchor(MediaId.Local(1), pinnedToBottom = true, revealRequest = 0))
        assertEquals(closed, viewModel.gridAnchor.value)
    }

    @Test fun `the grid's own reports keep the reveal request`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(items))
        viewModel.close(MediaId.Local(2))
        val report = GridAnchor(MediaId.Local(1), pinnedToBottom = false, revealRequest = 1)
        viewModel.anchorGrid(report)
        assertEquals(report, viewModel.gridAnchor.value)
        viewModel.close(MediaId.Local(1))
        assertEquals(GridAnchor(MediaId.Local(1), pinnedToBottom = false, revealRequest = 2), viewModel.gridAnchor.value)
    }

    /** Two photos in September, two in October, in UTC like the fake repository's timeline. */
    private val twoMonths = listOf(
        item(1, Instant.parse("2026-09-10T12:00:00Z")),
        item(2, Instant.parse("2026-09-30T23:30:00Z")),
        item(3, Instant.parse("2026-10-01T00:30:00Z")),
        item(4, Instant.parse("2026-10-20T12:00:00Z")),
    )

    @Test fun `the month view opens at the month of the photo it was asked from`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(twoMonths))
        viewModel.showMonths(MediaId.Local(2))
        assertEquals(ZoomLevel.MONTHS, viewModel.zoomLevel.value)
        assertEquals(YearMonth.of(2026, 9), viewModel.monthsAt.value)
        viewModel.showMonths(MediaId.Local(3))
        assertEquals(YearMonth.of(2026, 10), viewModel.monthsAt.value)
    }

    @Test fun `leaving the month view shows 5 columns with the month's newest photo in the bottom row`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(twoMonths))
        viewModel.showMonths(MediaId.Local(4))
        viewModel.fromMonths(YearMonth.of(2026, 9))
        assertEquals(ZoomLevel.MEDIUM, viewModel.zoomLevel.value)
        assertEquals(GridAnchor(MediaId.Local(2), pinnedToBottom = false, revealRequest = 1, revealAt = RevealAt.BOTTOM), viewModel.gridAnchor.value)
        // The newest month's newest photo is the bottom, which new photos then follow.
        viewModel.fromMonths(YearMonth.of(2026, 10))
        assertEquals(GridAnchor(MediaId.Local(4), pinnedToBottom = true, revealRequest = 2, revealAt = RevealAt.BOTTOM), viewModel.gridAnchor.value)
    }

    @Test fun `a photo tapped in the month view shows centred at 3 columns`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(twoMonths))
        viewModel.showMonths(MediaId.Local(4))
        viewModel.openFromMonths(MediaId.Local(2))
        assertEquals(ZoomLevel.LARGE, viewModel.zoomLevel.value)
        assertEquals(GridAnchor(MediaId.Local(2), pinnedToBottom = false, revealRequest = 1, revealAt = RevealAt.CENTRE), viewModel.gridAnchor.value)
        assertEquals(null, viewModel.openItemId.value)
    }

    @Test fun `launches at LARGE`() =
        assertEquals(ZoomLevel.LARGE, PhotosViewModel(FakeMediaRepository(items)).zoomLevel.value)

    @Test fun `refresh asks the repository once while one runs`() {
        val repository = object : MediaRepository {
            var asked = 0
            var running = CompletableDeferred<Unit>()

            override fun timeline() = FakeMediaRepository(items).timeline()

            override suspend fun refresh() {
                asked++
                running.await()
            }
        }
        val viewModel = PhotosViewModel(repository)
        viewModel.refresh()
        viewModel.refresh()
        assertEquals(1, repository.asked)

        repository.running.complete(Unit)
        repository.running = CompletableDeferred()
        viewModel.refresh()
        assertEquals(2, repository.asked)
    }

    @Test fun `items gone from the timeline leave the selection`() {
        val repository = FakeMediaRepository(items)
        val viewModel = PhotosViewModel(repository)
        viewModel.selection.start(MediaId.Local(1))
        viewModel.selection.toggle(MediaId.Local(2))
        repository.set(items.filter { it.id != MediaId.Local(2) })
        assertEquals(setOf(MediaId.Local(1)), viewModel.selection.selected.value)
    }

    @Test fun `showing the months ends selecting`() {
        val viewModel = PhotosViewModel(FakeMediaRepository(items))
        viewModel.selection.start(MediaId.Local(1))
        viewModel.showMonths(MediaId.Local(1))
        assertNull(viewModel.selection.selected.value)
    }
}

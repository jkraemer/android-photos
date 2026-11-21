package net.jkraemer.photos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.YearMonth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.capturedAt
import net.jkraemer.photos.media.MediaRepository

/**
 * Where the grid should be: at [itemId], or at the very bottom when
 * [pinnedToBottom] (the launch position and "following new photos").
 * The caller increments [revealRequest] when the grid must bring the anchor
 * on screen; the grid's own reports carry it unchanged, so an anchor handed
 * back from a report never moves the grid. [revealAt] says where a revealed
 * item's row lands.
 */
data class GridAnchor(
    val itemId: MediaId?,
    val pinnedToBottom: Boolean,
    val revealRequest: Int = 0,
    val revealAt: RevealAt = RevealAt.ON_SCREEN,
)

/**
 * Where a revealed item's row lands: anywhere on screen (left where it is if
 * it is fully there), at the vertical centre, or at the bottom edge, as far as
 * the grid's ends allow.
 */
enum class RevealAt { ON_SCREEN, CENTRE, BOTTOM }

/** Screen state that has to survive rotation. */
class PhotosViewModel(private val repository: MediaRepository) : ViewModel() {
    /** The repository's timeline (the Library), with the zone it is ordered in; null until its first emission. */
    val timeline: StateFlow<Timeline?> =
        repository.timeline().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The ticked Library items; items that leave the timeline are unticked. */
    val selection = Selection()

    init {
        viewModelScope.launch {
            timeline.collect { timeline -> if (timeline != null) selection.keepOnly(timeline.items.mapTo(HashSet()) { it.id }) }
        }
    }

    private val _zoomLevel = MutableStateFlow(ZoomLevel.LARGE)
    val zoomLevel: StateFlow<ZoomLevel> = _zoomLevel.asStateFlow()

    private val _openItemId = MutableStateFlow<MediaId?>(null)
    val openItemId: StateFlow<MediaId?> = _openItemId.asStateFlow()

    private val _gridAnchor = MutableStateFlow(GridAnchor(itemId = null, pinnedToBottom = true))
    val gridAnchor: StateFlow<GridAnchor> = _gridAnchor.asStateFlow()

    private val _monthsAt = MutableStateFlow<YearMonth?>(null)

    /** The month the month view opens at; null for the newest. */
    val monthsAt: StateFlow<YearMonth?> = _monthsAt.asStateFlow()

    fun setZoomLevel(level: ZoomLevel) {
        _zoomLevel.value = level
    }

    /** Shows the month view at the month of [itemId], the photo under the fingers that asked for it. */
    fun showMonths(itemId: MediaId) {
        selection.end()
        val timeline = timeline.value
        _monthsAt.value = timeline?.items?.firstOrNull { it.id == itemId }?.let { YearMonth.from(it.capturedAt(timeline.zone)) }
        _zoomLevel.value = ZoomLevel.MONTHS
    }

    /**
     * Leaves the month view for [ZoomLevel.MEDIUM] with [month]'s newest photo in the bottom row, so the
     * month fills the screen above it and the floating date names it.
     */
    fun fromMonths(month: YearMonth) {
        val timeline = timeline.value
        val newestOfMonth = timeline?.items?.lastOrNull { YearMonth.from(it.capturedAt(timeline.zone)) == month }?.id
        _zoomLevel.value = ZoomLevel.MEDIUM
        revealInGrid(newestOfMonth, RevealAt.BOTTOM)
    }

    /** Leaves the month view for [ZoomLevel.LARGE] with the photo [id] tapped there at the grid's vertical centre. */
    fun openFromMonths(id: MediaId) {
        _zoomLevel.value = ZoomLevel.LARGE
        revealInGrid(id, RevealAt.CENTRE)
    }

    fun open(id: MediaId) {
        _openItemId.value = id
    }

    /** Leaves the detail view; the grid then shows [lastViewedId]. */
    fun close(lastViewedId: MediaId?) {
        _openItemId.value = null
        revealInGrid(lastViewedId)
    }

    /** Moves the grid to [itemId] as a new reveal request; the newest item, or none, pins it to the bottom. */
    private fun revealInGrid(itemId: MediaId?, revealAt: RevealAt = RevealAt.ON_SCREEN) {
        val newest = timeline.value?.items?.lastOrNull()?.id
        _gridAnchor.value = GridAnchor(
            itemId,
            pinnedToBottom = itemId == null || itemId == newest,
            revealRequest = _gridAnchor.value.revealRequest + 1,
            revealAt = revealAt,
        )
    }

    /**
     * The grid reports its scroll position here as the user scrolls. A report
     * stamped with an older reveal request was made before [close] reached the
     * grid and is dropped, so it cannot replace the anchor to reveal.
     */
    fun anchorGrid(anchor: GridAnchor) {
        if (anchor.revealRequest == _gridAnchor.value.revealRequest) _gridAnchor.value = anchor
    }

    private var refreshing: Job? = null

    /** Asks the repository to bring in what changed; ignored while a refresh runs. */
    fun refresh() {
        if (refreshing?.isActive == true) return
        refreshing = viewModelScope.launch { repository.refresh() }
    }
}

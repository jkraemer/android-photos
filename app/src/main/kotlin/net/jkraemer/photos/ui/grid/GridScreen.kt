package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.RevealAt
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.VisibleCell
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.cellSpans
import net.jkraemer.photos.core.formatDuration
import net.jkraemer.photos.core.newestFullyVisible
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.thumbnailSizePx
import net.jkraemer.photos.ui.CloudOffIcon
import net.jkraemer.photos.ui.StackIcon

/**
 * The items the screen shows at [level], handed over together so the grid
 * lays out at the level its items arrived with. [isFirst] marks the model
 * the screen opens with; [followBottom] says whether the grid should sit at
 * the bottom.
 */
private class GridModel(
    val items: List<MediaItem>,
    val level: ZoomLevel,
    val isFirst: Boolean,
    val followBottom: Boolean,
)

/** The item under a pinch and its row's offset in the viewport, to restore after the level changes. */
private class PinchFocus(val itemIndex: Int, val offsetY: Int)

/**
 * The camera roll as a vertical timeline, oldest top-left and newest
 * bottom-right, at [level]. Opens at [anchor], brings it on screen again
 * whenever its reveal request changes, and reports its position back
 * through [onAnchorChange] as the user scrolls. A [header] scrolls with the
 * grid, full width above the first cell. With the caller's controls
 * [controlsHeight] tall under the status bar, the floating date sits below
 * them. Closing two fingers at [ZoomLevel.MEDIUM] hands [onShowMonths] the
 * photo under them, for the month view; without it the grid stops there.
 * The grid itself never shows [ZoomLevel.MONTHS]. A finger held on a cell
 * hands [onLongPress] its item; the cells in [selected] show a tick, and a
 * tap still goes to [onOpen].
 */
@Composable
fun GridScreen(
    items: List<MediaItem>,
    level: ZoomLevel,
    labels: DateLabels,
    anchor: GridAnchor,
    onAnchorChange: (GridAnchor) -> Unit,
    onLevelChange: (ZoomLevel) -> Unit,
    onOpen: (MediaId) -> Unit,
    modifier: Modifier = Modifier,
    controlsHeight: Dp = 0.dp,
    onShowMonths: ((MediaId) -> Unit)? = null,
    selected: Set<MediaId>? = null,
    onLongPress: ((MediaId) -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
) {
    val gridState = rememberLazyGridState()
    val currentAnchor by rememberUpdatedState(anchor)
    val pinchFocus = remember { mutableStateOf<PinchFocus?>(null) }
    // The reveal request last acted on. The first anchor counts as handled:
    // positioning the grid on first show already places it there.
    val handledReveal = remember { mutableIntStateOf(anchor.revealRequest) }
    // The lazy grid's index of the first cell: the header is the one item before it.
    val firstEntry = if (header != null) 1 else 0
    // A grid at its very top showing its header stays there, though a short list also sits at its bottom.
    val followsBottom = { !gridState.canScrollForward && !(header != null && !gridState.canScrollBackward) }
    // Built outside the layout, so a section kept composed but never measured stays current.
    val model by produceState<GridModel?>(null, items, level) {
        val previous = value
        val followBottom = if (previous == null) currentAnchor.pinnedToBottom else followsBottom()
        value = GridModel(items, level, isFirst = previous == null, followBottom = followBottom)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val current = model
        // Layout follows the model's level, not the requested one: switching
        // columns before the new model exists would scroll the old grid and
        // lose the position the new model is about to restore.
        val level = current?.level ?: level
        // A header shows before the items exist, and with none, in the same
        // lazy grid throughout: it is never swapped out as they arrive.
        if (current == null && header == null) return@BoxWithConstraints
        if (current != null && current.items.isEmpty() && header == null) {
            Text("No photos yet", Modifier.align(Alignment.Center).testTag("empty"), color = Color.Gray)
            return@BoxWithConstraints
        }
        val columns = level.columnCount(maxWidth.value, LocalConfiguration.current.smallestScreenWidthDp.toFloat())
        val density = LocalDensity.current
        val cellPx = with(density) { (maxWidth / columns).roundToPx() }
        val thumbnailPx = thumbnailSizePx(cellPx)
        // A header reaches under the status bar, like a cover photo.
        val contentPadding = if (header == null) {
            WindowInsets.systemBars.asPaddingValues()
        } else {
            PaddingValues(bottom = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding())
        }
        val layoutDirection = LocalLayoutDirection.current
        // Cells report their x after this padding (a navigation bar at the side); pointers include it.
        val startPaddingPx = with(density) { contentPadding.calculateStartPadding(layoutDirection).roundToPx() }
        val endPaddingPx = with(density) { contentPadding.calculateEndPadding(layoutDirection).roundToPx() }
        val gapPx = with(density) { GAP.roundToPx() }
        // The width the grid lays its narrowest cells out at (some get one pixel
        // more), known before layout so no cell's image waits for its
        // constraints. Asking for more would make Coil's memory cache reject a
        // sampled thumbnail smaller than that, and fetch it again.
        val imagePx = remember(constraints.maxWidth, startPaddingPx, endPaddingPx, columns, gapPx) {
            cellSpans(constraints.maxWidth - startPaddingPx - endPaddingPx, columns, gapPx).last().width
        }

        LaunchedEffect(current) {
            if (current == null) return@LaunchedEffect
            positionGrid(gridState, current, firstEntry, currentAnchor, pinchFocus.value)
            pinchFocus.value = null
        }
        val onPinchStep by rememberUpdatedState { zoomIn: Boolean, focal: Offset ->
            val next = if (zoomIn) level.closer() else level.farther()
            // Before the items exist there is no cell to keep under the fingers.
            if (current != null && next != level) {
                val focus = cellUnder(gridState, current, firstEntry, startPaddingPx, focal)
                if (next == ZoomLevel.MONTHS) {
                    // The month view is the caller's to show, at the month under the fingers.
                    if (focus != null) onShowMonths?.invoke(current.items[focus.itemIndex].id)
                } else {
                    pinchFocus.value = focus
                    onLevelChange(next)
                }
            }
        }

        val onTap by rememberUpdatedState { down: Offset, up: Offset ->
            if (current != null) {
                val cell = cellAt(gridState, current, firstEntry, startPaddingPx, down)
                // A tap that slid onto a neighbour within the slop opens neither.
                if (cell != null && cell == cellAt(gridState, current, firstEntry, startPaddingPx, up)) onOpen(current.items[cell].id)
            }
        }
        val onLongPressAt by rememberUpdatedState { position: Offset ->
            if (current != null) {
                val cell = cellAt(gridState, current, firstEntry, startPaddingPx, position)
                if (cell != null) onLongPress?.invoke(current.items[cell].id)
            }
        }

        val newestVisible by remember(current) {
            derivedStateOf { current?.let { newestVisibleItem(gridState, it, firstEntry) } }
        }
        // The header holds its own title, under the caller's controls; a floating date would cover both.
        val headerVisible by remember(firstEntry) {
            derivedStateOf { firstEntry > 0 && gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.index == 0 }
        }
        val reportAnchor by rememberUpdatedState(onAnchorChange)
        LaunchedEffect(current) {
            if (current == null) return@LaunchedEffect
            snapshotFlow { newestVisible to !gridState.canScrollForward }
                .distinctUntilChanged()
                .collect { (index, atBottom) ->
                    if (index != null) {
                        reportAnchor(GridAnchor(current.items[index].id, atBottom, currentAnchor.revealRequest))
                    }
                }
        }
        // An echo of a report, even a stale one mid-fling, is no reveal request.
        LaunchedEffect(anchor.revealRequest, current == null) {
            if (current == null || anchor.revealRequest == handledReveal.intValue) return@LaunchedEffect
            handledReveal.intValue = anchor.revealRequest
            revealAnchor(gridState, current, firstEntry, anchor)
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(GAP),
            verticalArrangement = Arrangement.spacedBy(GAP),
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoom { zoomIn, focal -> onPinchStep(zoomIn, focal) }
                // One detector for all cells: a clickable per cell made each new
                // row slow to compose.
                .taps(
                    onTap = { down, up -> onTap(down, up) },
                    onLongPress = if (onLongPress == null) null else { position -> onLongPressAt(position) },
                )
                .testTag("grid"),
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
            }
            // The cells follow as one run, so the grid's item indices are the timeline's, after [firstEntry].
            if (current == null) return@LazyVerticalGrid
            items(
                count = current.items.size,
                key = { current.items[it].id.key },
                contentType = { "cell" },
            ) { index ->
                val item = current.items[index]
                Cell(
                    item, thumbnailPx, imagePx,
                    selected = selected?.let { item.id in it },
                    onClick = { onOpen(item.id) },
                    onLongClick = onLongPress?.let { { it(item.id) } },
                )
            }
        }

        val floating = if (headerVisible || current == null) null else {
            newestVisible?.let { labels.floating(level, current.items[it]) }
        }
        if (floating != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = controlsHeight)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    floating,
                    Modifier.testTag("floating-date"),
                    style = TextStyle(
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        shadow = Shadow(Color.Black, blurRadius = 8f),
                    ),
                )
            }
        }
    }
}

/** A cell; [selected] is null unless the grid is selecting. */
@Composable
private fun Cell(item: MediaItem, thumbnailPx: Int, imagePx: Int, selected: Boolean?, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
    Box(
        Modifier
            .aspectRatio(1f)
            // Touches reach the grid's one tap detector; this opens (or long-presses) the cell for accessibility services.
            .semantics(mergeDescendants = true) {
                role = Role.Image
                if (selected != null) this.selected = selected
                onClick { onClick(); true }
                if (onLongClick != null) onLongClick { onLongClick(); true }
            }
            .testTag("cell-${item.id.key}")
            // A selected photo shrinks inside its cell, the grid's background around it.
            .padding(if (selected == true) SELECTED_INSET else 0.dp)
            .background(Color.DarkGray),
    ) {
        val context = LocalPlatformContext.current
        val sources = LocalMediaSources.current
        // MediaStore's (or the server's) thumbnail at [thumbnailPx], the cache key's size, asked for at the [imagePx] the cell is laid out at.
        val request = remember(item, thumbnailPx, imagePx, sources) {
            ImageRequest.Builder(context).data(sources.thumbnail(item, thumbnailPx)).size(imagePx).build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.kind == MediaKind.VIDEO) {
            Text(
                formatDuration(item.durationMs),
                Modifier.align(Alignment.BottomEnd).padding(4.dp),
                style = BADGE_TEXT,
            )
        }
        val stackCount = item.stackCount
        if (stackCount != null) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BadgeIcon(StackIcon)
                Text(stackCount.toString(), Modifier.testTag("stack-${item.id.key}"), style = BADGE_TEXT)
            }
        } else if (item.presence == Presence.PHONE_ONLY) {
            BadgeIcon(CloudOffIcon, Modifier.align(Alignment.TopEnd).padding(4.dp).testTag("local-only-${item.id.key}"))
        }
        if (selected == true) {
            // The circle behind shows through the tick and rings it, readable over any photo.
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(20.dp)
                    .background(Color.Black, CircleShape)
                    .testTag("selected-${item.id.key}"),
            )
        }
    }
}

/** Between cells and rows. */
private val GAP = 2.dp

/** How far a selected photo shrinks from each side of its cell. */
private val SELECTED_INSET = 8.dp

/** White text with a dark shadow, readable over any photo. */
internal val BADGE_TEXT = TextStyle(color = Color.White, fontSize = 12.sp, shadow = Shadow(Color.Black, blurRadius = 4f))

/** A white icon over a dark offset copy, which stands in for the duration's text shadow and keeps it readable over any photo. */
@Composable
private fun BadgeIcon(icon: ImageVector, modifier: Modifier = Modifier) {
    Box(modifier) {
        Icon(icon, contentDescription = null, tint = Color.Black.copy(alpha = 0.6f), modifier = Modifier.padding(start = 1.dp, top = 1.dp).size(14.dp))
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

/**
 * Puts the grid where [model] says: following the bottom, back under the
 * fingers after a pinch, or at the anchored item on first show. Cell
 * indices start at the grid's [firstEntry] item.
 */
private suspend fun positionGrid(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor, focus: PinchFocus?) {
    if (model.followBottom) {
        state.scrollToItem(firstEntry + model.items.lastIndex)
        return
    }
    if (focus != null && focus.itemIndex < model.items.size) {
        state.scrollToItem(firstEntry + focus.itemIndex)
        state.scrollBy(-focus.offsetY.toFloat())
        return
    }
    if (!model.isFirst) return
    val anchorIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (anchorIndex < 0) return
    if (anchor.revealAt == RevealAt.ON_SCREEN) state.scrollToItem(firstEntry + anchorIndex) else place(state, firstEntry + anchorIndex, anchor.revealAt)
}

/**
 * Brings an anchor set from outside (e.g. the item last viewed in detail) on
 * screen if it is not, or where its [GridAnchor.revealAt] says.
 */
private suspend fun revealAnchor(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor) {
    if (anchor.pinnedToBottom) {
        if (state.canScrollForward) state.scrollToItem(firstEntry + model.items.lastIndex)
        return
    }
    val itemIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (itemIndex < 0) return
    val index = firstEntry + itemIndex
    if (anchor.revealAt != RevealAt.ON_SCREEN) {
        place(state, index, anchor.revealAt)
        return
    }
    val layout = state.layoutInfo
    val info = layout.visibleItemsInfo.firstOrNull { it.index == index }
    val fullyVisible = info != null &&
        info.offset.y >= layout.viewportStartOffset &&
        info.offset.y + info.size.height <= layout.viewportEndOffset
    if (!fullyVisible) state.scrollToItem(index)
}

/**
 * Scrolls the row of the grid's item [index] to the vertical centre or the
 * bottom edge, as [at] says, within the content padding; at the grid's ends it
 * stops short of it.
 */
private suspend fun place(state: LazyGridState, index: Int, at: RevealAt) {
    state.scrollToItem(index)
    // A grid opening there has not been laid out yet; its first layout places the row.
    val row = snapshotFlow { state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } }.filterNotNull().first()
    val layout = state.layoutInfo
    // Item offsets start after the top content padding, so the content area starts at 0.
    val contentBottom = layout.viewportEndOffset - layout.afterContentPadding
    val shift = when (at) {
        RevealAt.CENTRE -> row.offset.y + row.size.height / 2 - contentBottom / 2
        RevealAt.BOTTOM -> row.offset.y + row.size.height - contentBottom
        RevealAt.ON_SCREEN -> return
    }
    state.scrollBy(shift.toFloat())
}

/** A cell on screen: its timeline item, its row's offset in the viewport, and its [bounds] in grid coordinates. */
private class LaidOutCell(val itemIndex: Int, val offsetY: Int, val bounds: Rect)

/** The cells on screen; [startPaddingPx] is the grid's content padding at its start edge. */
private fun laidOutCells(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int): List<LaidOutCell> {
    val layout = state.layoutInfo
    return layout.visibleItemsInfo.mapNotNull { info ->
        val itemIndex = info.index - firstEntry
        if (itemIndex !in model.items.indices) return@mapNotNull null
        // Item offsets start after the top and start content padding; the pointer's do not.
        val top = (info.offset.y - layout.viewportStartOffset).toFloat()
        val left = (info.offset.x + startPaddingPx).toFloat()
        LaidOutCell(itemIndex, info.offset.y, Rect(Offset(left, top), Size(info.size.width.toFloat(), info.size.height.toFloat())))
    }
}

/** The laid-out cell nearest to [focal] (in grid coordinates), with its row offset. */
private fun cellUnder(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int, focal: Offset): PinchFocus? =
    laidOutCells(state, model, firstEntry, startPaddingPx)
        .minByOrNull { (it.bounds.center - focal).getDistanceSquared() }
        ?.let { PinchFocus(it.itemIndex, it.offsetY) }

/** The timeline index of the cell at [position] (in grid coordinates); null over a gap, header or padding. */
private fun cellAt(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int, position: Offset): Int? =
    laidOutCells(state, model, firstEntry, startPaddingPx).firstOrNull { position in it.bounds }?.itemIndex

/** The newest item in a fully visible row; a row's newest item is its last. */
private fun newestVisibleItem(state: LazyGridState, model: GridModel, firstEntry: Int): Int? {
    val layout = state.layoutInfo
    val cells = layout.visibleItemsInfo.mapNotNull { info ->
        val itemIndex = info.index - firstEntry
        if (itemIndex in model.items.indices) VisibleCell(itemIndex, info.offset.y, info.offset.y + info.size.height) else null
    }
    return newestFullyVisible(cells, layout.viewportStartOffset, layout.viewportEndOffset)
}

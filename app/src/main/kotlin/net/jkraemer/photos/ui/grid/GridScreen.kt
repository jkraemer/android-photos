package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GridEntry
import net.jkraemer.photos.core.Headline
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.TimelineGrid
import net.jkraemer.photos.core.VisibleCell
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.formatDuration
import net.jkraemer.photos.core.newestFullyVisible
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.thumbnailSizePx
import net.jkraemer.photos.ui.CloudOffIcon
import net.jkraemer.photos.ui.StackIcon
import net.jkraemer.photos.ui.fadesUnderControls

/**
 * The items and grid entries the screen shows, built together so the grid
 * never indexes into a different list. [isFirst] marks the model the screen
 * opens with; [followBottom] says whether the grid should sit at the bottom.
 */
private class GridModel(
    val items: List<MediaItem>,
    val level: ZoomLevel,
    val grid: TimelineGrid,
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
 * grid, full width above the first entry. With the caller's controls
 * [controlsHeight] tall under the status bar, the floating date sits below
 * them and month labels fade out before reaching them.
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
    header: (@Composable () -> Unit)? = null,
) {
    val gridState = rememberLazyGridState()
    val currentAnchor by rememberUpdatedState(anchor)
    val pinchFocus = remember { mutableStateOf<PinchFocus?>(null) }
    // The reveal request last acted on. The first anchor counts as handled:
    // positioning the grid on first show already places it there.
    val handledReveal = remember { mutableIntStateOf(anchor.revealRequest) }
    // The lazy grid's index of the first entry: the header is the one item before it.
    val firstEntry = if (header != null) 1 else 0
    // Building entries walks the whole timeline, so it stays off the main thread.
    val model by produceState<GridModel?>(null, items, level, labels) {
        val previous = value
        // A grid at its very top showing its header stays there, though a short list also sits at its bottom.
        val atHeader = header != null && !gridState.canScrollBackward
        val followBottom = if (previous == null) currentAnchor.pinnedToBottom else !gridState.canScrollForward && !atHeader
        val grid = withContext(Dispatchers.Default) { TimelineGrid(items, level, labels.zone) }
        value = GridModel(items, level, grid, isFirst = previous == null, followBottom = followBottom)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        // A header shows before the entries exist, and with none, in the same
        // lazy grid throughout: it is never swapped out as they arrive.
        val current = model
        if (current == null && header == null) return@BoxWithConstraints
        // Layout follows the model's level, not the requested one: switching
        // columns before the new entries exist would scroll the old grid and
        // lose the position the new model is about to restore.
        val level = current?.level ?: level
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
        // The width the grid lays a cell out at (some get one pixel more), known
        // before layout so no cell's image waits for its constraints. Asking
        // for more would make Coil's memory cache reject a sampled thumbnail
        // smaller than that, and fetch it again.
        val imagePx = with(density) {
            (constraints.maxWidth - startPaddingPx - endPaddingPx - level.gapDp.dp.roundToPx() * (columns - 1)) / columns
        }

        LaunchedEffect(current) {
            if (current == null) return@LaunchedEffect
            positionGrid(gridState, current, firstEntry, currentAnchor, pinchFocus.value)
            pinchFocus.value = null
        }
        val onPinchStep by rememberUpdatedState { zoomIn: Boolean, focal: Offset ->
            val next = if (zoomIn) level.closer() else level.farther()
            // Before the entries exist there is no cell to keep under the fingers.
            if (current != null && next != level) {
                pinchFocus.value = cellUnder(gridState, current, firstEntry, startPaddingPx, focal)
                onLevelChange(next)
            }
        }

        val onTap by rememberUpdatedState { position: Offset ->
            if (current != null) cellAt(gridState, current, firstEntry, startPaddingPx, position)?.let { onOpen(current.items[it].id) }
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
            horizontalArrangement = Arrangement.spacedBy(level.gapDp.dp),
            verticalArrangement = Arrangement.spacedBy(level.gapDp.dp),
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoom { zoomIn, focal -> onPinchStep(zoomIn, focal) }
                // One detector for all cells: a clickable per cell made each new
                // row slow to compose. Scrolling and pinching consume their
                // pointers, which cancels the tap.
                .pointerInput(Unit) { detectTapGestures(onTap = { onTap(it) }) }
                .testTag("grid"),
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
            }
            // A header is a near-empty row: it still starts its month on
            // a new row, while its label floats over the photos below it and
            // sticks to the top until the next header takes over. The row is
            // 1dp, not 0: on the device a zero-height item draws the label's
            // backing but not its text. The cells
            // between two headers form one run, so the grid's item indices stay
            // those of the entries, after [firstEntry].
            if (current == null) return@LazyVerticalGrid
            val entries = current.grid.entries
            var start = 0
            while (start < entries.size) {
                val entry = entries[start]
                if (entry is GridEntry.Header) {
                    stickyHeader(key = "h-${current.items[entry.firstItemIndex].id.key}", contentType = GridEntry.Header::class) {
                        Box(Modifier.fillMaxWidth().height(1.dp).zIndex(1f).wrapContentHeight(Alignment.Top, unbounded = true)) {
                            HeaderLabel(
                                labels.header(level, current.items[entry.firstItemIndex])!!,
                                if (controlsHeight > 0.dp) Modifier.fadesUnderControls(controlsHeight) else Modifier,
                            )
                        }
                    }
                    start++
                    continue
                }
                val first = start
                while (start < entries.size && entries[start] is GridEntry.Cell) start++
                items(
                    count = start - first,
                    key = { current.items[(entries[first + it] as GridEntry.Cell).itemIndex].id.key },
                    contentType = { GridEntry.Cell::class },
                ) { offset ->
                    val item = current.items[(entries[first + offset] as GridEntry.Cell).itemIndex]
                    Cell(item, level, thumbnailPx, imagePx, onClick = { onOpen(item.id) })
                }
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

/** A month headline; its half-transparent backing keeps it readable over the photos. */
@Composable
private fun HeaderLabel(headline: Headline, modifier: Modifier = Modifier) {
    Box(modifier.padding(start = 4.dp, top = 4.dp)) {
        Text(
            buildAnnotatedString {
                append(headline.name)
                headline.year?.let {
                    append(" ")
                    withStyle(SpanStyle(color = Color.LightGray)) { append(it) }
                }
            },
            Modifier
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
        )
    }
}

@Composable
private fun Cell(item: MediaItem, level: ZoomLevel, thumbnailPx: Int, imagePx: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .aspectRatio(1f)
            .background(Color.DarkGray)
            // Touches reach the grid's one tap detector; this opens the cell for accessibility services.
            .semantics(mergeDescendants = true) {
                role = Role.Image
                onClick { onClick(); true }
            }
            .testTag("cell-${item.id.key}"),
    ) {
        val context = LocalPlatformContext.current
        val sources = LocalMediaSources.current
        val request = remember(item, thumbnailPx, imagePx, sources) {
            ImageRequest.Builder(context).data(sources.thumbnail(item, thumbnailPx)).size(imagePx).build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.kind == MediaKind.VIDEO && level.showsBadges) {
            Text(
                formatDuration(item.durationMs),
                Modifier.align(Alignment.BottomEnd).padding(4.dp),
                style = BADGE_TEXT,
            )
        }
        if (level.showsBadges) {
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
        }
    }
}

private val BADGE_TEXT = TextStyle(color = Color.White, fontSize = 12.sp, shadow = Shadow(Color.Black, blurRadius = 4f))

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
 * fingers after a pinch, or at the anchored item on first show. Entry
 * indices start at the grid's [firstEntry] item.
 */
private suspend fun positionGrid(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor, focus: PinchFocus?) {
    val entries = model.grid.entries
    if (model.followBottom) {
        state.scrollToItem(firstEntry + entries.lastIndex)
        return
    }
    if (focus != null && focus.itemIndex < model.items.size) {
        state.scrollToItem(firstEntry + model.grid.entryIndexOf(focus.itemIndex))
        state.scrollBy(-focus.offsetY.toFloat())
        return
    }
    if (!model.isFirst) return
    val anchorIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (anchorIndex >= 0) state.scrollToItem(firstEntry + model.grid.entryIndexOf(anchorIndex))
}

/** Brings an anchor set from outside (e.g. the item last viewed in detail) on screen if it is not. */
private suspend fun revealAnchor(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor) {
    if (anchor.pinnedToBottom) {
        if (state.canScrollForward) state.scrollToItem(firstEntry + model.grid.entries.lastIndex)
        return
    }
    val itemIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (itemIndex < 0) return
    val entryIndex = firstEntry + model.grid.entryIndexOf(itemIndex)
    val layout = state.layoutInfo
    val info = layout.visibleItemsInfo.firstOrNull { it.index == entryIndex }
    val fullyVisible = info != null &&
        info.offset.y >= layout.viewportStartOffset &&
        info.offset.y + info.size.height <= layout.viewportEndOffset
    if (!fullyVisible) state.scrollToItem(entryIndex)
}

/** A cell on screen: its timeline item, its row's offset in the viewport, and its [bounds] in grid coordinates. */
private class LaidOutCell(val itemIndex: Int, val offsetY: Int, val bounds: Rect)

/** The cells on screen; [startPaddingPx] is the grid's content padding at its start edge. */
private fun laidOutCells(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int): List<LaidOutCell> {
    val layout = state.layoutInfo
    return layout.visibleItemsInfo.mapNotNull { info ->
        val cell = model.grid.entries.getOrNull(info.index - firstEntry) as? GridEntry.Cell ?: return@mapNotNull null
        // Item offsets start after the top and start content padding; the pointer's do not.
        val top = info.offset.y - layout.viewportStartOffset
        val left = info.offset.x + startPaddingPx
        val bounds = Rect(Offset(left.toFloat(), top.toFloat()), Size(info.size.width.toFloat(), info.size.height.toFloat()))
        LaidOutCell(cell.itemIndex, info.offset.y, bounds)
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

private fun newestVisibleItem(state: LazyGridState, model: GridModel, firstEntry: Int): Int? {
    val layout = state.layoutInfo
    val cells = layout.visibleItemsInfo.mapNotNull { info ->
        (model.grid.entries.getOrNull(info.index - firstEntry) as? GridEntry.Cell)?.let {
            VisibleCell(it.itemIndex, info.offset.y, info.offset.y + info.size.height)
        }
    }
    return newestFullyVisible(cells, layout.viewportStartOffset, layout.viewportEndOffset)
}

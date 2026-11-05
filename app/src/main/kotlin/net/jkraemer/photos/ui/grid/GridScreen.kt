package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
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
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.CellSpan
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GridEntry
import net.jkraemer.photos.core.GridLine
import net.jkraemer.photos.core.GridRows
import net.jkraemer.photos.core.Headline
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.SquareCrop
import net.jkraemer.photos.core.TimelineGrid
import net.jkraemer.photos.core.VisibleCell
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.cellSpans
import net.jkraemer.photos.core.squareCrop
import net.jkraemer.photos.core.formatDuration
import net.jkraemer.photos.core.newestFullyVisible
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.thumbnailSizePx
import net.jkraemer.photos.ui.CloudOffIcon
import net.jkraemer.photos.ui.StackIcon
import net.jkraemer.photos.ui.fadesUnderControls

/**
 * The items and grid entries the screen shows, built together so the grid
 * never indexes into a different list. [isFirst] marks the timeline the
 * screen opens with; [followBottom] says whether the grid should sit at the
 * bottom. [rows] are built ahead for the width last measured.
 */
private class GridTimeline(
    val items: List<MediaItem>,
    val level: ZoomLevel,
    val grid: TimelineGrid,
    val rows: GridRows,
    val isFirst: Boolean,
    val followBottom: Boolean,
)

/**
 * A [timeline] in the [rows] the grid lays out at its current width.
 * [isFirst] and [followBottom] are the timeline's, except when only the width
 * changed; [kept] is the top row to keep in view when the columns changed.
 */
private class GridModel(
    val timeline: GridTimeline,
    val rows: GridRows,
    val isFirst: Boolean,
    val followBottom: Boolean,
    val kept: KeptPosition?,
) {
    val items: List<MediaItem> get() = timeline.items
    val level: ZoomLevel get() = timeline.level
}

/** The model the grid last showed, for laying out the next one. */
private class ShownModel(var model: GridModel? = null)

/**
 * An item and its row's offset in the viewport, to restore when the lines
 * change: the cell under a pinch, or else (any change of the columns into,
 * out of or within drawn rows that is not a pinch, or a pinch with no cell
 * under the fingers) the top row's first item.
 */
private class KeptPosition(val itemIndex: Int, val offsetY: Int)

/**
 * Whether the level draws each row as one canvas. At 15 columns a cell per
 * item made the grid compose some 15 small UI trees for every row scrolling
 * in, which kept a fling from keeping up; a drawn row has no node per cell,
 * so TalkBack users open photos at 3 or 5 columns.
 */
private val ZoomLevel.drawsRows: Boolean get() = this == ZoomLevel.SMALL

/** Items per lazy grid line in a grid [widthDp] wide: a drawn row's columns, else one cell. */
private fun ZoomLevel.perLine(widthDp: Float, smallestWidthDp: Float): Int =
    if (drawsRows) columnCount(widthDp, smallestWidthDp) else 1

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
    val keptPosition = remember { mutableStateOf<KeptPosition?>(null) }
    // The reveal request last acted on. The first anchor counts as handled:
    // positioning the grid on first show already places it there.
    val handledReveal = remember { mutableIntStateOf(anchor.revealRequest) }
    // The lazy grid's index of the first line: the header is the one item before it.
    val firstEntry = if (header != null) 1 else 0
    val smallestWidthDp = LocalConfiguration.current.smallestScreenWidthDp.toFloat()
    // The width last laid out at. A section kept composed but out of layout
    // never measures the grid, yet builds its timeline here all the same.
    val measuredWidthDp = remember { mutableFloatStateOf(0f) }
    // A grid at its very top showing its header stays there, though a short list also sits at its bottom.
    val followsBottom = { !gridState.canScrollForward && !(header != null && !gridState.canScrollBackward) }
    // Building entries walks the whole timeline, so it stays off the main thread.
    val timeline by produceState<GridTimeline?>(null, items, level, labels) {
        val previous = value
        val followBottom = if (previous == null) currentAnchor.pinnedToBottom else followsBottom()
        val perLine = level.perLine(measuredWidthDp.floatValue, smallestWidthDp)
        value = withContext(Dispatchers.Default) {
            val grid = TimelineGrid(items, level, labels.zone)
            GridTimeline(items, level, grid, GridRows(grid, perLine), isFirst = previous == null, followBottom = followBottom)
        }
    }
    val shown = remember { ShownModel() }

    BoxWithConstraints(modifier.fillMaxSize()) {
        SideEffect { measuredWidthDp.floatValue = maxWidth.value }
        // Layout follows the timeline's level, not the requested one: switching
        // columns before the new entries exist would scroll the old grid and
        // lose the position the new model is about to restore.
        val level = timeline?.level ?: level
        val perLine = level.perLine(maxWidth.value, smallestWidthDp)
        val current = timeline?.let { built ->
            remember(built, perLine) {
                // Reads the grid's last layout once, without recomposing as it scrolls.
                Snapshot.withoutReadObservation { layOut(built, perLine, shown.model, gridState, firstEntry, followsBottom) }
            }
        }
        SideEffect { shown.model = current }
        // A header shows before the entries exist, and with none, in the same
        // lazy grid throughout: it is never swapped out as they arrive.
        if (current == null && header == null) return@BoxWithConstraints
        if (current != null && current.items.isEmpty() && header == null) {
            Text("No photos yet", Modifier.align(Alignment.Center).testTag("empty"), color = Color.Gray)
            return@BoxWithConstraints
        }
        val drawsRows = current != null && level.drawsRows
        val columns = level.columnCount(maxWidth.value, smallestWidthDp)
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
        val gapPx = with(density) { level.gapDp.dp.roundToPx() }
        val spans = remember(constraints.maxWidth, startPaddingPx, endPaddingPx, columns, gapPx) {
            cellSpans(constraints.maxWidth - startPaddingPx - endPaddingPx, columns, gapPx)
        }
        // The width the grid lays its narrowest cells out at (some get one pixel
        // more), known before layout so no cell's image waits for its
        // constraints. Asking for more would make Coil's memory cache reject a
        // sampled thumbnail smaller than that, and fetch it again.
        val imagePx = spans.last().width

        LaunchedEffect(current) {
            if (current == null) return@LaunchedEffect
            positionGrid(gridState, current, firstEntry, currentAnchor, keptPosition.value ?: current.kept)
            keptPosition.value = null
        }
        val onPinchStep by rememberUpdatedState { zoomIn: Boolean, focal: Offset ->
            val next = if (zoomIn) level.closer() else level.farther()
            // Before the entries exist there is no cell to keep under the fingers.
            if (current != null && next != level) {
                keptPosition.value = cellUnder(gridState, current, firstEntry, startPaddingPx, spans, focal)
                onLevelChange(next)
            }
        }

        val onTap by rememberUpdatedState { down: Offset, up: Offset ->
            if (current != null) {
                val cell = cellAt(gridState, current, firstEntry, startPaddingPx, spans, down)
                // A tap that slid onto a neighbour within the slop opens neither.
                if (cell != null && cell == cellAt(gridState, current, firstEntry, startPaddingPx, spans, up)) onOpen(current.items[cell].id)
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
            horizontalArrangement = Arrangement.spacedBy(level.gapDp.dp),
            verticalArrangement = Arrangement.spacedBy(level.gapDp.dp),
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoom { zoomIn, focal -> onPinchStep(zoomIn, focal) }
                // One detector for all cells: a clickable per cell made each new
                // row slow to compose.
                .taps { down, up -> onTap(down, up) }
                .testTag("grid"),
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
            }
            // A header is a near-empty row: it still starts its month on
            // a new row, while its label floats over the photos below it and
            // sticks to the top until the next header takes over. The row is
            // 1dp, not 0: on the device a zero-height item draws the label's
            // backing but not its text. The lines
            // between two headers form one run, so the grid's item indices stay
            // those of the lines, after [firstEntry]. A line is one cell, or a
            // whole drawn row at a level that draws rows.
            if (current == null) return@LazyVerticalGrid
            val lines = current.rows.lines
            var start = 0
            while (start < lines.size) {
                val line = lines[start]
                if (line is GridLine.Header) {
                    stickyHeader(key = "h-${current.items[line.firstItemIndex].id.key}", contentType = GridLine.Header::class) {
                        Box(Modifier.fillMaxWidth().height(1.dp).zIndex(1f).wrapContentHeight(Alignment.Top, unbounded = true)) {
                            HeaderLabel(
                                labels.header(level, current.items[line.firstItemIndex])!!,
                                if (controlsHeight > 0.dp) Modifier.fadesUnderControls(controlsHeight) else Modifier,
                            )
                        }
                    }
                    start++
                    continue
                }
                val first = start
                while (start < lines.size && lines[start] is GridLine.Row) start++
                val rowAt = { offset: Int -> lines[first + offset] as GridLine.Row }
                if (drawsRows) {
                    items(
                        count = start - first,
                        key = { current.items[rowAt(it).firstItemIndex].id.key },
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = { GridLine.Row::class },
                    ) { offset ->
                        val row = rowAt(offset)
                        ThumbnailRow(
                            current.items.subList(row.firstItemIndex, row.lastItemIndex + 1), spans, thumbnailPx, imagePx,
                            Modifier.testTag("row-${current.items[row.firstItemIndex].id.key}"),
                        )
                    }
                } else {
                    items(
                        count = start - first,
                        key = { current.items[rowAt(it).firstItemIndex].id.key },
                        contentType = { GridEntry.Cell::class },
                    ) { offset ->
                        val item = current.items[rowAt(offset).firstItemIndex]
                        Cell(item, level, thumbnailPx, imagePx, onClick = { onOpen(item.id) })
                    }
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
                append(" ")
                withStyle(SpanStyle(color = Color.LightGray)) { append(headline.year) }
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
            thumbnailRequest(context, sources, item, thumbnailPx, imagePx).build()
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

/**
 * A cell's thumbnail request: MediaStore's (or the server's) thumbnail at
 * [thumbnailPx], the cache key's size, asked for at the [imagePx] the cell is
 * laid out at. Scale and precision are what AsyncImage fills in for a cropped
 * image, so a drawn row's request finds the same memory-cache entries.
 */
private fun thumbnailRequest(context: PlatformContext, sources: MediaSources, item: MediaItem, thumbnailPx: Int, imagePx: Int) =
    ImageRequest.Builder(context)
        .data(sources.thumbnail(item, thumbnailPx))
        .size(imagePx)
        .scale(Scale.FILL)
        .precision(Precision.INEXACT)

/**
 * A row of [items] drawn as one canvas, each thumbnail cropped to its square
 * of [spans] over a dark grey placeholder until it arrives.
 */
@Composable
private fun ThumbnailRow(items: List<MediaItem>, spans: List<CellSpan>, thumbnailPx: Int, imagePx: Int, modifier: Modifier = Modifier) {
    val context = LocalPlatformContext.current
    val sources = LocalMediaSources.current
    val thumbnails = remember(items, thumbnailPx, imagePx, sources, context) {
        RowThumbnails(items.size, context) { column -> thumbnailRequest(context, sources, items[column], thumbnailPx, imagePx) }
    }
    // The first cells are the widest, and set the row's height as they do a lazy grid line's.
    val height = with(LocalDensity.current) { spans.first().width.toDp() }
    Canvas(modifier.fillMaxWidth().height(height)) {
        for (column in items.indices) {
            val span = spans[column]
            val painter = thumbnails[column]
            if (painter == null) {
                drawRect(Color.DarkGray, Offset(span.left.toFloat(), 0f), Size(span.width.toFloat(), span.width.toFloat()))
            } else {
                drawCropped(painter, span.left.toFloat(), span.width.toFloat())
            }
        }
    }
}

/** Draws [painter] scaled to fill the [side]-wide square at [left], centred and cropped like [ContentScale.Crop]. */
private fun DrawScope.drawCropped(painter: Painter, left: Float, side: Float) {
    val intrinsic = painter.intrinsicSize
    // An image without a size of its own fills the square.
    val crop = if (intrinsic.isUnspecified || intrinsic.minDimension <= 0f) {
        SquareCrop(0f, 0f, side, side)
    } else {
        squareCrop(intrinsic.width, intrinsic.height, side)
    }
    clipRect(left, 0f, left + side, side) {
        translate(left + crop.left, crop.top) {
            with(painter) { draw(Size(crop.width, crop.height)) }
        }
    }
}

/**
 * A drawn row's thumbnails, requested while the row is composed and cancelled
 * when it leaves. Enqueued on the main thread, a memory-cache hit arrives
 * before the row first draws, so a row scrolling back in shows no placeholder.
 */
private class RowThumbnails(
    private val count: Int,
    private val context: PlatformContext,
    private val request: (column: Int) -> ImageRequest.Builder,
) : RememberObserver {
    private val painters = mutableStateListOf<Painter?>().apply { repeat(count) { add(null) } }
    private var loads: List<Disposable> = emptyList()

    operator fun get(column: Int): Painter? = painters[column]

    override fun onRemembered() {
        val imageLoader = SingletonImageLoader.get(context)
        loads = List(count) { column ->
            imageLoader.enqueue(request(column).target(onSuccess = { painters[column] = it.asPainter(context) }).build())
        }
    }

    override fun onForgotten() = loads.forEach { it.dispose() }

    override fun onAbandoned() = Unit
}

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
 * [timeline] in lines of [perLine] items, after [shown]. When only the width
 * changed, the grid has stayed where it was since the timeline was built, so
 * whether it follows the bottom is read anew ([followsBottom]). Other lines
 * put the lazy grid's index at another time, so with the same items the top
 * row's first item is kept in view.
 */
private fun layOut(
    timeline: GridTimeline,
    perLine: Int,
    shown: GridModel?,
    state: LazyGridState,
    firstEntry: Int,
    followsBottom: () -> Boolean,
): GridModel {
    val rows = if (timeline.rows.columns == perLine) timeline.rows else GridRows(timeline.grid, perLine)
    val widthOnly = shown?.timeline === timeline
    val kept = if (shown != null && shown.rows.columns != perLine && shown.items == timeline.items) topRow(state, shown, firstEntry) else null
    return GridModel(
        timeline,
        rows,
        isFirst = timeline.isFirst && !widthOnly,
        followBottom = if (widthOnly) followsBottom() else timeline.followBottom,
        kept = kept,
    )
}

/**
 * Puts the grid where [model] says: following the bottom, back under the
 * fingers after a pinch, or at the anchored item on first show. Entry
 * indices start at the grid's [firstEntry] item.
 */
private suspend fun positionGrid(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor, kept: KeptPosition?) {
    if (model.followBottom) {
        state.scrollToItem(firstEntry + model.rows.lines.lastIndex)
        return
    }
    if (kept != null && kept.itemIndex < model.items.size) {
        state.scrollToItem(firstEntry + model.rows.lineIndexOf(kept.itemIndex))
        state.scrollBy(-kept.offsetY.toFloat())
        return
    }
    if (!model.isFirst) return
    val anchorIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (anchorIndex >= 0) state.scrollToItem(firstEntry + model.rows.lineIndexOf(anchorIndex))
}

/** Brings an anchor set from outside (e.g. the item last viewed in detail) on screen if it is not. */
private suspend fun revealAnchor(state: LazyGridState, model: GridModel, firstEntry: Int, anchor: GridAnchor) {
    if (anchor.pinnedToBottom) {
        if (state.canScrollForward) state.scrollToItem(firstEntry + model.rows.lines.lastIndex)
        return
    }
    val itemIndex = model.items.indexOfFirst { it.id == anchor.itemId }
    if (itemIndex < 0) return
    val lineIndex = firstEntry + model.rows.lineIndexOf(itemIndex)
    val layout = state.layoutInfo
    val info = layout.visibleItemsInfo.firstOrNull { it.index == lineIndex }
    val fullyVisible = info != null &&
        info.offset.y >= layout.viewportStartOffset &&
        info.offset.y + info.size.height <= layout.viewportEndOffset
    if (!fullyVisible) state.scrollToItem(lineIndex)
}

/** A cell on screen: its timeline item, its row's offset in the viewport, and its [bounds] in grid coordinates. */
private class LaidOutCell(val itemIndex: Int, val offsetY: Int, val bounds: Rect)

/**
 * The cells on screen; [startPaddingPx] is the grid's content padding at its
 * start edge. A drawn row's cells lie at its [spans]; any other line is one cell.
 */
private fun laidOutCells(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int, spans: List<CellSpan>): List<LaidOutCell> {
    val layout = state.layoutInfo
    val drawsRows = model.level.drawsRows
    return layout.visibleItemsInfo.flatMap { info ->
        val row = model.rows.lines.getOrNull(info.index - firstEntry) as? GridLine.Row ?: return@flatMap emptyList()
        // Item offsets start after the top and start content padding; the pointer's do not.
        val top = (info.offset.y - layout.viewportStartOffset).toFloat()
        val left = (info.offset.x + startPaddingPx).toFloat()
        if (drawsRows) {
            (0 until row.count).map { column ->
                val span = spans[column]
                val bounds = Rect(Offset(left + span.left, top), Size(span.width.toFloat(), span.width.toFloat()))
                LaidOutCell(row.firstItemIndex + column, info.offset.y, bounds)
            }
        } else {
            listOf(LaidOutCell(row.firstItemIndex, info.offset.y, Rect(Offset(left, top), Size(info.size.width.toFloat(), info.size.height.toFloat()))))
        }
    }
}

/** The laid-out cell nearest to [focal] (in grid coordinates), with its row offset. */
private fun cellUnder(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int, spans: List<CellSpan>, focal: Offset): KeptPosition? =
    laidOutCells(state, model, firstEntry, startPaddingPx, spans)
        .minByOrNull { (it.bounds.center - focal).getDistanceSquared() }
        ?.let { KeptPosition(it.itemIndex, it.offsetY) }

/** The timeline index of the cell at [position] (in grid coordinates); null over a gap, header or padding. */
private fun cellAt(state: LazyGridState, model: GridModel, firstEntry: Int, startPaddingPx: Int, spans: List<CellSpan>, position: Offset): Int? =
    laidOutCells(state, model, firstEntry, startPaddingPx, spans).firstOrNull { position in it.bounds }?.itemIndex

/** The first item of the topmost row on screen, with its row offset. */
private fun topRow(state: LazyGridState, model: GridModel, firstEntry: Int): KeptPosition? =
    state.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
        (model.rows.lines.getOrNull(info.index - firstEntry) as? GridLine.Row)?.let { KeptPosition(it.firstItemIndex, info.offset.y) }
    }

/** The newest item in a fully visible line; a line's newest item is its last. */
private fun newestVisibleItem(state: LazyGridState, model: GridModel, firstEntry: Int): Int? {
    val layout = state.layoutInfo
    val cells = layout.visibleItemsInfo.mapNotNull { info ->
        (model.rows.lines.getOrNull(info.index - firstEntry) as? GridLine.Row)?.let {
            VisibleCell(it.lastItemIndex, info.offset.y, info.offset.y + info.size.height)
        }
    }
    return newestFullyVisible(cells, layout.viewportStartOffset, layout.viewportEndOffset)
}

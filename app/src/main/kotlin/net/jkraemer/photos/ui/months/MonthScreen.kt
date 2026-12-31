package net.jkraemer.photos.ui.months

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Month
import net.jkraemer.photos.core.PhotoCheck
import net.jkraemer.photos.core.Tile
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.capturedAt
import net.jkraemer.photos.core.collageRows
import net.jkraemer.photos.core.monthsOf
import net.jkraemer.photos.core.pickMonth
import net.jkraemer.photos.core.rowHeightFraction
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.ui.grid.BADGE_TEXT
import net.jkraemer.photos.ui.grid.pinchToZoom
import net.jkraemer.photos.ui.grid.taps

private val SIDE_PADDING = 16.dp
private val GAP = 4.dp
private val CORNER = RoundedCornerShape(12.dp)
private val DAY_TEXT = BADGE_TEXT.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)

/**
 * A month's picks laid out in [rows], with what they were picked from: [month]
 * and the version of the checks (as [MonthViewCache.versionOf] counts them) as
 * last seen, and the [relevantChecks] among them, which with the month's items
 * decide the picks. It holds the version, not the checks: every refinement
 * makes a new map of all checks, and a cached collage would keep its own.
 */
internal class MonthCollage(
    val month: Month,
    val checksVersion: Int,
    val relevantChecks: Map<MediaId, PhotoCheck>,
    val picks: List<MediaItem>,
) {
    val rows: List<List<Tile>> = collageRows(picks.map { it.facts?.ratio })

    /** The lazy list's content type: collages of one shape compose alike. */
    val shape: List<List<Int>> = rows.map { row -> row.map { it.span } }

    fun isFor(month: Month, checksVersion: Int) = this.month === month && this.checksVersion == checksVersion
}

/**
 * What the month view last worked out: the months of a timeline and each
 * month's collage. Held above the view, it outlives the view's leaving
 * composition at a change of zoom level, so the months seen before show their
 * picks at once when it comes back.
 */
class MonthViewCache internal constructor() {
    private var months: Pair<Timeline, List<Month>>? = null
    private val collages = mutableStateMapOf<YearMonth, MonthCollage>()
    private var latestChecks: Map<MediaId, PhotoCheck>? = null
    private var checksVersion = 0

    /** A number for [checks], counted up whenever they are not the ones asked about last; only those are held. */
    internal fun versionOf(checks: Map<MediaId, PhotoCheck>): Int {
        if (checks !== latestChecks) {
            latestChecks = checks
            checksVersion++
        }
        return checksVersion
    }

    /** The months worked out for [timeline], if they were. */
    internal fun monthsOf(timeline: Timeline): List<Month>? = months?.takeIf { it.first === timeline }?.second

    internal fun keep(timeline: Timeline, months: List<Month>) {
        this.months = timeline to months
    }

    internal operator fun get(month: YearMonth): MonthCollage? = collages[month]

    internal operator fun set(month: YearMonth, collage: MonthCollage) {
        collages[month] = collage
    }
}

/** A [MonthViewCache] for as long as the caller stays composed. */
@Composable
fun rememberMonthViewCache(): MonthViewCache = remember { MonthViewCache() }

/**
 * [month]'s collage for [checks] in their [checksVersion]: [known] seen anew
 * when the month's items and the checks of them are unchanged, picked afresh
 * otherwise. Walks the month's items, so it runs off the main thread.
 */
private fun collageOf(
    month: Month,
    checks: Map<MediaId, PhotoCheck>,
    checksVersion: Int,
    zone: ZoneId,
    known: MonthCollage?,
): MonthCollage {
    val relevant = month.items.mapNotNull { item -> checks[item.id]?.let { item.id to it } }.toMap()
    val picks = if (known != null && known.month.items == month.items && known.relevantChecks == relevant) {
        known.picks
    } else {
        pickMonth(month, relevant, zone)
    }
    return MonthCollage(month, checksVersion, relevant, picks)
}

/**
 * The Library's farthest level: per month of [timeline] a heading and a
 * collage of a few varied photos, each tile with its day of the month. It
 * opens at [initialMonth], or with the newest month at the bottom. The list
 * is laid out from the bottom, so collages that change height as their picks
 * arrive or change keep the month at the bottom of the screen where it is.
 * [onShown] hears of each month each time it comes on screen and once per
 * change of its picks while there;
 * spreading two fingers asks [onPinchIn] for the month under them. What it
 * works out is kept in [cache].
 */
@Composable
fun MonthScreen(
    timeline: Timeline,
    checks: Map<MediaId, PhotoCheck>,
    labels: DateLabels,
    onShown: (Month, List<MediaItem>) -> Unit,
    onOpen: (MediaId) -> Unit,
    onPinchIn: (YearMonth) -> Unit,
    initialMonth: YearMonth?,
    modifier: Modifier = Modifier,
    cache: MonthViewCache = rememberMonthViewCache(),
) {
    // Newest first, the list's bottom; a month without photos has nothing to pick.
    val months by produceState(cache.monthsOf(timeline), timeline) {
        value = cache.monthsOf(timeline) ?: withContext(Dispatchers.Default) {
            monthsOf(timeline.items, timeline.zone).filter { month -> month.items.any { it.kind == MediaKind.IMAGE } }.reversed()
        }.also { cache.keep(timeline, it) }
    }
    val shownMonths = months ?: return
    val byKey = remember(shownMonths) { shownMonths.associateBy { it.yearMonth.toString() } }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialMonth?.let { wanted -> shownMonths.indexOfFirst { it.yearMonth == wanted } }
            ?.takeIf { it >= 0 } ?: 0,
    )

    val currentByKey by rememberUpdatedState(byKey)
    val checksVersion = remember(checks) { cache.versionOf(checks) }
    // Read through one state: the list may keep compositions of months gone off screen for reuse,
    // and one capturing the checks would hold on to that map.
    val currentChecks by rememberUpdatedState(checks to checksVersion)
    val reportShown by rememberUpdatedState(onShown)
    LaunchedEffect(listState) {
        val reported = HashMap<YearMonth, Pair<Month, List<MediaItem>>>()
        snapshotFlow {
            // Each month on screen, with its picks once they are worked out for the current checks.
            listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                val month = currentByKey[info.key] ?: return@mapNotNull null
                month to cache[month.yearMonth]?.takeIf { it.isFor(month, currentChecks.second) }?.picks
            }
        }.collect { visible ->
            // A month gone off screen is reported again when it comes back: its refinement may have been dropped.
            reported.keys.retainAll(visible.mapTo(HashSet()) { it.first.yearMonth })
            for ((month, picks) in visible) {
                if (picks == null || reported[month.yearMonth] == month to picks) continue
                reported[month.yearMonth] = month to picks
                reportShown(month, picks)
            }
        }
    }
    val onPinchStep by rememberUpdatedState { zoomIn: Boolean, focal: Offset ->
        if (zoomIn) monthUnder(listState, focal.y)?.let { currentByKey[it] }?.let { onPinchIn(it.yearMonth) }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val bars = WindowInsets.systemBars.asPaddingValues()
        val layoutDirection = LocalLayoutDirection.current
        val collageWidth = maxWidth - SIDE_PADDING * 2 -
            bars.calculateStartPadding(layoutDirection) - bars.calculateEndPadding(layoutDirection)
        LazyColumn(
            state = listState,
            reverseLayout = true,
            contentPadding = PaddingValues(
                start = bars.calculateStartPadding(layoutDirection) + SIDE_PADDING,
                end = bars.calculateEndPadding(layoutDirection) + SIDE_PADDING,
                top = bars.calculateTopPadding(),
                bottom = bars.calculateBottomPadding(),
            ),
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoom { zoomIn, focal -> onPinchStep(zoomIn, focal) }
                .testTag("months"),
        ) {
            items(
                shownMonths,
                key = { it.yearMonth.toString() },
                contentType = { cache[it.yearMonth]?.shape ?: "placeholder" },
            ) { month ->
                LaunchedEffect(month, checksVersion) {
                    val (latest, version) = currentChecks
                    val known = cache[month.yearMonth]
                    if (known?.isFor(month, version) == true) return@LaunchedEffect
                    cache[month.yearMonth] = withContext(Dispatchers.Default) { collageOf(month, latest, version, timeline.zone, known) }
                }
                MonthItem(month, cache[month.yearMonth], labels, timeline.zone, collageWidth, onOpen)
            }
        }
    }
}

/** The key of the month whose item spans [y] in the list's own coordinates, laid out from the bottom. */
private fun monthUnder(state: LazyListState, y: Float): String? {
    val info = state.layoutInfo
    return info.visibleItemsInfo.firstOrNull { item ->
        val bottom = info.viewportSize.height - (item.offset - info.viewportStartOffset)
        y < bottom && y >= bottom - item.size
    }?.key as? String
}

/** A month's heading over its collage, or over a grey placeholder until its first picks exist. */
@Composable
private fun MonthItem(
    month: Month,
    collage: MonthCollage?,
    labels: DateLabels,
    zone: ZoneId,
    collageWidth: Dp,
    onOpen: (MediaId) -> Unit,
) {
    val key = month.yearMonth.toString()
    Column(Modifier.fillMaxWidth().testTag("month-$key")) {
        Text(
            labels.monthHeading(month.yearMonth),
            Modifier.padding(top = 24.dp, bottom = 8.dp).testTag("heading-$key"),
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        if (collage == null) {
            // As tall as a row of thirds, the smallest collage.
            Box(Modifier.fillMaxWidth().height(collageWidth * rowHeightFraction(2)).clip(CORNER).background(Color.DarkGray))
        } else {
            Collage(collage, zone, collageWidth, onOpen)
        }
    }
}

@Composable
private fun Collage(collage: MonthCollage, zone: ZoneId, collageWidth: Dp, onOpen: (MediaId) -> Unit) {
    val density = LocalDensity.current
    Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
        for (row in collage.rows) {
            val tilesWidth = collageWidth - GAP * (row.size - 1)
            Row(
                Modifier.fillMaxWidth().height(tilesWidth * rowHeightFraction(row.first().span)),
                horizontalArrangement = Arrangement.spacedBy(GAP),
            ) {
                for (tile in row) {
                    val sizePx = with(density) { (tilesWidth * tile.span / 6f).roundToPx() }
                    CollageTile(collage.picks[tile.itemIndex], zone, sizePx, onOpen, Modifier.weight(tile.span.toFloat()).fillMaxHeight())
                }
            }
        }
    }
}

/** One pick, cropped to fill its tile, with its day of the month in the top-left corner. */
@Composable
private fun CollageTile(item: MediaItem, zone: ZoneId, sizePx: Int, onOpen: (MediaId) -> Unit, modifier: Modifier) {
    val sources = LocalMediaSources.current
    val model = remember(item, sizePx, sources) { sources.collageTile(item, sizePx) }
    val open by rememberUpdatedState { onOpen(item.id) }
    Box(
        modifier
            .clip(CORNER)
            .background(Color.DarkGray)
            // The list scrolls only vertically; the tap detector keeps a sideways drag from opening the photo.
            .taps(onTap = { _, _ -> open() })
            .semantics(mergeDescendants = true) {
                role = Role.Image
                onClick { open(); true }
            }
            .testTag("tile-${item.id.key}"),
    ) {
        AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Text(
            item.capturedAt(zone).dayOfMonth.toString(),
            Modifier.padding(start = 10.dp, top = 6.dp).testTag("day-${item.id.key}"),
            style = DAY_TEXT,
        )
    }
}

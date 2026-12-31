package net.jkraemer.photos.ui.albums

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.jkraemer.photos.GridAnchor
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.ZoomLevel
import net.jkraemer.photos.core.mediaStoreId
import net.jkraemer.photos.core.nextCover
import net.jkraemer.photos.media.LocalMediaSources
import net.jkraemer.photos.media.MediaSources
import net.jkraemer.photos.media.TextRecognizer
import net.jkraemer.photos.ui.detail.DetailActions
import net.jkraemer.photos.ui.SelectionBars
import net.jkraemer.photos.ui.fadesUnderControls
import net.jkraemer.photos.ui.detail.DetailScreen
import net.jkraemer.photos.ui.detail.InfoSource
import net.jkraemer.photos.ui.grid.GridScreen

private const val COVER_INTERVAL_MS = 2_000L
private const val COVER_CROSSFADE_MS = 400

/** The cover's height for its width, as in the iPhone's album view. */
private const val COVER_HEIGHT_PER_WIDTH = 1.2f

/** The back button's row under the status bar: the button and its padding above and below. */
private val CONTROLS_HEIGHT = 64.dp

/**
 * One album: its cover with name and item count, then its [items] in the
 * timeline grid (all of it at [level], [anchor] as in the Library), and the
 * detail view over them while [openItemId] is set. Albums are the server's,
 * so the detail view offers no trash, and a selection ([selected], started by
 * [onLongPress]) is shared but never deleted; back ends it before leaving the
 * album. The cover moves on through [coverCandidates] every 2 s while the
 * screen is shown and no photo is open.
 * Not [shown] while another section is, it neither handles back nor turns its cover.
 */
@Composable
fun AlbumScreen(
    album: ImmichAlbum,
    items: List<MediaItem>?,
    level: ZoomLevel,
    labels: DateLabels,
    anchor: GridAnchor,
    onAnchorChange: (GridAnchor) -> Unit,
    onLevelChange: (ZoomLevel) -> Unit,
    openItemId: MediaId?,
    onOpen: (MediaId) -> Unit,
    onCloseItem: (lastViewedId: MediaId?) -> Unit,
    actions: DetailActions,
    info: InfoSource,
    text: TextRecognizer,
    locationGranted: Boolean,
    coverCandidates: List<MediaId>,
    onBack: () -> Unit,
    selected: Set<MediaId>?,
    onLongPress: (MediaId) -> Unit,
    onEndSelection: () -> Unit,
    onShareSelection: () -> Unit,
    shareProgress: Pair<Int, Int>?,
    shown: Boolean = true,
) {
    var cover by remember(album.id) { mutableStateOf<MediaId?>(album.coverAssetId?.let { MediaId.Remote(it) }) }
    val candidates by rememberUpdatedState(coverCandidates)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val rotating = shown && openItemId == null && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(album.id, rotating) {
        if (!rotating) return@LaunchedEffect
        while (true) {
            delay(COVER_INTERVAL_MS)
            cover = nextCover(candidates, cover) ?: cover
        }
    }
    val sources = LocalMediaSources.current
    val hero: @Composable () -> Unit = { AlbumHero(album, cover, coverModel = { coverModel(it, album, items, sources) }) }
    val albumActions = remember(actions) { object : DetailActions by actions {
        override val trash: ((MediaItem) -> Unit)? = null
    } }

    BackHandler(enabled = shown, onBack = onBack)
    // Composed after the album's handler, so back ends a selection first.
    BackHandler(enabled = shown && selected != null, onBack = onEndSelection)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Shown before the items are known too, so the cover stays in place as they arrive.
        GridScreen(
            items.orEmpty(), level, labels, anchor, onAnchorChange, onLevelChange, onOpen,
            controlsHeight = CONTROLS_HEIGHT, selected = selected, onLongPress = onLongPress, header = hero,
        )
        if (selected != null) {
            // The selection's close button takes the back button's place.
            SelectionBars(
                selected.size,
                onEnd = onEndSelection,
                onShare = onShareSelection,
                onDelete = null,
                deleteBlockedByStack = false,
                shareProgress = shareProgress,
            )
        } else if (openItemId == null) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
        }
        if (openItemId != null && items != null) {
            DetailScreen(
                items,
                openItemId,
                labels,
                onClose = onCloseItem,
                actions = albumActions,
                info = info,
                text = text,
                locationGranted = locationGranted,
            )
        }
    }
}

/**
 * What [cover] shows: the photo's file on the phone where there is one, else
 * the server's preview. The album's own cover may not be among its items yet
 * (or be a video), so it falls back to the album's cover preview.
 */
private fun coverModel(cover: MediaId, album: ImmichAlbum, items: List<MediaItem>?, sources: MediaSources): Any? =
    items?.firstOrNull { it.id == cover && it.kind == MediaKind.IMAGE }?.let { sources.photo(it, fullSize = false) }
        ?: sources.albumCover(album)

/** The cover across the full width, the album's name and item count at its bottom left; grey without a cover. */
@Composable
private fun AlbumHero(album: ImmichAlbum, cover: MediaId?, coverModel: (MediaId) -> Any?) {
    val shadow = with(LocalDensity.current) { Shadow(Color.Black, Offset(0f, 1.dp.toPx()), blurRadius = 4.dp.toPx()) }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f / COVER_HEIGHT_PER_WIDTH)
            .background(Color.DarkGray),
    ) {
        Crossfade(cover, animationSpec = tween(COVER_CROSSFADE_MS), label = "cover") { shown ->
            if (shown != null) {
                AsyncImage(
                    coverModel(shown),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().testTag("cover-${shown.key}"),
                )
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .fadesUnderControls(CONTROLS_HEIGHT),
        ) {
            Text(
                album.name,
                style = TextStyle(color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, shadow = shadow),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (album.assetCount == 1) "1 item" else "${album.assetCount} items",
                style = TextStyle(color = Color.White, fontSize = 15.sp, shadow = shadow),
            )
        }
    }
}

/**
 * The photos the cover may turn to without a download: those on the phone,
 * and server photos whose preview is already in the image disk cache (a
 * cached grid thumbnail would look blurry at full width). Checked again when
 * [items] change.
 */
@Composable
fun rememberCoverCandidates(items: List<MediaItem>?): List<MediaId> {
    val sources = LocalMediaSources.current
    val imageLoader = SingletonImageLoader.get(LocalPlatformContext.current)
    val candidates by produceState(emptyList<MediaId>(), items, sources) {
        value = withContext(Dispatchers.IO) {
            items.orEmpty()
                .filter { item ->
                    item.kind == MediaKind.IMAGE && (
                        item.mediaStoreId != null ||
                            (sources.photo(item, fullSize = false) as? String)
                                ?.let { url -> imageLoader.diskCache?.openSnapshot(url)?.close() != null } == true
                        )
                }
                .map { it.id }
        }
    }
    return candidates
}

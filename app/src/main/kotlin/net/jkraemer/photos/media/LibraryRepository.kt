package net.jkraemer.photos.media

import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.ServerTimeline
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.inTimelineOrder
import net.jkraemer.photos.core.libraryItems
import net.jkraemer.photos.immich.LocalFiles
import net.jkraemer.photos.immich.TimelineRepository

/**
 * The Library: the camera roll merged with the server's stored timeline. The camera roll shows on its
 * own until the server's timeline and the phone's files are both in hand; the merged list follows.
 * [offsets] gives a phone-only photo's capture offset (EXIF, blocking IO); [zone] is the phone's zone, the one
 * its date labels show. A new zone orders the Library again, though it brings no new data.
 */
class LibraryRepository(
    private val cameraRoll: MediaRepository,
    private val server: TimelineRepository,
    private val local: LocalFiles,
    private val offsets: (Long, MediaKind) -> ZoneOffset?,
    private val zone: Flow<ZoneId>,
) : MediaRepository {
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun timeline(): Flow<Timeline> =
        // Phone files start as null, so the camera roll does not wait for their query.
        // The zone goes out with the list ordered in it, so the date labels never show it earlier.
        combine(cameraRoll.timeline(), server.timeline, phoneFiles().onStart { emit(null) }, zone) { roll, timeline, files, zone ->
            Inputs(roll.items, timeline, files, zone)
        }
            .mapLatest { (roll, timeline, files, zone) -> library(roll, timeline, files, zone) }
            .flowOn(Dispatchers.Default)

    /** Reads the stored server timeline, then asks the server what changed. */
    override suspend fun refresh() {
        server.load()
        server.refresh(phoneNames())
    }

    /** Asks the server what changed, then merges its answer with the camera roll and the phone's files as they are now. */
    override suspend fun freshTimeline(): Timeline? {
        server.load()
        if (!server.refreshed(phoneNames())) return null
        val roll = cameraRoll.timeline().first().items
        val timeline = server.timeline.value
        val files = local.all()
        val zone = zone.first()
        return withContext(Dispatchers.Default) { library(roll, timeline, files, zone) }
    }

    private suspend fun phoneNames() = local.all().map { it.displayName }.toSet()

    /** The camera roll alone until the server's [timeline] and the phone's [files] are both in hand, else merged with them. */
    private suspend fun library(roll: List<MediaItem>, timeline: ServerTimeline?, files: List<LocalFile>?, zone: ZoneId) =
        Timeline(if (timeline == null || files == null) roll.inTimelineOrder(zone) else merged(roll, timeline, files, zone), zone)

    /**
     * Every image and video on the phone, read again after each MediaStore change; null while there is
     * no server timeline to merge them with.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun phoneFiles(): Flow<List<LocalFile>?> =
        server.timeline.map { it != null }.distinctUntilChanged().flatMapLatest { merging ->
            if (merging) merge(flowOf(Unit), local.changes()).conflate().map { local.all() } else flowOf(null)
        }

    /**
     * Merges twice when a photo needs its offset: the first pass names the phone-only photos without
     * reading any file, so EXIF is read on IO for those alone, and the second pass dates them by it.
     * A newer camera roll cancels the reads: the one in progress runs to its end (a file read is not
     * interrupted), and the rest are not started.
     */
    private suspend fun merged(roll: List<MediaItem>, timeline: ServerTimeline, files: List<LocalFile>, zone: ZoneId): List<MediaItem> {
        val phoneOnly = mutableListOf<Long>()
        val withoutOffsets = libraryItems(roll, timeline, files, { phoneOnly += it; null }, zone)
        if (phoneOnly.isEmpty()) return withoutOffsets
        val kinds = roll.associate { (it.id as MediaId.Local).mediaStoreId to it.kind }
        val read = phoneOnly.mapNotNull { id ->
            runInterruptible(Dispatchers.IO) { offsets(id, kinds.getValue(id)) }?.let { id to it }
        }.toMap()
        if (read.isEmpty()) return withoutOffsets
        return libraryItems(roll, timeline, files, read::get, zone)
    }
}

/** What the Library is made from; phone [files] are null until read. */
private data class Inputs(
    val roll: List<MediaItem>,
    val timeline: ServerTimeline?,
    val files: List<LocalFile>?,
    val zone: ZoneId,
)

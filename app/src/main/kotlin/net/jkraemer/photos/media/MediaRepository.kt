package net.jkraemer.photos.media

import android.content.ContentResolver
import android.database.ContentObserver
import android.database.Cursor
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.captureInstant
import net.jkraemer.photos.core.inTimelineOrder

/** A live timeline of photos and videos. */
interface MediaRepository {
    /** Emits the full timeline once on collection and again after every change. */
    fun timeline(): Flow<Timeline>

    /** Brings in what changed outside MediaStore (the server's timeline); MediaStore changes arrive by themselves. */
    suspend fun refresh() {}

    /** The timeline as the server knows it now; null when the server could not be asked. */
    suspend fun freshTimeline(): Timeline? = timeline().first()
}

/**
 * Emits once per burst of MediaStore changes: one saved photo fires several
 * notifications, so a quiet period of 300 ms closes the burst.
 */
@OptIn(FlowPreview::class)
fun ContentResolver.mediaStoreChanges(): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            trySend(Unit)
        }
    }
    registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
    awaitClose { unregisterContentObserver(observer) }
}.debounce(300)

/**
 * The camera roll, in timeline order in the phone's [zone] as each query finds it. A change of zone does
 * not query again: the Library orders the camera roll again in the new zone.
 */
class MediaStoreRepository(private val resolver: ContentResolver, private val zone: () -> ZoneId) : MediaRepository {
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override fun timeline(): Flow<Timeline> =
        // The first query runs at once (launch shows the newest photos without
        // delay); later ones wait out the burst of notifications one saved
        // photo fires.
        merge(flowOf(Unit), resolver.mediaStoreChanges())
            .conflate()
            .map { query() }
            .flowOn(Dispatchers.IO)

    // Without QUERY_ARG_MATCH_PENDING/TRASHED, MediaStore leaves pending and
    // trashed rows out by itself.
    private fun query(): Timeline {
        val zone = zone()
        val items = resolver.query(collection, PROJECTION, SELECTION, SELECTION_ARGS, null)?.use { itemsFrom(it, zone) }
        return Timeline(items.orEmpty(), zone)
    }

    companion object {
        val PROJECTION = arrayOf(
            FileColumns._ID,
            FileColumns.MEDIA_TYPE,
            FileColumns.MIME_TYPE,
            FileColumns.DATE_TAKEN,
            FileColumns.DATE_MODIFIED,
            FileColumns.DURATION,
        )

        // Only the camera's own folder, without subfolders. Google Camera saves
        // a RAW shot's DNG next to its JPEG in DCIM/Camera/; the MIME check
        // keeps the shot from showing up twice.
        val SELECTION = "${FileColumns.RELATIVE_PATH} = ? AND " +
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO}) AND " +
            "${FileColumns.MIME_TYPE} != ?"
        val SELECTION_ARGS = arrayOf("DCIM/Camera/", "image/x-adobe-dng")

        fun itemsFrom(cursor: Cursor, zone: ZoneId): List<MediaItem> {
            val id = cursor.getColumnIndexOrThrow(FileColumns._ID)
            val type = cursor.getColumnIndexOrThrow(FileColumns.MEDIA_TYPE)
            val mime = cursor.getColumnIndexOrThrow(FileColumns.MIME_TYPE)
            val taken = cursor.getColumnIndexOrThrow(FileColumns.DATE_TAKEN)
            val modified = cursor.getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
            val duration = cursor.getColumnIndexOrThrow(FileColumns.DURATION)
            val items = ArrayList<MediaItem>(cursor.count)
            while (cursor.moveToNext()) {
                items.add(
                    MediaItem(
                        id = MediaId.Local(cursor.getLong(id)),
                        takenAt = captureInstant(
                            if (cursor.isNull(taken)) null else cursor.getLong(taken),
                            cursor.getLong(modified),
                        ),
                        kind = if (cursor.getInt(type) == FileColumns.MEDIA_TYPE_VIDEO) MediaKind.VIDEO else MediaKind.IMAGE,
                        mimeType = cursor.getString(mime),
                        durationMs = if (cursor.isNull(duration)) 0 else cursor.getLong(duration),
                    ),
                )
            }
            return items.inTimelineOrder(zone)
        }
    }
}

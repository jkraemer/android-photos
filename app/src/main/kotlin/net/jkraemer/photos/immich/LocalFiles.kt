package net.jkraemer.photos.immich

import android.content.ContentResolver
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.LocalFile
import net.jkraemer.photos.core.captureInstant
import net.jkraemer.photos.media.mediaStoreChanges

/** The phone's own photos and videos, looked up to find an album asset's twin. */
interface LocalFiles {
    /** Images and videos (all of MediaStore's external volume) named any of [names]. */
    suspend fun named(names: Collection<String>): List<LocalFile>

    /** Every image and video on the phone, in any folder. */
    suspend fun all(): List<LocalFile>

    /** Emits once per MediaStore change (debounced like MediaStoreRepository). */
    fun changes(): Flow<Unit>
}

// SQLite allows 999 bound variables per statement; stay well below.
private const val NAMES_PER_QUERY = 500

class MediaStoreLocalFiles(private val resolver: ContentResolver) : LocalFiles {
    private val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override suspend fun named(names: Collection<String>): List<LocalFile> = withContext(Dispatchers.IO) {
        names.distinct().chunked(NAMES_PER_QUERY).flatMap(::queryNamed)
    }

    override suspend fun all(): List<LocalFile> = withContext(Dispatchers.IO) { query(IMAGES_AND_VIDEOS, emptyArray()) }

    override fun changes(): Flow<Unit> = resolver.mediaStoreChanges()

    private fun queryNamed(names: List<String>): List<LocalFile> {
        val placeholders = names.joinToString(",") { "?" }
        return query("$IMAGES_AND_VIDEOS AND ${FileColumns.DISPLAY_NAME} IN ($placeholders)", names.toTypedArray())
    }

    private fun query(selection: String, args: Array<String>): List<LocalFile> =
        resolver.query(collection, PROJECTION, selection, args, null)?.use {
            val id = it.getColumnIndexOrThrow(FileColumns._ID)
            val name = it.getColumnIndexOrThrow(FileColumns.DISPLAY_NAME)
            val size = it.getColumnIndexOrThrow(FileColumns.SIZE)
            val taken = it.getColumnIndexOrThrow(FileColumns.DATE_TAKEN)
            val modified = it.getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
            val path = it.getColumnIndexOrThrow(FileColumns.RELATIVE_PATH)
            buildList {
                while (it.moveToNext()) {
                    add(
                        LocalFile(
                            mediaStoreId = it.getLong(id),
                            displayName = it.getString(name),
                            sizeBytes = it.getLong(size),
                            takenAt = captureInstant(if (it.isNull(taken)) null else it.getLong(taken), it.getLong(modified)),
                            inCameraRoll = it.getString(path) == CAMERA_ROLL_PATH,
                        ),
                    )
                }
            }
        }.orEmpty()

    private companion object {
        const val CAMERA_ROLL_PATH = "DCIM/Camera/"
        const val IMAGES_AND_VIDEOS = "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

        val PROJECTION = arrayOf(
            FileColumns._ID,
            FileColumns.DISPLAY_NAME,
            FileColumns.SIZE,
            FileColumns.DATE_TAKEN,
            FileColumns.DATE_MODIFIED,
            FileColumns.RELATIVE_PATH,
        )
    }
}

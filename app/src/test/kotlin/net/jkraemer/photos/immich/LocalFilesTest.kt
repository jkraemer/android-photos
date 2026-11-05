package net.jkraemer.photos.immich

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import java.time.Instant
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.LocalFile
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

class RecordingMediaProvider : ContentProvider() {
    val queries = mutableListOf<Pair<String?, List<String>>>()

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        queries += selection to args.orEmpty().toList()
        return MatrixCursor(projection).apply {
            if (args.orEmpty().contains("IMG_1.jpg")) {
                addRow(arrayOf<Any>(7L, "IMG_1.jpg", 1234L, 1_792_000_000_000L, 1L, "DCIM/Camera/"))
            }
            if (args.isNullOrEmpty()) {
                addRow(arrayOf<Any>(7L, "PXL_1.jpg", 1234L, 1_792_000_000_000L, 1L, "DCIM/Camera/"))
                addRow(arrayOf<Any>(8L, "IMG_1.jpg", 99L, 1_792_000_000_000L, 1L, "Syncthing/syncd/"))
            }
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
class LocalFilesTest {
    private val provider = Robolectric.setupContentProvider(RecordingMediaProvider::class.java, MediaStore.AUTHORITY)
    private val local = MediaStoreLocalFiles(RuntimeEnvironment.getApplication().contentResolver)

    @Test fun chunksLongNameLists() = runBlocking {
        local.named((1..1200).map { "IMG_$it.jpg" })
        assertEquals(listOf(500, 500, 200), provider.queries.map { it.second.size })
    }

    @Test fun mapsRowsToLocalFiles() = runBlocking {
        val files = local.named(listOf("IMG_1.jpg"))
        assertEquals(listOf(LocalFile(7, "IMG_1.jpg", 1234, Instant.ofEpochMilli(1_792_000_000_000), inCameraRoll = true)), files)
    }

    @Test fun restrictsToImagesAndVideos() = runBlocking {
        local.named(listOf("a.jpg"))
        val selection = provider.queries.single().first!!
        assertEquals(
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO}) AND " +
                "${FileColumns.DISPLAY_NAME} IN (?)",
            selection,
        )
    }

    @Test fun noNamesNeedNoQuery() = runBlocking {
        local.named(emptyList())
        assertEquals(0, provider.queries.size)
    }

    @Test fun `all lists every folder and flags the camera roll`() = runBlocking {
        val files = local.all()
        assertEquals(listOf("PXL_1.jpg", "IMG_1.jpg"), files.map { it.displayName })
        assertEquals(listOf(true, false), files.map { it.inCameraRoll })
        assertEquals(
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})",
            provider.queries.single().first,
        )
    }
}

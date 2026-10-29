package net.jkraemer.photos.media

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import java.time.DateTimeException
import java.time.ZoneOffset
import net.jkraemer.photos.core.MediaKind

private const val TAG = "CaptureOffsets"

/**
 * The UTC offset a photo was taken at, from its EXIF `OffsetTimeOriginal` (a Pixel writes "+08:00"), so
 * a photo the server does not know yet is dated by its own clock. Each photo is read once; a video, a
 * photo without the tag and one that cannot be read have none. Reads the file: call it off the main thread.
 */
class ExifCaptureOffsets(private val resolver: ContentResolver) {
    private val known = HashMap<Long, ZoneOffset?>()

    fun offsetOf(mediaStoreId: Long, kind: MediaKind): ZoneOffset? {
        if (kind != MediaKind.IMAGE) return null
        synchronized(known) {
            if (mediaStoreId in known) return known[mediaStoreId]
        }
        val offset = read(mediaStoreId)
        synchronized(known) { known[mediaStoreId] = offset }
        return offset
    }

    private fun read(mediaStoreId: Long): ZoneOffset? = try {
        resolver.openInputStream(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaStoreId))
            ?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) }
            ?.let(ZoneOffset::of)
    } catch (e: IOException) {
        Log.i(TAG, "No offset for $mediaStoreId: $e")
        null
    } catch (e: DateTimeException) {
        Log.i(TAG, "No offset for $mediaStoreId: $e")
        null
    }
}

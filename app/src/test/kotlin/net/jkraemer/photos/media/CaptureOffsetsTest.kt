package net.jkraemer.photos.media

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileNotFoundException
import java.time.ZoneOffset
import net.jkraemer.photos.core.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class CaptureOffsetsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val resolver = RuntimeEnvironment.getApplication().contentResolver
    private val offsets = ExifCaptureOffsets(resolver)
    private var opened = 0

    /** A Pixel JPEG whose EXIF says it was taken at [offset] (UTC+8 by default); the first [failures] opens fail. */
    private fun photoAt(uri: Uri, offset: String = "+08:00", failures: Int = 0) {
        val file = File(tmp.root, "PXL_${ContentUris.parseId(uri)}.jpg")
        javaClass.getResourceAsStream("/exif-pixel.jpg")!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
            saveAttributes()
        }
        shadowOf(resolver).registerInputStreamSupplier(uri) {
            opened++
            if (opened <= failures) throw FileNotFoundException("$uri is gone")
            file.inputStream()
        }
    }

    private fun logged() = ShadowLog.getLogsForTag("CaptureOffsets").map { it.msg }

    private fun imageUri(id: Long) = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    private fun videoUri(id: Long) = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

    @Test fun `reads the offset a Pixel writes`() {
        photoAt(imageUri(7))
        assertEquals(ZoneOffset.ofHours(8), offsets.offsetOf(7, MediaKind.IMAGE))
    }

    @Test fun `a video has none`() {
        photoAt(videoUri(7))
        assertNull(offsets.offsetOf(7, MediaKind.VIDEO))
        assertEquals(0, opened)
    }

    @Test fun `each photo is read once`() {
        photoAt(imageUri(7))
        offsets.offsetOf(7, MediaKind.IMAGE)
        assertEquals(ZoneOffset.ofHours(8), offsets.offsetOf(7, MediaKind.IMAGE))
        assertEquals(1, opened)
    }

    @Test fun `a photo that cannot be opened has none, and is tried again`() {
        photoAt(imageUri(7), failures = 1)
        assertNull(offsets.offsetOf(7, MediaKind.IMAGE))
        assertEquals(listOf("No offset for 7 yet: java.io.FileNotFoundException: ${imageUri(7)} is gone"), logged())
        assertEquals(ZoneOffset.ofHours(8), offsets.offsetOf(7, MediaKind.IMAGE))
    }

    @Test fun `a malformed offset is none, and is not read again`() {
        photoAt(imageUri(7), offset = "eight hours")
        assertNull(offsets.offsetOf(7, MediaKind.IMAGE))
        assertNull(offsets.offsetOf(7, MediaKind.IMAGE))
        assertEquals(1, opened)
        assertEquals(listOf("Malformed offset \"eight hours\" in 7"), logged())
    }
}

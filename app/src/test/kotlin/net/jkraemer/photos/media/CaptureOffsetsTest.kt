package net.jkraemer.photos.media

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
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

@RunWith(RobolectricTestRunner::class)
class CaptureOffsetsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val resolver = RuntimeEnvironment.getApplication().contentResolver
    private val offsets = ExifCaptureOffsets(resolver)
    private var opened = 0

    /** A Pixel JPEG whose EXIF says it was taken at UTC+8. */
    private fun photoAt(uri: Uri) {
        val file = File(tmp.root, "PXL_${ContentUris.parseId(uri)}.jpg")
        javaClass.getResourceAsStream("/exif-pixel.jpg")!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+08:00")
            saveAttributes()
        }
        shadowOf(resolver).registerInputStreamSupplier(uri) {
            opened++
            file.inputStream()
        }
    }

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

    @Test fun `a photo that cannot be read has none`() =
        assertNull(offsets.offsetOf(8, MediaKind.IMAGE))
}

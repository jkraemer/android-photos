package net.jkraemer.photos.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import coil3.imageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.cleanRecognisedText
import net.jkraemer.photos.core.scaledToLongEdge

/** Reads the text in a photo. */
interface TextRecognizer {
    /** The photo's text, empty when it has none; throws when the photo cannot be read. */
    suspend fun recognise(item: MediaItem): String
}

// Long enough for small print on a whole flyer, short enough to keep a run under a second.
private const val LONG_EDGE = 3000

/**
 * ML Kit's bundled Latin model, run on the phone. Its task cannot be
 * cancelled; a cancelled run (under a second) finishes and is ignored.
 */
class MlKitTextRecognizer(private val resolver: ContentResolver) : TextRecognizer {
    override suspend fun recognise(item: MediaItem): String = withContext(Dispatchers.Default) {
        mlKitText(decode(localUriOf(item)!!))
    }

    /** The photo upright (ImageDecoder applies EXIF orientation), scaled down. */
    private fun decode(uri: Uri): Bitmap {
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (width, height) = scaledToLongEdge(info.size.width, info.size.height, LONG_EDGE)
            decoder.setTargetSize(width, height)
        }
        return decoded.inArgb8888().also { if (it !== decoded) decoded.recycle() }
    }
}

/**
 * Reads text in the Library and in albums: a photo on the phone through
 * [phone], a server-only photo from the preview the detail view shows, which
 * Coil has cached by then. [readText] is ML Kit outside of tests.
 */
class PhoneOrServerTextRecognizer(
    private val phone: TextRecognizer,
    private val context: Context,
    private val sources: MediaSources,
    private val readText: suspend (Bitmap) -> String = ::mlKitText,
) : TextRecognizer {
    override suspend fun recognise(item: MediaItem): String {
        if (localUriOf(item) != null) return phone.recognise(item)
        val request = ImageRequest.Builder(context)
            .data(sources.photo(item, fullSize = false))
            .allowHardware(false)
            .size(LONG_EDGE, LONG_EDGE)
            .precision(Precision.INEXACT)
            .build()
        val preview = when (val result = context.imageLoader.execute(request)) {
            is SuccessResult -> result.image
            is ErrorResult -> throw IOException("No preview of ${item.id.key}", result.throwable)
        }
        // The preview's bitmap belongs to Coil's memory cache: copied when need be, never recycled.
        return withContext(Dispatchers.Default) { readText(preview.toBitmap().inArgb8888()) }
    }
}

/** The text ML Kit finds in [bitmap], cleaned up for the panel. */
private suspend fun mlKitText(bitmap: Bitmap): String {
    val image = InputImage.fromBitmap(bitmap, 0)
    return TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { client ->
        val text = suspendCancellableCoroutine { result ->
            client.process(image)
                .addOnSuccessListener { result.resume(it.text) }
                .addOnFailureListener { result.resumeWithException(it) }
        }
        cleanRecognisedText(text)
    }
}

/** This bitmap, or a copy of it, in the format ML Kit prefers. */
private fun Bitmap.inArgb8888(): Bitmap =
    if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, false)

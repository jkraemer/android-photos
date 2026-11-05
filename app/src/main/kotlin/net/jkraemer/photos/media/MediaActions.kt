package net.jkraemer.photos.media

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.geoUri
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichException
import okhttp3.OkHttpClient
import okhttp3.Request

/** The system share sheet for [item], with read access granted to the receiving app. */
fun shareIntent(item: MediaItem): Intent = shareIntent(localUriOf(item), item.mimeType)

private fun shareIntent(uri: Uri?, mimeType: String): Intent = Intent.createChooser(
    Intent(Intent.ACTION_SEND)
        .setType(mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    null,
)

/** Serves the downloaded originals in `cacheDir/shared`; declared in the manifest. */
private const val FILE_PROVIDER_AUTHORITY = "net.jkraemer.photos.files"

/**
 * The share sheet for [item]'s original file. The phone's copy is shared as
 * is; a server-only item's original is downloaded through [http] (which adds
 * the API key) to `cacheDir/shared`, named as on the server. Only the latest
 * download is kept: share targets may read the file after the sheet closes,
 * so it is deleted on the next share rather than right away. It is typed as
 * the server's original, when the server says.
 * Throws [IOException] when the download fails.
 */
suspend fun shareFile(item: MediaItem, client: ImmichClient, http: OkHttpClient, context: Context): Intent {
    if (localUriOf(item) != null) return shareIntent(item)
    val assetId = (item.id as MediaId.Remote).assetId
    val details = try {
        client.assetDetails(assetId)
    } catch (_: IOException) {
        // Without an answer it can read, the file is named after the asset.
        null
    }
    // The item's type may be a guess by kind; the server knows the original's.
    val mimeType = details?.mimeType ?: item.mimeType
    // A name from the server never reaches outside the directory, nor names the directory itself.
    val name = details?.originalFileName?.let { File(it).name }?.takeUnless { it.isBlank() || it.all { c -> c == '.' } }
        ?: "$assetId.${MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"}"
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared")
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        val file = File(dir, name)
        try {
            http.newCall(Request.Builder().url(client.originalUrl(assetId)).build()).execute().use { response ->
                if (!response.isSuccessful) throw ImmichException("original of $assetId: HTTP ${response.code}")
                file.outputStream().use { response.body!!.byteStream().copyTo(it) }
            }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        file
    }
    return shareIntent(FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, file), mimeType)
}

/**
 * Starts [share] in [scope] unless the [running] one is still going, which is
 * then returned instead. Shares download into the same directory, so two at
 * once would delete or overwrite each other's file; a double tap starts one.
 */
fun startShare(scope: CoroutineScope, running: Job?, share: suspend () -> Unit): Job =
    running?.takeIf { it.isActive } ?: scope.launch { share() }

/**
 * Asks the system to move [item] to its trash (purged after about 30 days).
 * The camera app owns the files, so Android shows its own confirmation
 * dialog; that dialog is the app's delete confirmation.
 */
fun trashRequest(resolver: ContentResolver, item: MediaItem): PendingIntent =
    MediaStore.createTrashRequest(resolver, listOf(localUriOf(item)!!), true)

/** Opens [point] in whichever maps app handles `geo:` links. */
fun mapIntent(point: GeoPoint): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(point)))

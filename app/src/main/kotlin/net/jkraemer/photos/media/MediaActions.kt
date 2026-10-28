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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.geoUri
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException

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
 * so it is deleted on the next share rather than right away.
 * Throws [IOException] when the download fails.
 */
suspend fun shareFile(item: MediaItem, client: ImmichClient, http: OkHttpClient, context: Context): Intent {
    if (localUriOf(item) != null) return shareIntent(item)
    val assetId = (item.id as MediaId.Remote).assetId
    val name = try {
        client.assetDetails(assetId).originalFileName
    } catch (_: IOException) {
        // Other users' photos may have no details to name the file by, or the server may not answer.
        null
    } catch (_: JSONException) {
        null
    } ?: "$assetId.${MimeTypeMap.getSingleton().getExtensionFromMimeType(item.mimeType) ?: "bin"}"
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared")
        dir.listFiles()?.forEach { it.delete() }
        dir.mkdirs()
        // A name from the server never reaches outside the directory.
        val file = File(dir, File(name).name)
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
    return shareIntent(FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, file), item.mimeType)
}

/**
 * Asks the system to move [item] to its trash (purged after about 30 days).
 * The camera app owns the files, so Android shows its own confirmation
 * dialog; that dialog is the app's delete confirmation.
 */
fun trashRequest(resolver: ContentResolver, item: MediaItem): PendingIntent =
    MediaStore.createTrashRequest(resolver, listOf(localUriOf(item)!!), true)

/** Opens [point] in whichever maps app handles `geo:` links. */
fun mapIntent(point: GeoPoint): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(point)))

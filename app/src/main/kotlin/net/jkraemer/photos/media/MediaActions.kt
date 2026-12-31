package net.jkraemer.photos.media

import android.app.PendingIntent
import android.content.ClipData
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
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.geoUri
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.ImmichException
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The system share sheet with read access granted to the receiving app: a single send for one of
 * [uris], else a multiple send. The clip data lets the read grant reach every URI, which the
 * stream extra alone does not.
 */
private fun shareIntent(uris: List<Uri>, mimeType: String): Intent {
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newRawUri(null, uris.first()).also { clip ->
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            }
        }
    }
    return Intent.createChooser(send.setType(mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
}

/** Serves the downloaded originals in `cacheDir/shared`; declared in the manifest. */
private const val FILE_PROVIDER_AUTHORITY = "net.jkraemer.photos.files"

/**
 * The share sheet for [items]' original files, one item as a single send and
 * several as one multiple send. A phone copy is shared as is; a server-only
 * item's original is downloaded in turn through [http] (which adds the API key)
 * to `cacheDir/shared`, named as on the server inside a directory of the asset
 * id, and [onProgress] is told before the first download and after each how
 * many of the downloads are done. The directory is emptied once at the start,
 * so all of this share's files stay until the next share: share targets may
 * read them after the sheet closes. Each file is typed as the server's
 * original, when the server says. No [items] is no share: null, and the last
 * share's files stay. Throws [IOException] when a download fails, leaving none
 * of this share's files.
 */
suspend fun shareFiles(
    items: List<MediaItem>,
    client: ImmichClient,
    http: OkHttpClient,
    context: Context,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
): Intent? {
    // A selection whose items all left the timeline, before it was pruned, can still ask.
    if (items.isEmpty()) return null
    val dir = File(context.cacheDir, "shared")
    withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.deleteRecursively() }
        dir.mkdirs()
    }
    val total = items.count { localUriOf(it) == null }
    var done = 0
    if (total > 0) onProgress(done, total)
    val uris = mutableListOf<Uri>()
    val mimeTypes = mutableListOf<String>()
    try {
        for (item in items) {
            val local = localUriOf(item)
            if (local != null) {
                uris += local
                mimeTypes += item.mimeType
            } else {
                val (file, mimeType) = download(item, client, http, dir)
                uris += FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, file)
                mimeTypes += mimeType
                onProgress(++done, total)
            }
        }
    } catch (e: IOException) {
        withContext(Dispatchers.IO) { dir.listFiles()?.forEach { it.deleteRecursively() } }
        throw e
    }
    return shareIntent(uris, commonMimeType(mimeTypes))
}

/**
 * The type that covers every one of [mimeTypes]: their own, else the shared
 * top level (image or video) with any subtype, else any type.
 */
private fun commonMimeType(mimeTypes: List<String>): String = when {
    mimeTypes.distinct().size == 1 -> mimeTypes.first()
    mimeTypes.map { it.substringBefore('/') }.distinct().size == 1 -> mimeTypes.first().substringBefore('/') + "/*"
    else -> "*/*"
}

/**
 * Downloads the original of the server-only [item] into a directory of [dir]
 * named by its asset id; returns the file and its type.
 */
private suspend fun download(item: MediaItem, client: ImmichClient, http: OkHttpClient, dir: File): Pair<File, String> {
    val assetId = (item.id as MediaId.Remote).assetId
    // The id names a directory and a file; one that is not a plain name could reach outside [dir].
    if (assetId.isBlank() || assetId.all { it == '.' } || '/' in assetId || '\\' in assetId) {
        throw ImmichException("asset id is not a plain name: $assetId")
    }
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
    // Each original has a directory of its own, so equal names from the server don't overwrite each other.
    val file = File(File(dir, assetId), name)
    withContext(Dispatchers.IO) {
        file.parentFile!!.mkdirs()
        try {
            http.newCall(Request.Builder().url(client.originalUrl(assetId)).build()).execute().use { response ->
                if (!response.isSuccessful) throw ImmichException("original of $assetId: HTTP ${response.code}")
                file.outputStream().use { response.body!!.byteStream().copyTo(it) }
            }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
    }
    return file to mimeType
}

/**
 * Starts [share] in [scope] unless the [running] one is still going, which is
 * then returned instead. Shares download into the same directory, so two at
 * once would delete or overwrite each other's file; a double tap starts one.
 */
fun startShare(scope: CoroutineScope, running: Job?, share: suspend () -> Unit): Job =
    running?.takeIf { it.isActive } ?: scope.launch { share() }

/**
 * Asks the system to move [files] (at least one) to its trash, purged after about 30 days. The camera
 * app owns the files, so Android shows its own confirmation dialog unless the app may manage media.
 */
fun trashRequest(resolver: ContentResolver, files: Set<PhoneFile>): PendingIntent =
    MediaStore.createTrashRequest(resolver, files.map(::localUriOf), true)

/** Opens [point] in whichever maps app handles `geo:` links. */
fun mapIntent(point: GeoPoint): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(point)))

package net.jkraemer.photos.media

import java.io.IOException
import java.time.format.DateTimeParseException
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaMetadata
import net.jkraemer.photos.core.geoPointOrNull
import net.jkraemer.photos.ui.detail.InfoSource
import org.json.JSONException

/** What the info panel shows for an item only the server has; [durationMs] is the item's, 0 for a photo. */
fun remoteMetadata(details: ImmichAssetDetails, durationMs: Long): MediaMetadata = MediaMetadata(
    displayName = details.originalFileName,
    mimeType = details.mimeType,
    sizeBytes = details.sizeBytes,
    width = details.width,
    height = details.height,
    durationMs = durationMs.takeIf { it > 0 },
    make = details.make,
    model = details.model,
    lensModel = details.lensModel,
    focalLengthMm = details.focalLengthMm,
    fNumber = details.fNumber,
    exposureTimeSeconds = details.exposureTimeSeconds,
    iso = details.iso,
    location = details.latitude?.let { lat -> details.longitude?.let { lng -> geoPointOrNull(lat, lng) } },
)

/**
 * The info panel's source in an album: an item on the phone reads its file
 * like the Library does, a server-only item reads what Immich knows of it.
 * The server sends the location whatever the phone's media location
 * permission, which only governs MediaStore.
 */
class AlbumInfoSource(
    private val library: InfoSource,
    private val details: suspend (assetId: String) -> ImmichAssetDetails,
) : InfoSource {
    override suspend fun metadata(item: MediaItem, withLocation: Boolean): MediaMetadata {
        if (localUriOf(item) != null) return library.metadata(item, withLocation)
        // Offline, with no stored details (another user's photo), or with an
        // answer it cannot read, the panel shows what the item itself knows rather than failing.
        return try {
            remoteMetadata(details((item.id as MediaId.Remote).assetId), item.durationMs)
        } catch (_: IOException) {
            itemOnly(item)
        } catch (_: JSONException) {
            itemOnly(item)
        } catch (_: DateTimeParseException) {
            itemOnly(item)
        }
    }

    private fun itemOnly(item: MediaItem) = MediaMetadata(displayName = "", mimeType = item.mimeType)

    override suspend fun placeName(point: GeoPoint): String? = library.placeName(point)
}

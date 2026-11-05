package net.jkraemer.photos

import android.app.Application
import android.content.Intent
import java.time.Instant
import java.util.TimeZone
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.MediaMetadata
import org.robolectric.Shadows.shadowOf

fun item(id: Long, takenAt: Instant, kind: MediaKind = MediaKind.IMAGE, durationMs: Long = 0) =
    MediaItem(
        id = MediaId.Local(id),
        takenAt = takenAt,
        kind = kind,
        mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
        durationMs = durationMs,
    )

fun remoteItem(
    assetId: String,
    takenAt: Instant,
    kind: MediaKind = MediaKind.IMAGE,
    durationMs: Long = 0,
    localTwin: Long? = null,
) = MediaItem(
    id = MediaId.Remote(assetId),
    takenAt = takenAt,
    kind = kind,
    mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
    durationMs = durationMs,
    localTwin = localTwin,
)

/** The values a Pixel 10 Pro wrote into one of its JPEGs. */
val pixelMetadata = MediaMetadata(
    "PXL_20261025_025836525.jpg", "image/jpeg",
    sizeBytes = 2_959_304, width = 4080, height = 3072,
    make = "Google", model = "Pixel 10 Pro", lensModel = "Pixel 10 Pro back camera 6.9mm f/1.68",
    focalLengthMm = 6.9, focalLength35mm = 24, fNumber = 1.68, exposureTimeSeconds = 82.0 / 15625,
    iso = 51, exposureBiasEv = 0.0, location = GeoPoint(54.5021, 11.2312),
)

/** Moves the process to [zone] as Android does: the default zone, and the announcement naming it. */
fun changeTimeZone(app: Application, zone: TimeZone) {
    TimeZone.setDefault(zone)
    announceTimeZone(app, zone.id)
}

/**
 * Announces a time zone change naming [zoneId] (none if null), handed straight to the receivers
 * registered for it: Robolectric's sendBroadcast prints each delivery to stderr.
 */
fun announceTimeZone(app: Application, zoneId: String?) {
    val intent = Intent(Intent.ACTION_TIMEZONE_CHANGED).apply { zoneId?.let { putExtra(Intent.EXTRA_TIMEZONE, it) } }
    shadowOf(app).registeredReceivers
        .filter { it.intentFilter.matchAction(intent.action) }
        .forEach { it.broadcastReceiver.onReceive(app, intent) }
}

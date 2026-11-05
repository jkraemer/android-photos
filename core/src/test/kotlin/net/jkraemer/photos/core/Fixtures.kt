package net.jkraemer.photos.core

import java.time.Instant
import java.util.Base64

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

fun MediaItem.withFacts(city: String? = null, isFavorite: Boolean = false, thumbhash: String? = null) =
    copy(facts = PhotoFacts(ratio = null, city = city, country = null, isFavorite = isFavorite, thumbhash = thumbhash))

/** A portrait hash with the given average colour (6-bit l, p, q) and no detail. */
fun flatHash(l: Int, p: Int, q: Int): String {
    val header24 = l or (p shl 6) or (q shl 12)
    val bytes = ByteArray(40)
    bytes[0] = header24.toByte()
    bytes[1] = (header24 shr 8).toByte()
    bytes[2] = (header24 shr 16).toByte()
    bytes[3] = 3 // three horizontal L cells, portrait
    return Base64.getEncoder().withoutPadding().encodeToString(bytes)
}

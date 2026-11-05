package net.jkraemer.photos.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

data class ServerVersion(val major: Int, val minor: Int, val patch: Int) {
    /** The album and metadata endpoints this app uses exist from 3.3 on. */
    val isSupported: Boolean get() = major == 3 && minor >= 3

    override fun toString() = "$major.$minor.$patch"
}

data class ImmichAlbum(
    val id: String,
    val name: String,
    val assetCount: Int,
    /** Capture time of the album's newest photo; null for an empty album. */
    val newestAt: Instant?,
    val coverAssetId: String?,
)

/** One album member as the album's timeline lists it (works for other users' photos too). */
data class ImmichAsset(
    val id: String,
    val takenAt: Instant,
    val isImage: Boolean,
    val durationMs: Long,
    val utcOffset: ZoneOffset? = null,
    val stackCount: Int? = null,
    val facts: PhotoFacts? = null,
)

/** What Immich knows about an asset's file and EXIF (from metadata search). */
data class ImmichAssetDetails(
    val id: String,
    val originalFileName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val width: Int?,
    val height: Int?,
    val takenAt: Instant,
    val make: String?,
    val model: String?,
    val lensModel: String?,
    val focalLengthMm: Double?,
    val fNumber: Double?,
    val exposureTimeSeconds: Double?,
    val iso: Int?,
    val latitude: Double?,
    val longitude: Double?,
)

/** How many assets the library timeline holds for one month; [month] is the bucket key, e.g. "2026-10-01". */
data class MonthCount(val month: String, val count: Int)

/** An asset found by metadata search; [month] is the bucket of its local capture date. */
data class ImmichSearchHit(
    val details: ImmichAssetDetails,
    val updatedAt: Instant,
    val month: String,
    val isTrashed: Boolean,
)

/** A phone file that may be an album asset's twin; [inCameraRoll] is true for `DCIM/Camera/` only. */
data class LocalFile(
    val mediaStoreId: Long,
    val displayName: String,
    val sizeBytes: Long,
    val takenAt: Instant,
    val inCameraRoll: Boolean,
)

private val TWIN_TIME_TOLERANCE_MS = 1000L

/** Newest photo first; empty albums last, by name. */
fun albumsInDisplayOrder(albums: List<ImmichAlbum>): List<ImmichAlbum> =
    albums.sortedWith(
        compareByDescending<ImmichAlbum, Instant?>(nullsFirst()) { it.newestAt }.thenBy { it.name },
    )

/**
 * The local file that is [details]: same name, same size, capture times within 1 s.
 * A camera-roll match wins over a copy in another folder, so a synced copy cannot hide the original.
 */
fun matchLocalTwin(details: ImmichAssetDetails, candidates: List<LocalFile>): LocalFile? {
    val matches = candidates.filter {
        it.displayName == details.originalFileName &&
            it.sizeBytes == details.sizeBytes &&
            Duration.between(it.takenAt, details.takenAt).abs().toMillis() <= TWIN_TIME_TOLERANCE_MS
    }
    return matches.firstOrNull { it.inCameraRoll } ?: matches.firstOrNull()
}

/**
 * The album as MediaItems in timeline order, Remote ids, twins filled in from [twins] (asset id → phone file).
 * An asset counts as on the phone only through a camera-roll twin: a copy synced into another folder is no phone original.
 */
fun albumItems(
    assets: List<ImmichAsset>,
    details: Map<String, ImmichAssetDetails>,
    twins: Map<String, LocalFile>,
    zone: ZoneId,
): List<MediaItem> =
    assets.map {
        it.toMediaItem(
            mimeType = details[it.id]?.mimeType,
            localTwin = twins[it.id]?.mediaStoreId,
            presence = if (twins[it.id]?.inCameraRoll == true) Presence.PHONE_AND_SERVER else Presence.SERVER_ONLY,
        )
    }.inTimelineOrder(zone)

/** A server asset as a Remote MediaItem; [mimeType] defaults by kind when the details are unknown. */
fun ImmichAsset.toMediaItem(mimeType: String?, localTwin: Long?, presence: Presence) = MediaItem(
    id = MediaId.Remote(id),
    takenAt = takenAt,
    kind = if (isImage) MediaKind.IMAGE else MediaKind.VIDEO,
    mimeType = mimeType ?: if (isImage) "image/jpeg" else "video/mp4",
    durationMs = durationMs,
    localTwin = localTwin,
    utcOffset = utcOffset,
    presence = presence,
    stackCount = stackCount,
    facts = facts,
)

/** The cover after [current] among [candidates] (album order), wrapping; [current] if it is the only one; null if none. */
fun nextCover(candidates: List<MediaId>, current: MediaId?): MediaId? {
    if (candidates.isEmpty()) return null
    val at = candidates.indexOf(current)
    return candidates[(at + 1) % candidates.size]
}

package net.jkraemer.photos.core

import java.time.Instant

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

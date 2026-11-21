package net.jkraemer.photos.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

enum class MediaKind { IMAGE, VIDEO }

/** The MIME type of a camera RAW's DNG, which the Library shows only through its cover JPEG. */
const val DNG_MIME_TYPE = "image/dng"

/** Identifies an item across sources: a MediaStore row on the phone, or an asset on the server. */
sealed interface MediaId : Comparable<MediaId> {
    /** Stable text form: lazy-list keys, test tags, saved state. */
    val key: String

    data class Local(val mediaStoreId: Long) : MediaId {
        override val key get() = "$mediaStoreId"
    }

    data class Remote(val assetId: String) : MediaId {
        override val key get() = assetId
    }

    /** Local ids sort numerically and before remote ones, which sort by asset id. */
    override fun compareTo(other: MediaId): Int = when (this) {
        is Local -> if (other is Local) mediaStoreId.compareTo(other.mediaStoreId) else -1
        is Remote -> if (other is Remote) assetId.compareTo(other.assetId) else 1
    }

    companion object {
        /** Inverse of [key]: asset ids are UUIDs, so only a MediaStore id is all digits. */
        fun ofKey(key: String): MediaId =
            if (key.isNotEmpty() && key.all { it in '0'..'9' }) Local(key.toLong()) else Remote(key)
    }
}

/** What the server's timeline knows of a photo without a further request; every part may be missing. */
data class PhotoFacts(
    /** Width over height. */
    val ratio: Float?,
    val city: String?,
    val country: String?,
    val isFavorite: Boolean,
    val thumbhash: String?,
)

/** Where an item's file lives, once the server's view is known. */
enum class Presence { PHONE_ONLY, PHONE_AND_SERVER, SERVER_ONLY }

/** One timeline entry; [durationMs] is 0 for images. */
data class MediaItem(
    val id: MediaId,
    val takenAt: Instant,
    val kind: MediaKind,
    val mimeType: String,
    val durationMs: Long,
    /** MediaStore id of the same file on the phone, for a Remote item that has one. */
    val localTwin: Long? = null,
    /** The UTC offset at the place of capture, when known; dates then follow the photo's own clock. */
    val utcOffset: ZoneOffset? = null,
    /** Null when unknown: no connection, or the server's view never loaded. */
    val presence: Presence? = null,
    /** The number of assets in the stack this item leads, when it leads one. */
    val stackCount: Int? = null,
    /** Server asset id of the same file, for a Local item that has one. */
    val twinAssetId: String? = null,
    /** From the server's timeline; null when the server does not list this item. */
    val facts: PhotoFacts? = null,
)

/** Every Library item but a stack leader; stacks are the Immich app's to delete. */
val MediaItem.canTrash: Boolean
    get() = stackCount == null

/** The capture moment on the photo's own clock, or on [fallback]'s when its offset is unknown. */
fun MediaItem.capturedAt(fallback: ZoneId): ZonedDateTime = takenAt.atZone(utcOffset ?: fallback)

/** The MediaStore row to read this item from, or null when only the server has it. */
val MediaItem.mediaStoreId: Long?
    get() = (id as? MediaId.Local)?.mediaStoreId ?: localTwin

/** The server's id for [this]: its own, or its server twin's; null for a photo only on the phone. */
val MediaItem.serverAssetId: String?
    get() = (id as? MediaId.Remote)?.assetId ?: twinAssetId

/**
 * The moment an item was captured. Some videos and copied-in files have no
 * DATE_TAKEN (null or 0); those fall back to the file's modification time
 * rather than landing in 1970.
 */
fun captureInstant(dateTakenMs: Long?, dateModifiedSec: Long): Instant =
    if (dateTakenMs != null && dateTakenMs > 0) Instant.ofEpochMilli(dateTakenMs)
    else Instant.ofEpochSecond(dateModifiedSec)

/** Oldest first by local capture time; the instant, then the id, break ties so the order is stable across queries. */
fun List<MediaItem>.inTimelineOrder(fallback: ZoneId): List<MediaItem> =
    sortedWith(compareBy<MediaItem> { it.capturedAt(fallback).toLocalDateTime() }.thenBy { it.takenAt }.thenBy { it.id })

/**
 * [items] in timeline order in [zone]. Date labels show the zone of the list they label, so a change of
 * the phone's zone reaches them together with the list ordered in it.
 */
data class Timeline(val items: List<MediaItem>, val zone: ZoneId)

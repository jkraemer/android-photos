package net.jkraemer.photos.core

import java.time.ZoneId
import java.time.ZoneOffset

/**
 * What the server's library holds: the timeline's [assets] (stack leaders, no trash), the ids of its
 * [dngIds] (raw companions of a JPEG), [stackMembers] (hidden member id → leader id) and the search
 * [hits] that carry file details, including archived and trashed assets the timeline leaves out.
 */
data class ServerTimeline(
    val assets: List<ImmichAsset>,
    val dngIds: Set<String>,
    val stackMembers: Map<String, String>,
    val hits: List<ImmichSearchHit>,
)

/**
 * The camera roll merged with the server's [server] timeline, in timeline order. A photo on both sides
 * shows once under its phone id; [phoneOffset] is asked only for photos the server does not know.
 * Without [server] the camera roll is shown as it is.
 */
fun libraryItems(
    cameraRoll: List<MediaItem>,
    server: ServerTimeline?,
    phoneFiles: List<LocalFile>,
    phoneOffset: (mediaStoreId: Long) -> ZoneOffset?,
    zone: ZoneId,
): List<MediaItem> {
    if (server == null) return cameraRoll.inTimelineOrder(zone)

    val twinHitIdByFile = mutableMapOf<Long, String>()
    val twinFileByAsset = mutableMapOf<String, LocalFile>()
    val assetsById = server.assets.associateBy { it.id }
    // A twin shares its file name, so each hit is matched against that name's files alone.
    val phoneFilesByName = phoneFiles.groupBy { it.displayName }
    // Hits of timeline assets first, so a file two hits match is claimed by the asset the timeline shows.
    for (hit in server.hits.filterNot { it.isTrashed }.sortedBy { it.details.id !in assetsById }) {
        val twin = matchLocalTwin(hit.details, phoneFilesByName[hit.details.originalFileName].orEmpty()) ?: continue
        twinHitIdByFile.putIfAbsent(twin.mediaStoreId, hit.details.id)
        twinFileByAsset[hit.details.id] = twin
    }

    val cameraRollIds = cameraRoll.map { it.id }.toSet()
    val hitsById = server.hits.associateBy { it.details.id }
    val mergedAssetIds = mutableSetOf<String>()

    val phoneItems = cameraRoll.mapNotNull { item ->
        val hitId = twinHitIdByFile[(item.id as MediaId.Local).mediaStoreId]
            ?: return@mapNotNull item.copy(
                presence = Presence.PHONE_ONLY,
                utcOffset = phoneOffset(item.id.mediaStoreId),
            )
        if (server.stackMembers[hitId] in assetsById) return@mapNotNull null
        mergedAssetIds += hitId
        val asset = assetsById[hitId]
        item.copy(
            presence = Presence.PHONE_AND_SERVER,
            utcOffset = asset?.utcOffset ?: item.utcOffset,
            stackCount = asset?.stackCount ?: item.stackCount,
            twinAssetId = hitId,
            facts = asset?.facts ?: item.facts,
        )
    }

    val serverItems = server.assets
        .filter { it.id !in mergedAssetIds && it.id !in server.dngIds }
        .map { asset ->
            val twin = twinFileByAsset[asset.id]?.takeIf { MediaId.Local(it.mediaStoreId) !in cameraRollIds }
            asset.toMediaItem(
                mimeType = hitsById[asset.id]?.details?.mimeType,
                localTwin = twin?.mediaStoreId,
                presence = Presence.SERVER_ONLY,
            )
        }

    return (phoneItems + serverItems).inTimelineOrder(zone)
}

/**
 * The months to fetch again: those whose count changed or that exist on one side only (a month missing
 * from [fresh] is reloaded as gone), those of changed [hits], and the old month of a hit whose date moved.
 */
fun monthsToReload(
    stored: List<MonthCount>,
    fresh: List<MonthCount>,
    hits: List<ImmichSearchHit>,
    storedMonthOf: (assetId: String) -> String?,
): Set<String> {
    val storedCounts = stored.associate { it.month to it.count }
    val freshCounts = fresh.associate { it.month to it.count }
    val changed = (storedCounts.keys + freshCounts.keys).filter { storedCounts[it] != freshCounts[it] }
    val fromHits = hits.flatMap { hit ->
        listOfNotNull(hit.month, storedMonthOf(hit.details.id)?.takeIf { it != hit.month })
    }
    return (changed + fromHits).toSet()
}

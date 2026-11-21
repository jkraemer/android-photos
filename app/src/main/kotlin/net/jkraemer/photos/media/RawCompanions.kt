package net.jkraemer.photos.media

import net.jkraemer.photos.core.DeletionPlan
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.mediaStoreId
import net.jkraemer.photos.core.phoneFile
import net.jkraemer.photos.core.rawCompanionName
import net.jkraemer.photos.core.serverAssetId
import net.jkraemer.photos.immich.ImmichClient
import net.jkraemer.photos.immich.LocalFiles

private const val DNG_MIME_TYPE = "image/dng"

/** Adds what else a delete takes along with the items it was worked out from. */
fun interface Companions {
    suspend fun withRawCompanions(plan: DeletionPlan, items: List<MediaItem>): DeletionPlan
}

/**
 * Adds the DNG of each Google Camera RAW shot whose cover JPEG a plan deletes, on each side the cover
 * goes: the camera roll's DNG to Android's trash (a copy in another folder stays), the server's DNG
 * asset to Immich's. A cover is named by its phone file, or else by the server. Throws the client's
 * [java.io.IOException].
 */
class RawCompanions(private val local: LocalFiles, private val client: ImmichClient) : Companions {
    override suspend fun withRawCompanions(plan: DeletionPlan, items: List<MediaItem>): DeletionPlan {
        val files = local.all()
        val names = files.associate { it.mediaStoreId to it.displayName }
        val phoneCompanions = mutableSetOf<String>()
        val serverCompanions = mutableSetOf<String>()
        for (item in items) {
            val onPhone = item.phoneFile?.let { it in plan.phoneFiles } == true
            val assetId = item.serverAssetId?.takeIf { it in plan.serverAssets }
            if (!onPhone && assetId == null) continue
            val name = item.mediaStoreId?.let(names::get) ?: assetId?.let { client.assetDetails(it).originalFileName }
            val companion = name?.let(::rawCompanionName) ?: continue
            if (onPhone) phoneCompanions += companion
            if (assetId != null) serverCompanions += companion
        }
        val phoneDngs = files.filter { it.inCameraRoll && it.displayName in phoneCompanions }
            .map { PhoneFile(it.mediaStoreId, MediaKind.IMAGE) }
        val serverDngs = if (serverCompanions.isEmpty()) emptyList() else client.assetsNamed(serverCompanions)
            .filter { it.details.mimeType == DNG_MIME_TYPE && !it.isTrashed }
            .map { it.details.id }
        return plan.copy(phoneFiles = plan.phoneFiles + phoneDngs, serverAssets = plan.serverAssets + serverDngs)
    }
}

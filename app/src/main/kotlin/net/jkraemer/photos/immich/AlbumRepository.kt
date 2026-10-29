package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.core.albumItems
import net.jkraemer.photos.core.albumsInDisplayOrder
import net.jkraemer.photos.core.matchLocalTwin
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "AlbumRepository"

/** An album's members and the details metadata search found for them, as last fetched. */
private data class AlbumData(val assets: List<ImmichAsset>, val details: List<ImmichAssetDetails>)

/**
 * Albums and their items from the Immich server, kept in [storeDir] so they show at once and offline.
 * A refresh that fails leaves what is stored untouched.
 */
class AlbumRepository(
    private val client: ImmichClient,
    private val local: LocalFiles,
    private val storeDir: File,
    private val zone: Flow<ZoneId>,
) {
    /** Stored list at once (null if never loaded), then the server's after each successful refresh. */
    fun albums(): Flow<List<ImmichAlbum>?> = flow {
        emit(readAlbums())
        refreshing { client.albums() }?.let {
            writeAtomically(albumsFile(), albumsToJson(it).toString(), TAG)
            emit(albumsInDisplayOrder(it))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * The album's items, stored first, refreshed from the server, twins re-resolved on every MediaStore
     * change, ordered again in each new [zone], which comes with them.
     */
    fun albumItems(albumId: String): Flow<Timeline?> = channelFlow {
        val data = MutableStateFlow(readAlbum(albumId))
        launch {
            refreshing { AlbumData(client.albumAssets(albumId), client.albumAssetDetails(albumId)) }?.let {
                writeAtomically(albumFile(albumId), albumDataToJson(it).toString(), TAG)
                data.value = it
            }
        }
        combine(data, local.changes().onStart { emit(Unit) }, zone) { current, _, zone -> current?.let { Timeline(resolved(it, zone), zone) } }
            .collect { send(it) }
    }.flowOn(Dispatchers.IO)

    /** Details for the info panel: the stored album details, else (none stored for the asset yet) GET /assets/{id}. */
    suspend fun details(assetId: String): ImmichAssetDetails =
        withContext(Dispatchers.IO) { storedDetails(assetId) } ?: client.assetDetails(assetId)

    /**
     * Drops all stored album data (on disconnect). Callers must stop collecting the album flows first:
     * an in-flight refresh would otherwise write its files again.
     */
    fun clear() {
        storeDir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun resolved(data: AlbumData, zone: ZoneId): List<MediaItem> {
        val candidates = if (data.details.isEmpty()) emptyList() else local.named(data.details.map { it.originalFileName })
        val twins = data.details.mapNotNull { d -> matchLocalTwin(d, candidates)?.let { d.id to it } }.toMap()
        return albumItems(data.assets, data.details.associateBy { it.id }, twins, zone)
    }

    /** The server's answer, or null (logged once) when it cannot be had or read. */
    private suspend fun <T> refreshing(fetch: suspend () -> T): T? = try {
        fetch()
    } catch (e: IOException) {
        Log.i(TAG, "Refresh failed, keeping stored data: $e")
        null
    }

    private fun albumsFile() = File(storeDir, "albums.json")
    private fun albumFile(albumId: String) = File(storeDir, "album-$albumId.json")

    private fun readAlbums(): List<ImmichAlbum>? = readStored(albumsFile(), TAG) { text ->
        albumsInDisplayOrder(JSONArray(text).objects().map(::albumFromJson))
    }

    private fun readAlbum(albumId: String): AlbumData? = readStored(albumFile(albumId), TAG) { albumDataFromJson(JSONObject(it)) }

    private fun storedDetails(assetId: String): ImmichAssetDetails? =
        storeDir.listFiles { f -> f.name.startsWith("album-") }.orEmpty()
            .firstNotNullOfOrNull { f -> readStored(f, TAG) { albumDataFromJson(JSONObject(it)) }?.details?.firstOrNull { it.id == assetId } }
}

private fun albumsToJson(albums: List<ImmichAlbum>) = JSONArray().apply {
    albums.forEach {
        put(
            JSONObject().put("id", it.id).put("name", it.name).put("assetCount", it.assetCount)
                .put("newestAt", it.newestAt?.toString()).put("coverAssetId", it.coverAssetId),
        )
    }
}

private fun albumFromJson(json: JSONObject) = ImmichAlbum(
    id = json.getString("id"),
    name = json.getString("name"),
    assetCount = json.getInt("assetCount"),
    newestAt = json.optStringOrNull("newestAt")?.let(Instant::parse),
    coverAssetId = json.optStringOrNull("coverAssetId"),
)

private fun albumDataToJson(data: AlbumData) = JSONObject()
    .put(
        "assets",
        JSONArray().apply { data.assets.forEach { put(assetToJson(it)) } },
    )
    .put("details", JSONArray().apply { data.details.forEach { put(detailsToJson(it)) } })

private fun albumDataFromJson(json: JSONObject) = AlbumData(
    assets = json.getJSONArray("assets").objects().map(::assetFromJson),
    details = json.getJSONArray("details").objects().map(::detailsFromJson),
)

package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.albumItems
import net.jkraemer.photos.core.albumsInDisplayOrder
import net.jkraemer.photos.core.matchLocalTwin
import org.json.JSONArray
import org.json.JSONException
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
) {
    /** Stored list at once (null if never loaded), then the server's after each successful refresh. */
    fun albums(): Flow<List<ImmichAlbum>?> = flow {
        emit(readAlbums())
        refreshing { client.albums() }?.let {
            writeAtomically(albumsFile(), albumsToJson(it).toString())
            emit(albumsInDisplayOrder(it))
        }
    }.flowOn(Dispatchers.IO)

    /** The album's items, stored first, refreshed from the server, twins re-resolved on every MediaStore change. */
    fun albumItems(albumId: String): Flow<List<MediaItem>?> = channelFlow {
        val data = MutableStateFlow(readAlbum(albumId))
        launch {
            refreshing { AlbumData(client.albumAssets(albumId), client.albumAssetDetails(albumId)) }?.let {
                writeAtomically(albumFile(albumId), albumDataToJson(it).toString())
                data.value = it
            }
        }
        data.combine(local.changes().onStart { emit(Unit) }) { current, _ -> current }
            .map { it?.let { resolved(it) } }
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

    private suspend fun resolved(data: AlbumData): List<MediaItem> {
        val candidates = if (data.details.isEmpty()) emptyList() else local.named(data.details.map { it.originalFileName })
        val twins = data.details.mapNotNull { d -> matchLocalTwin(d, candidates)?.let { d.id to it.mediaStoreId } }.toMap()
        return albumItems(data.assets, data.details.associateBy { it.id }, twins, ZoneId.systemDefault())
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

    private fun readAlbums(): List<ImmichAlbum>? = readStored(albumsFile()) { text ->
        albumsInDisplayOrder(JSONArray(text).objects().map(::albumFromJson))
    }

    private fun readAlbum(albumId: String): AlbumData? = readStored(albumFile(albumId)) { albumDataFromJson(JSONObject(it)) }

    private fun storedDetails(assetId: String): ImmichAssetDetails? =
        storeDir.listFiles { f -> f.name.startsWith("album-") }.orEmpty()
            .firstNotNullOfOrNull { f -> readStored(f) { albumDataFromJson(JSONObject(it)) }?.details?.firstOrNull { it.id == assetId } }

    /** A missing or unreadable file counts as nothing stored. */
    private fun <T> readStored(file: File, parse: (String) -> T): T? =
        if (!file.exists()) null else try {
            parse(file.readText())
        } catch (e: JSONException) {
            Log.i(TAG, "Ignoring unreadable ${file.name}: $e")
            null
        } catch (e: DateTimeParseException) {
            Log.i(TAG, "Ignoring unreadable ${file.name}: $e")
            null
        } catch (e: IOException) {
            Log.i(TAG, "Ignoring unreadable ${file.name}: $e")
            null
        }

    /**
     * A crash mid-write leaves the old file in place. A write that fails is logged and skipped:
     * the fresh data is still shown, it just is not stored.
     */
    private fun writeAtomically(file: File, text: String) {
        var temp: File? = null
        try {
            storeDir.mkdirs()
            temp = File.createTempFile("write-", ".tmp", storeDir)
            temp.writeText(text)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            Log.i(TAG, "Could not store ${file.name}: $e")
            temp?.delete()
        }
    }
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
        JSONArray().apply {
            data.assets.forEach {
                put(
                    JSONObject().put("id", it.id).put("takenAt", it.takenAt.toString())
                        .put("isImage", it.isImage).put("durationMs", it.durationMs)
                        .put("utcOffsetSeconds", it.utcOffset?.totalSeconds)
                        .put("stackCount", it.stackCount),
                )
            }
        },
    )
    .put("details", JSONArray().apply { data.details.forEach { put(detailsToJson(it)) } })

private fun albumDataFromJson(json: JSONObject) = AlbumData(
    assets = json.getJSONArray("assets").objects().map {
        ImmichAsset(
            id = it.getString("id"),
            takenAt = Instant.parse(it.getString("takenAt")),
            isImage = it.getBoolean("isImage"),
            durationMs = it.getLong("durationMs"),
            utcOffset = if (it.isNull("utcOffsetSeconds")) null else ZoneOffset.ofTotalSeconds(it.getInt("utcOffsetSeconds")),
            stackCount = if (it.isNull("stackCount")) null else it.getInt("stackCount"),
        )
    },
    details = json.getJSONArray("details").objects().map(::detailsFromJson),
)

private fun detailsToJson(d: ImmichAssetDetails) = JSONObject()
    .put("id", d.id).put("originalFileName", d.originalFileName).put("mimeType", d.mimeType)
    .put("sizeBytes", d.sizeBytes).put("width", d.width).put("height", d.height)
    .put("takenAt", d.takenAt.toString()).put("make", d.make).put("model", d.model)
    .put("lensModel", d.lensModel).put("focalLengthMm", d.focalLengthMm).put("fNumber", d.fNumber)
    .put("exposureTimeSeconds", d.exposureTimeSeconds).put("iso", d.iso)
    .put("latitude", d.latitude).put("longitude", d.longitude)

private fun detailsFromJson(json: JSONObject) = ImmichAssetDetails(
    id = json.getString("id"),
    originalFileName = json.getString("originalFileName"),
    mimeType = json.getString("mimeType"),
    sizeBytes = json.optLongOrNull("sizeBytes"),
    width = json.optIntOrNull("width"),
    height = json.optIntOrNull("height"),
    takenAt = Instant.parse(json.getString("takenAt")),
    make = json.optStringOrNull("make"),
    model = json.optStringOrNull("model"),
    lensModel = json.optStringOrNull("lensModel"),
    focalLengthMm = json.optDoubleOrNull("focalLengthMm"),
    fNumber = json.optDoubleOrNull("fNumber"),
    exposureTimeSeconds = json.optDoubleOrNull("exposureTimeSeconds"),
    iso = json.optIntOrNull("iso"),
    latitude = json.optDoubleOrNull("latitude"),
    longitude = json.optDoubleOrNull("longitude"),
)

package net.jkraemer.photos.immich

import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.DNG_MIME_TYPE
import net.jkraemer.photos.core.ImmichAlbum
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.ImmichSearchHit
import net.jkraemer.photos.core.MonthCount
import net.jkraemer.photos.core.PhotoFacts
import net.jkraemer.photos.core.ServerVersion
import net.jkraemer.photos.core.TextBox
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

sealed interface ConnectionCheck {
    data object Ok : ConnectionCheck
    data object Unreachable : ConnectionCheck
    data class UnsupportedVersion(val version: ServerVersion) : ConnectionCheck
    data object KeyRejected : ConnectionCheck
    data object MissingPermission : ConnectionCheck
}

/** A request after the connection check failed: a non-2xx answer, or a 2xx one that cannot be read. */
open class ImmichException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The server refused the request because the API key lacks the permission it needs. */
class ImmichPermissionException(message: String) : ImmichException(message)

/** An answer to a request that may carry `If-None-Match`; [serverDate] is the server's clock at the answer. */
sealed interface Conditional<out T> {
    val serverDate: Instant

    data class NotModified(override val serverDate: Instant) : Conditional<Nothing>
    data class Fresh<T>(val value: T, val etag: String?, override val serverDate: Instant) : Conditional<T>
}

private const val SEARCH_PAGE_SIZE = 1000
private const val NAMES_PER_SEARCH = 500
private const val LIBRARY_PARAMS = "visibility=timeline&withPartners=false&withStacked=true"

/**
 * Reads albums, album membership and asset metadata from an Immich server.
 * [http] must carry [net.jkraemer.photos.media.ApiKeyInterceptor] as a network
 * interceptor: every request is tagged with the connection it is meant for,
 * whose key the interceptor adds, so [check] can try a connection that is not stored yet.
 */
class ImmichClient(private val http: Call.Factory, private val connection: () -> ImmichConnection?) {

    suspend fun check(candidate: ImmichConnection): ConnectionCheck = withContext(Dispatchers.IO) {
        if (candidate.serverUrl.toHttpUrlOrNull() == null) return@withContext ConnectionCheck.Unreachable
        try {
            val version = http.newCall(get(candidate, "/api/server/version")).execute().use {
                if (!it.isSuccessful) return@withContext ConnectionCheck.Unreachable
                parseVersion(JSONObject(it.body!!.string()))
            }
            if (!version.isSupported) return@withContext ConnectionCheck.UnsupportedVersion(version)
            http.newCall(get(candidate, "/api/albums")).execute().use {
                when {
                    it.code == 401 -> ConnectionCheck.KeyRejected
                    it.code == 403 -> ConnectionCheck.MissingPermission
                    it.isSuccessful -> ConnectionCheck.Ok
                    else -> ConnectionCheck.Unreachable
                }
            }
        } catch (_: IOException) {
            ConnectionCheck.Unreachable
        } catch (_: JSONException) {
            ConnectionCheck.Unreachable
        }
    }

    suspend fun albums(): List<ImmichAlbum> = getJson("/api/albums") { body ->
        JSONArray(body).objects().map {
            ImmichAlbum(
                id = it.getString("id"),
                name = it.getString("albumName"),
                assetCount = it.getInt("assetCount"),
                newestAt = it.optStringOrNull("endDate")?.let(Instant::parse),
                coverAssetId = it.optStringOrNull("albumThumbnailAssetId"),
            )
        }
    }

    /** The album's members as its timeline lists them, which includes other users' photos. */
    suspend fun albumAssets(albumId: String): List<ImmichAsset> {
        val buckets = getJson("/api/timeline/buckets?albumId=$albumId") { body ->
            JSONArray(body).objects().map { it.getString("timeBucket") }
        }
        return buckets.flatMap { bucket ->
            getJson("/api/timeline/bucket?albumId=$albumId&timeBucket=$bucket") { body -> parseBucket(JSONObject(body)) }
        }
    }

    /**
     * File names, sizes and EXIF of the album's assets, other users' included,
     * from metadata search; membership comes from [albumAssets].
     */
    suspend fun albumAssetDetails(albumId: String): List<ImmichAssetDetails> =
        searchAll(JSONObject().put("albumIds", JSONObject().put("any", JSONArray().put(albumId))), ::parseDetails)

    /** The months of the library timeline with their asset counts. */
    suspend fun timelineOverview(etag: String?): Conditional<List<MonthCount>> =
        conditional("/api/timeline/buckets?$LIBRARY_PARAMS", etag) { body ->
            JSONArray(body).objects().map { MonthCount(it.getString("timeBucket"), it.getInt("count")) }
        }

    /** One month of the library timeline; [month] is a bucket key from [timelineOverview]. */
    suspend fun timelineMonth(month: String, etag: String?): Conditional<List<ImmichAsset>> =
        conditional("/api/timeline/bucket?timeBucket=$month&$LIBRARY_PARAMS", etag) { body ->
            parseBucket(JSONObject(body))
        }

    /** Every asset changed after [after], trashed ones included. */
    suspend fun changedSince(after: Instant): List<ImmichSearchHit> =
        searchAll(JSONObject().put("updatedAt", JSONObject().put("gt", after.toString())), ::parseHit)

    /** Assets with any of [names] as file name, whatever their visibility, so archived twins count. */
    suspend fun assetsNamed(names: Collection<String>): List<ImmichSearchHit> =
        names.chunked(NAMES_PER_SEARCH).flatMap { chunk ->
            searchAll(
                JSONObject().put("originalFileName", JSONObject().put("in", JSONArray(chunk))),
                ::parseHit,
            )
        }

    /** The timeline's DNG files, which the grid treats as the raw half of a camera RAW pair. */
    suspend fun dngAssetIds(): Set<String> =
        searchAll(
            JSONObject()
                .put("originalFileName", JSONObject().put("endsWith", ".dng"))
                .put("visibility", JSONObject().put("eq", "timeline")),
            ::parseDetails,
        ).filter { it.mimeType == DNG_MIME_TYPE }.map { it.id }.toSet()

    /** The visible text boxes Immich's OCR found in the photo, as normalised corners. */
    suspend fun textBoxes(assetId: String): List<TextBox> = getJson("/api/assets/$assetId/ocr") { body ->
        JSONArray(body).objects().filter { it.getBoolean("isVisible") }.map {
            TextBox(
                x = (1..4).map { corner -> it.getDouble("x$corner").toFloat() },
                y = (1..4).map { corner -> it.getDouble("y$corner").toFloat() },
            )
        }
    }

    /** Asset id to MIME type of the timeline's assets taken from [from] up to [to]. */
    suspend fun mimeTypes(from: Instant, to: Instant): Map<String, String> =
        searchAll(
            JSONObject()
                .put("takenAt", JSONObject().put("gte", from.toString()).put("lt", to.toString()))
                .put("visibility", JSONObject().put("eq", "timeline")),
            parse = { it.getString("id") to it.getString("originalMimeType") },
            withExif = false,
        ).toMap()

    /** Hidden stack member id to the stack's primary id; empty when the key may not read stacks. */
    suspend fun stacks(): Map<String, String> = withContext(Dispatchers.IO) {
        http.newCall(get(requireConnection(), "/api/stacks")).execute().use { response ->
            if (response.code == 403) return@withContext emptyMap()
            if (!response.isSuccessful) throw ImmichException("/api/stacks: HTTP ${response.code}")
            readBody(response) { body ->
                JSONArray(body).objects().flatMap { stack ->
                    val primary = stack.getString("primaryAssetId")
                    stack.getJSONArray("assets").objects().map { it.getString("id") }
                        .filter { it != primary }.map { it to primary }
                }.toMap()
            }
        }
    }

    /** Moves the assets to the server's trash, where they can be restored; needs the key's `asset.delete` permission. */
    suspend fun trash(assetIds: Set<String>) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("ids", JSONArray(assetIds)).put("force", false)
        http.newCall(delete("/api/assets", body.toString())).execute().use { response ->
            val path = response.request.url.encodedPath
            when {
                response.code == 403 -> throw ImmichPermissionException("$path: HTTP 403")
                !response.isSuccessful -> throw ImmichException("$path: HTTP ${response.code}")
            }
        }
    }

    suspend fun assetDetails(assetId: String): ImmichAssetDetails =
        getJson("/api/assets/$assetId") { parseDetails(JSONObject(it)) }

    fun thumbnailUrl(assetId: String) = assetUrl(assetId, "/thumbnail?size=thumbnail")
    fun previewUrl(assetId: String) = assetUrl(assetId, "/thumbnail?size=preview")
    fun fullsizeUrl(assetId: String) = assetUrl(assetId, "/thumbnail?size=fullsize")
    fun originalUrl(assetId: String) = assetUrl(assetId, "/original")
    fun playbackUrl(assetId: String) = assetUrl(assetId, "/video/playback")

    private fun assetUrl(assetId: String, suffix: String) = "${requireConnection().serverUrl}/api/assets/$assetId$suffix"

    private fun requireConnection() = connection() ?: throw ImmichException("No Immich connection")

    private fun get(c: ImmichConnection, path: String) =
        Request.Builder().url(c.serverUrl + path).tag(ImmichConnection::class.java, c).build()

    private fun post(path: String, json: String) = withJson("POST", path, json)

    private fun delete(path: String, json: String) = withJson("DELETE", path, json)

    private fun withJson(method: String, path: String, json: String): Request {
        val c = requireConnection()
        return Request.Builder().url(c.serverUrl + path).tag(ImmichConnection::class.java, c)
            .method(method, json.toRequestBody("application/json".toMediaType())).build()
    }

    private suspend fun <T> getJson(path: String, parse: (String) -> T): T =
        send(get(requireConnection(), path), parse)

    /** Pages through metadata search with [filter], asking for EXIF if [withExif], mapping every item with [parse]. */
    private suspend fun <T> searchAll(filter: JSONObject, parse: (JSONObject) -> T, withExif: Boolean = true): List<T> {
        val results = mutableListOf<T>()
        var cursor: String? = null
        do {
            val request = JSONObject().put("filter", filter).put("withExif", withExif).put("size", SEARCH_PAGE_SIZE)
            cursor?.let { request.put("cursor", it) }
            val (items, next) = send(post("/api/search/metadata", request.toString())) { body ->
                val page = JSONObject(body).getJSONObject("assets")
                page.getJSONArray("items").objects().map(parse) to page.optStringOrNull("nextCursor")
            }
            results += items
            cursor = next
        } while (cursor != null)
        return results
    }

    /** Like [getJson], but sends [etag] and answers 304 as [Conditional.NotModified] instead of failing. */
    private suspend fun <T> conditional(path: String, etag: String?, parse: (String) -> T): Conditional<T> =
        withContext(Dispatchers.IO) {
            val request = get(requireConnection(), path).newBuilder()
                .apply { etag?.let { header("If-None-Match", it) } }.build()
            http.newCall(request).execute().use { response ->
                if (response.code != 304 && !response.isSuccessful) throw ImmichException("$path: HTTP ${response.code}")
                val serverDate = response.headers.getDate("Date")?.toInstant()
                    ?: throw ImmichException("$path: no Date header")
                if (response.code == 304) return@use Conditional.NotModified(serverDate)
                Conditional.Fresh(readBody(response, parse), response.header("ETag"), serverDate)
            }
        }

    /** Callers catch [IOException] only: an answer [parse] cannot read is an [ImmichException] too. */
    private suspend fun <T> send(request: Request, parse: (String) -> T): T = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { response ->
            val path = request.url.encodedPath
            if (!response.isSuccessful) throw ImmichException("$path: HTTP ${response.code}")
            readBody(response, parse)
        }
    }

    private fun <T> readBody(response: Response, parse: (String) -> T): T = try {
        parse(response.body!!.string())
    } catch (e: JSONException) {
        throw ImmichException("${response.request.url.encodedPath}: unreadable answer", e)
    } catch (e: DateTimeException) {
        throw ImmichException("${response.request.url.encodedPath}: unreadable answer", e)
    }
}

private fun parseVersion(json: JSONObject) =
    ServerVersion(json.getInt("major"), json.getInt("minor"), json.getInt("patch"))

/** The bucket is a set of parallel column arrays; its timestamps carry no zone and are UTC. */
private fun parseBucket(json: JSONObject): List<ImmichAsset> {
    val ids = json.getJSONArray("id")
    val createdAt = json.getJSONArray("fileCreatedAt")
    val isImage = json.getJSONArray("isImage")
    val duration = json.getJSONArray("duration")
    val offsetHours = json.optJSONArray("localOffsetHours")
    val stack = json.optJSONArray("stack")
    val ratio = json.optJSONArray("ratio")
    val city = json.optJSONArray("city")
    val country = json.optJSONArray("country")
    val isFavorite = json.optJSONArray("isFavorite")
    val thumbhash = json.optJSONArray("thumbhash")
    val hasFacts = listOf(ratio, city, country, isFavorite, thumbhash).any { it != null }
    return (0 until ids.length()).map {
        ImmichAsset(
            id = ids.getString(it),
            takenAt = LocalDateTime.parse(createdAt.getString(it)).toInstant(ZoneOffset.UTC),
            isImage = isImage.getBoolean(it),
            durationMs = if (duration.isNull(it)) 0 else duration.getLong(it),
            utcOffset = offsetHours?.takeUnless { h -> h.isNull(it) }
                ?.let { h -> ZoneOffset.ofTotalSeconds((h.getDouble(it) * 3600).roundToInt()) },
            // A stack entry is [primary asset id, asset count]; the count may arrive as a string.
            stackCount = stack?.optJSONArray(it)?.optString(1)?.toIntOrNull(),
            facts = if (!hasFacts) null else PhotoFacts(
                ratio = ratio?.takeUnless { r -> r.isNull(it) }?.getDouble(it)?.toFloat(),
                city = city.stringAt(it),
                country = country.stringAt(it),
                isFavorite = isFavorite?.optBoolean(it, false) ?: false,
                thumbhash = thumbhash.stringAt(it),
            ),
        )
    }
}

private fun JSONArray?.stringAt(index: Int): String? = this?.takeUnless { it.isNull(index) }?.getString(index)

private fun parseDetails(json: JSONObject): ImmichAssetDetails {
    val exif = json.optJSONObject("exifInfo") ?: JSONObject()
    return ImmichAssetDetails(
        id = json.getString("id"),
        originalFileName = json.getString("originalFileName"),
        mimeType = json.getString("originalMimeType"),
        sizeBytes = exif.optLongOrNull("fileSizeInByte"),
        width = json.optIntOrNull("width"),
        height = json.optIntOrNull("height"),
        takenAt = Instant.parse(json.getString("fileCreatedAt")),
        make = exif.optStringOrNull("make"),
        model = exif.optStringOrNull("model"),
        lensModel = exif.optStringOrNull("lensModel"),
        focalLengthMm = exif.optDoubleOrNull("focalLength"),
        fNumber = exif.optDoubleOrNull("fNumber"),
        exposureTimeSeconds = exif.optStringOrNull("exposureTime")?.let(::exposureSeconds),
        iso = exif.optIntOrNull("iso"),
        latitude = exif.optDoubleOrNull("latitude"),
        longitude = exif.optDoubleOrNull("longitude"),
    )
}

/** `localDateTime` is the wall-clock time at the place of capture, written with a Z suffix though it is not UTC. */
private fun parseHit(json: JSONObject) = ImmichSearchHit(
    details = parseDetails(json),
    updatedAt = Instant.parse(json.getString("updatedAt")),
    month = json.getString("localDateTime").take(7) + "-01",
    isTrashed = json.getBoolean("isTrashed"),
)

/** Immich sends the exposure as text: a fraction such as "1/1058" or a decimal such as "0.5". */
private fun exposureSeconds(text: String): Double? {
    val parts = text.split('/')
    return if (parts.size == 2) {
        val numerator = parts[0].toDoubleOrNull()
        val denominator = parts[1].toDoubleOrNull()
        if (numerator == null || denominator == null || denominator == 0.0) null else numerator / denominator
    } else {
        text.toDoubleOrNull()
    }
}

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

internal fun JSONObject.optStringOrNull(name: String) = if (isNull(name)) null else getString(name)
internal fun JSONObject.optIntOrNull(name: String) = if (isNull(name)) null else getInt(name)
internal fun JSONObject.optLongOrNull(name: String) = if (isNull(name)) null else getLong(name)
internal fun JSONObject.optDoubleOrNull(name: String) = if (isNull(name)) null else getDouble(name)

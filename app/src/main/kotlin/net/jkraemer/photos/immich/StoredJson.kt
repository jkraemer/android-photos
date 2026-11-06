package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.ImmichAssetDetails
import net.jkraemer.photos.core.PhotoFacts
import org.json.JSONException
import org.json.JSONObject

/** A missing or unreadable file counts as nothing stored; an unreadable one is logged under [tag]. */
internal fun <T> readStored(file: File, tag: String, parse: (String) -> T): T? =
    if (!file.exists()) null else try {
        parse(file.readText())
    } catch (e: JSONException) {
        Log.i(tag, "Ignoring unreadable ${file.name}: $e")
        null
    } catch (e: DateTimeParseException) {
        Log.i(tag, "Ignoring unreadable ${file.name}: $e")
        null
    } catch (e: IOException) {
        Log.i(tag, "Ignoring unreadable ${file.name}: $e")
        null
    }

/**
 * A crash mid-write leaves the old file in place. A write that fails is logged under [tag] and
 * skipped, and false tells the caller the file still holds what it held before.
 */
internal fun writeAtomically(file: File, text: String, tag: String): Boolean {
    var temp: File? = null
    return try {
        val dir = file.parentFile!!
        dir.mkdirs()
        temp = File.createTempFile("write-", ".tmp", dir)
        temp.writeText(text)
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (e: IOException) {
        Log.i(tag, "Could not store ${file.name}: $e")
        temp?.delete()
        false
    }
}

internal fun assetToJson(asset: ImmichAsset) = JSONObject()
    .put("id", asset.id).put("takenAt", asset.takenAt.toString())
    .put("isImage", asset.isImage).put("durationMs", asset.durationMs)
    .put("utcOffsetSeconds", asset.utcOffset?.totalSeconds)
    .put("stackCount", asset.stackCount)
    .put("facts", asset.facts?.let(::factsToJson) ?: JSONObject.NULL)

private fun factsToJson(f: PhotoFacts) = JSONObject()
    .put("ratio", f.ratio?.toDouble()).put("city", f.city).put("country", f.country)
    .put("isFavorite", f.isFavorite).put("thumbhash", f.thumbhash)

private fun factsFromJson(json: JSONObject) = PhotoFacts(
    ratio = if (json.isNull("ratio")) null else json.getDouble("ratio").toFloat(),
    city = if (json.isNull("city")) null else json.getString("city"),
    country = if (json.isNull("country")) null else json.getString("country"),
    isFavorite = json.getBoolean("isFavorite"),
    thumbhash = if (json.isNull("thumbhash")) null else json.getString("thumbhash"),
)

internal fun assetFromJson(json: JSONObject) = ImmichAsset(
    id = json.getString("id"),
    takenAt = Instant.parse(json.getString("takenAt")),
    isImage = json.getBoolean("isImage"),
    durationMs = json.getLong("durationMs"),
    utcOffset = if (json.isNull("utcOffsetSeconds")) null else ZoneOffset.ofTotalSeconds(json.getInt("utcOffsetSeconds")),
    stackCount = if (json.isNull("stackCount")) null else json.getInt("stackCount"),
    facts = json.optJSONObject("facts")?.let(::factsFromJson),
)

internal fun detailsToJson(d: ImmichAssetDetails) = JSONObject()
    .put("id", d.id).put("originalFileName", d.originalFileName).put("mimeType", d.mimeType)
    .put("sizeBytes", d.sizeBytes).put("width", d.width).put("height", d.height)
    .put("takenAt", d.takenAt.toString()).put("make", d.make).put("model", d.model)
    .put("lensModel", d.lensModel).put("focalLengthMm", d.focalLengthMm).put("fNumber", d.fNumber)
    .put("exposureTimeSeconds", d.exposureTimeSeconds).put("iso", d.iso)
    .put("latitude", d.latitude).put("longitude", d.longitude)

internal fun detailsFromJson(json: JSONObject) = ImmichAssetDetails(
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

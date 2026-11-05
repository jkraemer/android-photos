package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.Month
import net.jkraemer.photos.core.PhotoCheck
import net.jkraemer.photos.core.looksLikeDocument
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "PhotoChecks"
private const val SCREENSHOT_MIME_TYPE = "image/png"

/** The earliest and latest clocks a photo's own offset can follow, so a month's range covers all of its photos. */
private val EARLIEST_OFFSET = ZoneOffset.ofHours(14)
private val LATEST_OFFSET = ZoneOffset.ofHours(-12)

/** [serverUrl]'s checks as stored. */
private data class StoredChecks(val serverUrl: String, val checks: Map<MediaId, PhotoCheck>)

/**
 * What the Immich server tells about photos beyond the timeline, found out in the background and kept
 * in `checks.json` in the timeline's [storeDir], so it is cleared with the timeline. A server photo's
 * MIME type comes from one search per month, a pick's text from its OCR result; a phone-only photo is
 * never asked about, its MIME type is known from the phone. [server] is the connected server's URL,
 * null without a connection. Checks belong to the server they came from: another server's are not
 * loaded, and a refinement whose server is switched while it runs stores nothing.
 */
class PhotoChecks(
    private val client: ImmichClient,
    private val storeDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val server: () -> String?,
) {
    private val _checks = MutableStateFlow<Map<MediaId, PhotoCheck>>(emptyMap())

    /** Every photo checked so far, by id; empty until [load] or a refinement finds some. */
    val checks: StateFlow<Map<MediaId, PhotoCheck>> = _checks.asStateFlow()

    /** Guards the fields below; a refinement commits under it. */
    private val lock = Mutex()
    private var stored: StoredChecks? = null
    private var loaded = false

    /** Months being refined; a refinement asked for one of them meanwhile is dropped. */
    private val refining = mutableSetOf<YearMonth>()

    /** Reads the stored checks, once; another server's count as nothing stored. */
    suspend fun load() {
        lock.withLock {
            if (loaded) return
            stored = withContext(Dispatchers.IO) { readStored(checksFile(), TAG) { checksFromJson(JSONObject(it)) } }
                ?.takeIf { it.serverUrl == server() }
            loaded = true
            _checks.value = stored?.checks.orEmpty()
        }
    }

    /**
     * Checks [month]'s [picks] in the background and returns at once: the month's server photos without a
     * check get their MIME types, then each pick not checked yet its OCR result. What was found is stored
     * and emitted once, even when a request fails partway; the failure is logged and the rest is asked
     * again by a later call. Returns without doing anything while [month] is being refined already.
     */
    fun refine(month: Month, picks: List<MediaItem>) {
        synchronized(refining) { if (!refining.add(month.yearMonth)) return }
        scope.launch {
            try {
                server()?.let { refineOnce(it, month, picks) }
            } finally {
                synchronized(refining) { refining -= month.yearMonth }
            }
        }
    }

    private suspend fun refineOnce(serverUrl: String, month: Month, picks: List<MediaItem>) {
        load()
        val known = lock.withLock { checksOf(serverUrl) }
        val found = mutableMapOf<MediaId, PhotoCheck>()
        try {
            if (month.items.any { it.id is MediaId.Remote && it.id !in known }) {
                val (from, to) = rangeOf(month.yearMonth)
                client.mimeTypes(from, to).forEach { (assetId, mimeType) ->
                    found[MediaId.Remote(assetId)] = PhotoCheck(isScreenshot = mimeType == SCREENSHOT_MIME_TYPE, isDocument = null)
                }
            }
            for (pick in picks) {
                val check = found[pick.id] ?: known[pick.id]
                val isScreenshot = check?.isScreenshot ?: (pick.mimeType == SCREENSHOT_MIME_TYPE)
                // A screenshot is left out of the picks anyway, so its text does not matter.
                if (check?.isDocument != null || isScreenshot) continue
                val assetId = pick.serverAssetId ?: continue
                found[pick.id] = PhotoCheck(isScreenshot, isDocument = looksLikeDocument(client.textBoxes(assetId)))
            }
        } catch (e: IOException) {
            Log.i(TAG, "Checking ${month.yearMonth} failed, trying again later: $e")
        }
        if (found.isEmpty()) return
        lock.withLock {
            // The client asks whichever server is connected, so answers since a switch came from another one.
            if (server() != serverUrl) return
            val checks = merged(checksOf(serverUrl), found)
            val after = StoredChecks(serverUrl, checks)
            withContext(Dispatchers.IO) { writeAtomically(checksFile(), checksToJson(after).toString(), TAG) }
            stored = after
            _checks.value = checks
        }
    }

    private fun checksOf(serverUrl: String) = stored?.takeIf { it.serverUrl == serverUrl }?.checks.orEmpty()

    private fun checksFile() = File(storeDir, "checks.json")
}

/** The server's id for [this]: its own, or its server twin's; null for a photo only on the phone. */
private val MediaItem.serverAssetId: String?
    get() = (id as? MediaId.Remote)?.assetId ?: twinAssetId

/** From the start of [month] on the earliest clock to the start of the next on the latest, as `[from, to)`. */
private fun rangeOf(month: YearMonth): Pair<Instant, Instant> =
    month.atDay(1).atStartOfDay(EARLIEST_OFFSET).toInstant() to
        month.plusMonths(1).atDay(1).atStartOfDay(LATEST_OFFSET).toInstant()

/**
 * [found] over [checks]; a MIME result knows nothing of text, so it keeps a document check made meanwhile
 * by another month's refinement.
 */
private fun merged(checks: Map<MediaId, PhotoCheck>, found: Map<MediaId, PhotoCheck>): Map<MediaId, PhotoCheck> =
    checks + found.mapValues { (id, check) -> check.copy(isDocument = check.isDocument ?: checks[id]?.isDocument) }

private fun checksToJson(stored: StoredChecks) = JSONObject()
    .put("serverUrl", stored.serverUrl)
    .put(
        "checks",
        JSONArray().apply {
            stored.checks.forEach { (id, check) ->
                put(
                    JSONObject().put("id", id.key).put("isScreenshot", check.isScreenshot)
                        .put("isDocument", check.isDocument ?: JSONObject.NULL),
                )
            }
        },
    )

private fun checksFromJson(json: JSONObject) = StoredChecks(
    serverUrl = json.getString("serverUrl"),
    checks = json.getJSONArray("checks").objects().associate {
        MediaId.ofKey(it.getString("id")) to PhotoCheck(
            isScreenshot = it.getBoolean("isScreenshot"),
            isDocument = if (it.isNull("isDocument")) null else it.getBoolean("isDocument"),
        )
    },
)

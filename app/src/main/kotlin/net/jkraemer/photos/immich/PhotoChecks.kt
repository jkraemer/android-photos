package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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

/**
 * Months asking the server at once. A first fling through the months asks for every month it passes;
 * all at once that would be hundreds of requests together, which the server answers no sooner.
 */
private const val CONCURRENT_REFINEMENTS = 2

/**
 * Months waiting to be refined, a few more than fit on screen. A fling asks for every month it passes,
 * and the months asked for longest ago are long scrolled past; each is asked for again once shown again.
 */
private const val WAITING_REFINEMENTS = 6

/**
 * How long found checks wait to be stored while months are still being checked. The file holds every
 * check, so storing it after each month would rewrite it hundreds of times in a first fling; a crash
 * loses only checks that are asked again.
 */
private const val STORE_DELAY_MS = 2_000L

/** The earliest and latest clocks a photo's own offset can follow, so a month's range covers all of its photos. */
private val EARLIEST_OFFSET = ZoneOffset.ofHours(14)
private val LATEST_OFFSET = ZoneOffset.ofHours(-12)

/** One call of [PhotoChecks.refine], made while the checks were in their [generation]. */
private class Refinement(val month: Month, val picks: List<MediaItem>, val generation: Int)

/** [serverUrl]'s checks as stored. */
private data class StoredChecks(val serverUrl: String, val checks: Map<MediaId, PhotoCheck>)

/**
 * What the Immich server tells about photos beyond the timeline, found out in the background and kept
 * in `checks.json` in the timeline's [storeDir], so it is cleared with the timeline. A server photo's
 * MIME type comes from one search per month, a pick's text from its OCR result; a phone-only photo is
 * never asked about, its MIME type is known from the phone. [server] is the connected server's URL,
 * null without a connection. Checks belong to the server they came from: another server's are not
 * loaded, and a refinement whose server is switched while it runs stores nothing; nor does one asked
 * for before a [clear].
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

    /** Counts the [clear]s, so a refinement asked for before one stores nothing; written under [lock]. */
    @Volatile private var generation = 0

    /** Whether [stored] holds checks not written yet, and the write waiting for [STORE_DELAY_MS]. */
    private var unwritten = false
    private var storing: Job? = null

    /** Months being refined, each with the latest call made for it meanwhile, which runs next. */
    private val refining = mutableMapOf<YearMonth, Refinement?>()

    /** Months not being refined yet, the one asked for last at the end; guarded with [refining]. */
    private val waiting = LinkedHashMap<YearMonth, Refinement>()

    /** Coroutines refining months, at most [CONCURRENT_REFINEMENTS]; guarded with [refining]. */
    private var workers = 0

    /**
     * Reads the stored checks, once the server is known: before, nothing tells whose they are, and a
     * refinement committing over an empty load would replace them. Another server's count as nothing stored.
     */
    suspend fun load() {
        lock.withLock {
            if (loaded) return
            val serverUrl = server() ?: return
            stored = withContext(Dispatchers.IO) { readStored(checksFile(), TAG) { checksFromJson(JSONObject(it)) } }
                ?.takeIf { it.serverUrl == serverUrl }
            loaded = true
            _checks.value = stored?.checks.orEmpty()
        }
    }

    /**
     * Forgets every check, stored and in memory, as the timeline they go with is cleared. Refinements
     * asked for before store nothing; the stored checks are read again once a server is known.
     */
    suspend fun clear() = withContext(NonCancellable) {
        lock.withLock {
            generation++
            storing?.cancel()
            storing = null
            unwritten = false
            withContext(Dispatchers.IO) { checksFile().delete() }
            stored = null
            loaded = false
            _checks.value = emptyMap()
        }
    }

    /**
     * Checks [month]'s [picks] in the background and returns at once: the month's server photos without a
     * check get their MIME types, then each pick not checked yet its OCR result. What was found is emitted
     * once, even when a request fails partway, and stored a little later, or once no month is left to
     * check; the failure is logged and the rest is asked again by a later call. While [month] is being
     * refined, the latest such call waits and runs after, since it usually brings picks recomputed from
     * what the running one found. Other months wait their turn, the one asked for last first; beyond
     * [WAITING_REFINEMENTS] the one asked for first is dropped.
     */
    fun refine(month: Month, picks: List<MediaItem>) {
        val key = month.yearMonth
        val call = Refinement(month, picks, generation)
        synchronized(refining) {
            if (key in refining) {
                refining[key] = call
                return
            }
            waiting.remove(key)
            waiting[key] = call
            if (waiting.size > WAITING_REFINEMENTS) waiting.remove(waiting.keys.first())
            if (workers == CONCURRENT_REFINEMENTS) return
            workers++
        }
        scope.launch {
            try {
                while (true) {
                    val next = synchronized(refining) {
                        val latest = waiting.keys.lastOrNull()
                        if (latest == null) {
                            workers--
                            null
                        } else {
                            refining[latest] = null
                            waiting.remove(latest)
                        }
                    } ?: break
                    refineMonth(next)
                }
            } catch (e: Throwable) {
                synchronized(refining) { workers-- }
                throw e
            }
            if (synchronized(refining) { workers == 0 }) storeNow()
        }
    }

    /** Refines [call]'s month, then again with each call made for it meanwhile. */
    private suspend fun refineMonth(call: Refinement) {
        val key = call.month.yearMonth
        try {
            var next: Refinement? = call
            while (next != null) {
                val current = next
                server()?.let { refineOnce(it, current) }
                // Taken and removed together, so a call made in between is never left waiting.
                next = synchronized(refining) { refining[key].also { if (it == null) refining -= key else refining[key] = null } }
            }
        } catch (e: Throwable) {
            synchronized(refining) { refining -= key }
            throw e
        }
    }

    private suspend fun refineOnce(serverUrl: String, call: Refinement) {
        if (call.generation != generation) return
        load()
        val found = asked(call.month, call.picks, lock.withLock { checksOf(serverUrl) })
        if (found.isEmpty()) return
        lock.withLock {
            // The client asks whichever server is connected, so answers since a switch came from another one.
            if (server() != serverUrl || call.generation != generation) return
            val checks = merged(checksOf(serverUrl), found)
            stored = StoredChecks(serverUrl, checks)
            _checks.value = checks
            unwritten = true
            if (storing == null) {
                storing = scope.launch {
                    delay(STORE_DELAY_MS)
                    lock.withLock {
                        storing = null
                        storeUnwritten()
                    }
                }
            }
        }
    }

    /** Writes the checks not written yet at once, rather than after [STORE_DELAY_MS]. */
    private suspend fun storeNow() = lock.withLock {
        storing?.cancel()
        storing = null
        storeUnwritten()
    }

    /** Writes [stored] if it holds checks not written yet; called under [lock]. */
    private suspend fun storeUnwritten() {
        val checks = stored?.takeIf { unwritten } ?: return
        unwritten = false
        withContext(Dispatchers.IO) { writeAtomically(checksFile(), checksToJson(checks).toString(), TAG) }
    }

    /** What the server says about [month] and [picks] beyond [known]; a failure keeps what came before it. */
    private suspend fun asked(month: Month, picks: List<MediaItem>, known: Map<MediaId, PhotoCheck>): Map<MediaId, PhotoCheck> {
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
        return found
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

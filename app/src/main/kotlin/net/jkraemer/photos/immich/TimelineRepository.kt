package net.jkraemer.photos.immich

import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.ImmichSearchHit
import net.jkraemer.photos.core.MonthCount
import net.jkraemer.photos.core.ServerTimeline
import net.jkraemer.photos.core.monthsToReload
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "TimelineRepository"
private const val DNG_MIME_TYPE = "image/dng"

/** Month keys name stored files, so only a plain date may become one. */
private val MONTH_KEY = Regex("""\d{4}-\d{2}-\d{2}""")

/** Changes are searched from a minute before the last overview, so a change on the server's clock edge is not missed. */
private val WATERMARK_OVERLAP = Duration.ofMinutes(1)

/** One month of the server timeline as last fetched, with the ETag that asks whether it changed. */
private data class StoredMonth(val etag: String?, val assets: List<ImmichAsset>)

/**
 * [serverUrl]'s timeline as last fetched, with what a refresh needs to ask only for changes: the overview's
 * ETag and counts, the server time changes are searched from, and the phone file names already looked up.
 * [months] holds every month of [counts].
 */
private data class StoredTimeline(
    val serverUrl: String,
    val overviewEtag: String?,
    val counts: List<MonthCount>,
    val watermark: Instant,
    val dngIds: Set<String>,
    val stackMembers: Map<String, String>,
    val lookedUpNames: Set<String>,
    val hits: List<ImmichSearchHit>,
    val months: Map<String, StoredMonth>,
) {
    fun toServerTimeline() =
        ServerTimeline(counts.flatMap { months.getValue(it.month).assets }, dngIds, stackMembers, hits)
}

/**
 * The Immich server's library timeline, kept in [storeDir] and refreshed cheaply: an unchanged server
 * costs one conditional overview and one change search, and only months that changed are fetched again.
 * A refresh that fails leaves what is stored untouched. [server] is the connected server's URL, null
 * without a connection. What is stored belongs to the server it came from: another server's is neither
 * shown nor refreshed from, and a refresh whose server is switched while it runs stores nothing.
 */
class TimelineRepository(
    private val client: ImmichClient,
    private val storeDir: File,
    private val server: () -> String?,
) {
    private val _timeline = MutableStateFlow<ServerTimeline?>(null)

    /** Null until [load] finds stored data or a refresh succeeds, and again after [clear]. */
    val timeline: StateFlow<ServerTimeline?> = _timeline.asStateFlow()

    /** Guards the fields below; a refresh commits under it, so a commit and [clear] never overlap. */
    private val lock = Mutex()
    private var stored: StoredTimeline? = null
    private var loaded = false
    private var running: Job? = null
    private var clearing = false

    /** Reads the stored timeline, once; another server's counts as nothing stored. */
    suspend fun load() {
        lock.withLock {
            if (loaded) return
            stored = withContext(Dispatchers.IO) { readTimeline() }?.takeIf { it.serverUrl == server() }
            loaded = true
            _timeline.value = stored?.toServerTimeline()
        }
    }

    /**
     * Asks the server what changed and stores it; [phoneNames] are the camera roll's file names, whose
     * server copies are looked up once each; names no longer on the phone are forgotten with their hits. Returns at once while another refresh or [clear] runs.
     * When the server is switched meanwhile, nothing is stored and the new server is asked instead:
     * a refresh asked for the new one while this one ran has returned without doing anything.
     */
    suspend fun refresh(phoneNames: Set<String>) {
        while (true) {
            val serverUrl = server() ?: return
            val started = coroutineScope {
                val job = launch(start = CoroutineStart.LAZY) { refreshOnce(serverUrl, phoneNames) }
                val free = lock.withLock { !clearing && runningOrStarted(job) == job }
                if (free) job.join() else job.cancel()
                free
            }
            if (!started || server() == serverUrl) return
        }
    }

    /**
     * Refreshes as [refresh] does, but waits for a refresh already running and then runs one of its own,
     * so the server is asked after the call. True when that refresh took in the server's answer, or
     * without a server, as there is nothing to ask; false when it failed, [clear] ran, or the server
     * was switched meanwhile.
     */
    suspend fun refreshed(phoneNames: Set<String>): Boolean {
        val serverUrl = server() ?: return true
        return coroutineScope {
            val own = async(start = CoroutineStart.LAZY) { refreshOnce(serverUrl, phoneNames) }
            while (true) {
                val current = lock.withLock { if (clearing) null else runningOrStarted(own) }
                if (current == null) {
                    own.cancel()
                    return@coroutineScope false
                }
                if (current == own) break
                current.join()
            }
            own.join()
            // clear() cancels it, and a cancelled refresh has taken in nothing.
            !own.isCancelled && own.await()
        }
    }

    /** Under [lock]: the refresh that runs; when none does, [job], started as the one that runs. */
    private fun runningOrStarted(job: Job): Job =
        running?.takeIf { it.isActive } ?: job.also {
            running = it
            it.start()
        }

    /**
     * Drops the stored timeline (on disconnect). A running refresh is cancelled and waited for, so it
     * cannot write after the files are gone; the whole of it runs to the end even if the caller is
     * cancelled, so refreshes are never left refused.
     */
    suspend fun clear() = withContext(NonCancellable) {
        val job = lock.withLock {
            clearing = true
            running?.apply { cancel() }
        }
        job?.join()
        lock.withLock {
            withContext(Dispatchers.IO) { storeDir.listFiles()?.forEach { it.delete() } }
            stored = null
            loaded = true
            _timeline.value = null
            clearing = false
        }
    }

    /** True when the server's answer was taken in, which shows even when not all of it could be stored. */
    private suspend fun refreshOnce(serverUrl: String, phoneNames: Set<String>): Boolean {
        load()
        val before = lock.withLock { stored }?.takeIf { it.serverUrl == serverUrl }
        val after = try {
            fetched(serverUrl, before, phoneNames)
        } catch (e: IOException) {
            Log.i(TAG, "Refresh failed, keeping stored data: $e")
            return false
        }
        lock.withLock {
            // clear() cancels under the lock: once it has, nothing may be written.
            currentCoroutineContext().ensureActive()
            // The client asks whichever server is connected, so answers since a switch came from another one.
            if (server() != serverUrl) return false
            // Unless all of it is on disk, the next refresh works from what the disk holds, so it
            // fetches again whatever could not be stored.
            if (withContext(Dispatchers.IO) { write(before, after) }) stored = after
            _timeline.value = after.toServerTimeline()
        }
        return true
    }

    /** The refreshed timeline; nothing is stored or shown until the whole of it is in hand. */
    private suspend fun fetched(serverUrl: String, before: StoredTimeline?, phoneNames: Set<String>): StoredTimeline {
        val overview = client.timelineOverview(before?.overviewEtag)
        val counts = when (overview) {
            is Conditional.Fresh -> overview.value
            is Conditional.NotModified -> before?.counts ?: throw ImmichException("Timeline unchanged, but none stored")
        }
        counts.firstOrNull { !MONTH_KEY.matches(it.month) }?.let { throw ImmichException("Unexpected month ${it.month}") }

        val changes: List<ImmichSearchHit>
        val dngIds: Set<String>
        val toReload: Set<String>
        if (before == null) {
            changes = emptyList()
            dngIds = client.dngAssetIds()
            toReload = counts.map { it.month }.toSet()
        } else {
            changes = client.changedSince(before.watermark)
            val (dngs, others) = changes.partition { it.details.mimeType == DNG_MIME_TYPE }
            dngIds = before.dngIds - others.map { it.details.id }.toSet() + dngs.map { it.details.id }
            val monthOf = before.months.flatMap { (month, m) -> m.assets.map { it.id to month } }.toMap()
            toReload = monthsToReload(before.counts, counts, changes, monthOf::get)
        }

        val months = counts.associate { (month, _) ->
            val storedMonth = before?.months?.get(month)
            month to if (month in toReload) reloaded(month, storedMonth) else storedMonth ?: throw ImmichException("Month $month unchanged, but none stored")
        }
        val stackMembers = client.stacks()

        // A hit this refresh did not see again, in the timeline, a change or a stack, may have been deleted
        // for good (trash off, or forced) without a trace; archived assets never show in the timeline at all.
        // Its phone file's name is looked up again, which replaces the hit, or drops the one that made the
        // file a twin.
        val seenIds = months.values.flatMap { m -> m.assets.map { it.id } }.toSet() + changes.map { it.details.id } +
            stackMembers.keys + stackMembers.values
        val unseenNames = before?.hits.orEmpty().filter { it.details.id !in seenIds }.map { it.details.originalFileName }.toSet()
        // Only the phone's current names are kept, so what is stored stays as large as the camera roll.
        val lookedUp = before?.lookedUpNames.orEmpty().intersect(phoneNames) - unseenNames
        val toLookUp = (phoneNames - lookedUp) + changes.map { it.details.originalFileName }.filter { it in phoneNames }
        val found = client.assetsNamed(toLookUp)
        val foundIds = found.map { it.details.id }.toSet()
        val changedById = changes.associateBy { it.details.id }
        val hits = (found + before?.hits.orEmpty().filter { it.details.originalFileName !in toLookUp && it.details.id !in foundIds })
            .map { changedById[it.details.id] ?: it }
            .filter { it.details.originalFileName in phoneNames }

        return StoredTimeline(
            serverUrl = serverUrl,
            overviewEtag = if (overview is Conditional.Fresh) overview.etag else before?.overviewEtag,
            counts = counts,
            watermark = overview.serverDate - WATERMARK_OVERLAP,
            dngIds = dngIds,
            stackMembers = stackMembers,
            lookedUpNames = lookedUp + toLookUp,
            hits = hits,
            months = months,
        )
    }

    private suspend fun reloaded(month: String, stored: StoredMonth?): StoredMonth =
        when (val answer = client.timelineMonth(month, stored?.etag)) {
            is Conditional.Fresh -> StoredMonth(answer.etag, answer.value)
            is Conditional.NotModified -> stored ?: throw ImmichException("Month $month unchanged, but none stored")
        }

    /**
     * Writes the months that changed, then the state that names them, then drops every other month
     * file (gone from the server, or another server's); true when all of it is stored. A month that
     * cannot be written keeps the old state on disk, which still leads the next refresh to everything
     * that changed since.
     */
    private fun write(before: StoredTimeline?, after: StoredTimeline): Boolean {
        val monthsWritten = after.months.all { (month, data) ->
            data == before?.months?.get(month) || writeAtomically(monthFile(month), monthToJson(data).toString(), TAG)
        }
        if (!monthsWritten || !writeAtomically(stateFile(), stateToJson(after).toString(), TAG)) return false
        val kept = after.months.keys.map { monthFile(it).name }.toSet()
        storeDir.listFiles { file -> file.name.startsWith("month-") && file.name !in kept }?.forEach { it.delete() }
        return true
    }

    private fun stateFile() = File(storeDir, "state.json")
    private fun monthFile(month: String) = File(storeDir, "month-$month.json")

    /**
     * A state file whose months are not all stored counts as nothing stored, and so does a store from before
     * assets carried photo facts: unchanged months answer 304, so it would never get them.
     */
    private fun readTimeline(): StoredTimeline? {
        val state = readStored(stateFile(), TAG) { stateFromJson(JSONObject(it)) } ?: return null
        val months = state.counts.associate { (month, _) ->
            if (!MONTH_KEY.matches(month)) return null
            month to (readStored(monthFile(month), TAG) { monthFromJson(JSONObject(it)) } ?: return null)
        }
        return state.copy(months = months)
    }
}

private fun monthToJson(month: StoredMonth) = JSONObject()
    .put("etag", month.etag)
    .put("assets", JSONArray().apply { month.assets.forEach { put(assetToJson(it)) } })

/** Null for a month stored before assets carried the `facts` key; an empty month is current. */
private fun monthFromJson(json: JSONObject): StoredMonth? {
    val assets = json.getJSONArray("assets").objects()
    if (assets.firstOrNull()?.has("facts") == false) return null
    return StoredMonth(etag = json.optStringOrNull("etag"), assets = assets.map(::assetFromJson))
}

/** Everything but the months, which live in a file each. */
private fun stateToJson(state: StoredTimeline) = JSONObject()
    .put("serverUrl", state.serverUrl)
    .put("overviewEtag", state.overviewEtag)
    .put("counts", JSONArray().apply { state.counts.forEach { put(JSONObject().put("month", it.month).put("count", it.count)) } })
    .put("watermark", state.watermark.toString())
    .put("dngIds", JSONArray(state.dngIds))
    .put("stackMembers", JSONObject(state.stackMembers))
    .put("lookedUpNames", JSONArray(state.lookedUpNames))
    .put("hits", JSONArray().apply { state.hits.forEach { put(hitToJson(it)) } })

private fun stateFromJson(json: JSONObject) = StoredTimeline(
    serverUrl = json.getString("serverUrl"),
    overviewEtag = json.optStringOrNull("overviewEtag"),
    counts = json.getJSONArray("counts").objects().map { MonthCount(it.getString("month"), it.getInt("count")) },
    watermark = Instant.parse(json.getString("watermark")),
    dngIds = json.getJSONArray("dngIds").strings().toSet(),
    stackMembers = json.getJSONObject("stackMembers").let { members ->
        members.keys().asSequence().associateWith { members.getString(it) }
    },
    lookedUpNames = json.getJSONArray("lookedUpNames").strings().toSet(),
    hits = json.getJSONArray("hits").objects().map(::hitFromJson),
    months = emptyMap(),
)

private fun hitToJson(hit: ImmichSearchHit) = JSONObject()
    .put("details", detailsToJson(hit.details))
    .put("updatedAt", hit.updatedAt.toString())
    .put("month", hit.month)
    .put("isTrashed", hit.isTrashed)

private fun hitFromJson(json: JSONObject) = ImmichSearchHit(
    details = detailsFromJson(json.getJSONObject("details")),
    updatedAt = Instant.parse(json.getString("updatedAt")),
    month = json.getString("month"),
    isTrashed = json.getBoolean("isTrashed"),
)

private fun JSONArray.strings() = (0 until length()).map { getString(it) }

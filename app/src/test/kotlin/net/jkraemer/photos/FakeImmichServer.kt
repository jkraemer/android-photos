package net.jkraemer.photos

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * A started Immich 3.3.5 that answers the connection check, lists the albums
 * of `immich/albums.json` after [albumsDelayMs], and gives every album the
 * timeline [bucket] (by default `immich/bucket.json`) after [albumDelayMs], with the details of
 * `immich/search.json` on one page. Its library timeline is [LIBRARY_ASSET] alone, with no stacks;
 * a search by file names finds [namedHits] (search items as JSON), every other library search
 * nothing. It takes every move to the trash (`DELETE /api/assets`) with 204 and adds its body to
 * [trashBodies]. Everything else is 404. Every answer carries a `Date`, as Immich's do.
 */
fun fakeImmichServer(
    albumsDelayMs: Long = 0,
    albumDelayMs: Long = 0,
    bucket: String? = null,
    namedHits: List<String> = emptyList(),
    trashBodies: MutableList<String> = mutableListOf(),
): MockWebServer = MockWebServer().apply {
    fun fixture(name: String) = javaClass.getResource("/immich/$name")!!.readText()
    dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = answer(request).setHeader("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)))

        private fun answer(request: RecordedRequest): MockResponse {
            val path = request.path!!
            val library = "visibility=timeline" in path
            val filter = if (path == "/api/search/metadata") JSONObject(request.body.readUtf8()).getJSONObject("filter") else null
            return when {
                path == "/api/assets" && request.method == "DELETE" -> {
                    trashBodies += request.body.readUtf8()
                    MockResponse().setResponseCode(204)
                }
                path == "/api/server/version" -> MockResponse().setBody("""{"major":3,"minor":3,"patch":5,"prerelease":null}""")
                path == "/api/albums" -> MockResponse().setBody(fixture("albums.json"))
                    .setHeadersDelay(albumsDelayMs, TimeUnit.MILLISECONDS)
                path.startsWith("/api/timeline/buckets?") && library ->
                    MockResponse().setBody("""[{"timeBucket":"2026-10-01","count":1}]""")
                path.startsWith("/api/timeline/bucket?") && library -> MockResponse().setBody(libraryBucket)
                path == "/api/stacks" -> MockResponse().setBody("[]")
                path == "/api/search/metadata" && filter?.has("albumIds") == false -> {
                    val items = if (filter.optJSONObject("originalFileName")?.has("in") == true) namedHits else emptyList()
                    MockResponse().setBody("""{"assets":{"items":[${items.joinToString(",")}],"nextCursor":null}}""")
                }
                path.startsWith("/api/timeline/buckets?") -> MockResponse().setBody(fixture("buckets.json"))
                    .setHeadersDelay(albumDelayMs, TimeUnit.MILLISECONDS)
                path.startsWith("/api/timeline/bucket?") -> MockResponse().setBody(bucket ?: fixture("bucket.json"))
                path == "/api/search/metadata" ->
                    MockResponse().setBody(fixture("search.json").replace(Regex("\"nextCursor\": *\"c1\""), "\"nextCursor\": null"))
                else -> MockResponse().setResponseCode(404)
            }
        }
    }
    start()
}

/** The one photo in the fake server's library timeline, newer than every fake camera roll photo. */
const val LIBRARY_ASSET = "server-1"

private val libraryBucket = JSONObject()
    .put("id", JSONArray(listOf(LIBRARY_ASSET)))
    .put("fileCreatedAt", JSONArray(listOf("2026-10-20T12:00:00")))
    .put("isImage", JSONArray(listOf(true)))
    .put("duration", JSONArray(listOf(JSONObject.NULL)))
    .toString()

/** A timeline bucket of [count] photos one day apart, ids `asset-1` (newest) to `asset-<count>`. */
fun dailyBucket(count: Int): String {
    val ids = (1..count).map { "asset-$it" }
    val taken = (1..count).map { LocalDateTime.of(2026, 10, 15, 12, 0).minusDays(it - 1L).toString() }
    return JSONObject()
        .put("id", JSONArray(ids))
        .put("fileCreatedAt", JSONArray(taken))
        .put("isImage", JSONArray(List(count) { true }))
        .put("duration", JSONArray(List(count) { JSONObject.NULL }))
        .toString()
}

/** The server's base URL as the connection form takes it, without a trailing slash. */
fun MockWebServer.serverUrl() = url("/").toString().trimEnd('/')

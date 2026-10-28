package net.jkraemer.photos

import java.time.LocalDateTime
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
 * `immich/search.json` on one page; everything else is 404.
 */
fun fakeImmichServer(albumsDelayMs: Long = 0, albumDelayMs: Long = 0, bucket: String? = null): MockWebServer = MockWebServer().apply {
    fun fixture(name: String) = javaClass.getResource("/immich/$name")!!.readText()
    dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path!!
            return when {
                path == "/api/server/version" -> MockResponse().setBody("""{"major":3,"minor":3,"patch":5,"prerelease":null}""")
                path == "/api/albums" -> MockResponse().setBody(fixture("albums.json"))
                    .setHeadersDelay(albumsDelayMs, TimeUnit.MILLISECONDS)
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

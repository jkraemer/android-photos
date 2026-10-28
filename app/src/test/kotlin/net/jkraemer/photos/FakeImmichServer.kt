package net.jkraemer.photos

import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/**
 * A started Immich 3.3.5 that answers the connection check and lists the
 * albums of `immich/albums.json`, after [albumsDelayMs]; everything else is 404.
 */
fun fakeImmichServer(albumsDelayMs: Long = 0): MockWebServer = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            "/api/server/version" -> MockResponse().setBody("""{"major":3,"minor":3,"patch":5,"prerelease":null}""")
            "/api/albums" -> MockResponse().setBody(javaClass.getResource("/immich/albums.json")!!.readText())
                .setHeadersDelay(albumsDelayMs, TimeUnit.MILLISECONDS)
            else -> MockResponse().setResponseCode(404)
        }
    }
    start()
}

/** The server's base URL as the connection form takes it, without a trailing slash. */
fun MockWebServer.serverUrl() = url("/").toString().trimEnd('/')

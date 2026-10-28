package net.jkraemer.photos.media

import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ApiKeyInterceptorTest {
    private val server = MockWebServer()
    /** Another origin: same machine, other port. */
    private val elsewhere = MockWebServer()
    private var stored: ImmichConnection? = null
    private val http = OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { stored }).build()

    @Before fun start() {
        server.start()
        elsewhere.start()
        stored = ImmichConnection(server.url("/").toString().trimEnd('/'), "secret-key")
    }

    @After fun stop() {
        server.shutdown()
        elsewhere.shutdown()
    }

    private fun fetch(request: Request) = http.newCall(request).execute().close()

    private fun get(url: String) = fetch(Request.Builder().url(url).build())

    @Test fun keyOnlyForServerHost() {
        server.enqueue(MockResponse())
        elsewhere.enqueue(MockResponse())
        get(server.url("/api/albums").toString())
        get(elsewhere.url("/image.jpg").toString())
        assertEquals("secret-key", server.takeRequest().getHeader("x-api-key"))
        assertNull(elsewhere.takeRequest().getHeader("x-api-key"))
    }

    @Test fun noKeyWithoutConnection() {
        stored = null
        server.enqueue(MockResponse())
        get(server.url("/api/albums").toString())
        assertNull(server.takeRequest().getHeader("x-api-key"))
    }

    @Test fun keyStaysBehindOnARedirectToAnotherHost() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", elsewhere.url("/login").toString()))
        elsewhere.enqueue(MockResponse())
        get(server.url("/api/assets/abc/thumbnail?size=preview").toString())
        assertEquals("secret-key", server.takeRequest().getHeader("x-api-key"))
        assertNull(elsewhere.takeRequest().getHeader("x-api-key"))
    }

    @Test fun keySetByTheCallerNeverLeavesTheServer() {
        elsewhere.enqueue(MockResponse())
        fetch(Request.Builder().url(elsewhere.url("/image.jpg")).header("x-api-key", "secret-key").build())
        assertNull(elsewhere.takeRequest().getHeader("x-api-key"))
    }

    @Test fun aTaggedConnectionBringsItsOwnKey() {
        val candidate = ImmichConnection(elsewhere.url("/").toString().trimEnd('/'), "candidate-key")
        elsewhere.enqueue(MockResponse())
        fetch(Request.Builder().url(elsewhere.url("/api/server/version")).tag(ImmichConnection::class.java, candidate).build())
        assertEquals("candidate-key", elsewhere.takeRequest().getHeader("x-api-key"))
    }
}

package net.jkraemer.photos.immich

import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.ServerVersion
import net.jkraemer.photos.media.ApiKeyInterceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImmichClientTest {
    private val server = MockWebServer()
    private lateinit var connection: ImmichConnection
    private lateinit var client: ImmichClient

    @Before fun start() {
        server.start()
        connection = ImmichConnection(server.url("/").toString().trimEnd('/'), "test-key")
        client = ImmichClient(OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { connection }).build(), { connection })
    }

    @After fun stop() = server.shutdown()

    private fun fixture(name: String) = javaClass.getResource("/immich/$name")!!.readText()
    private fun lastSearchPage() = fixture("search.json").replace(Regex("\"nextCursor\": *\"c1\""), "\"nextCursor\": null")
    private fun respond(body: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test fun parsesAlbums() = runBlocking {
        respond(fixture("albums.json"))
        val albums = client.albums()
        assertEquals(listOf("Trip 2026", "Building Site", "Empty Album"), albums.map { it.name })
        assertEquals(14, albums[0].assetCount)
        assertEquals(Instant.parse("2026-10-15T00:00:00.000Z"), albums[0].newestAt)
        assertEquals("a79e9c48-839a-4197-a732-848a66052a13", albums[0].coverAssetId)
        assertNull(albums[2].coverAssetId)
        assertNull(albums[2].newestAt)
        assertEquals("/api/albums", server.takeRequest().path)
    }

    @Test fun albumAssetsReadsBucketsAsUtc() = runBlocking {
        respond(fixture("buckets.json"))
        respond(fixture("bucket.json"))
        val assets = client.albumAssets("album-1")
        assertEquals(Instant.parse("2026-10-13T04:29:57.294Z"), assets[1].takenAt)
        assertEquals(listOf(true, true, false), assets.map { it.isImage })
        assertEquals(listOf(0L, 0L, 26400L), assets.map { it.durationMs })
        assertEquals("/api/timeline/buckets?albumId=album-1", server.takeRequest().path)
        assertEquals("/api/timeline/bucket?albumId=album-1&timeBucket=2026-10-01", server.takeRequest().path)
    }

    @Test fun bucketCarriesOffsetsAndStacks() = runBlocking {
        respond("""[{"timeBucket":"2026-10-01","count":2}]""")
        respond(
            """{"id":["a","b"],"fileCreatedAt":["2026-10-26T10:03:06.256","2026-10-26T10:02:51"],
            "isImage":[true,true],"duration":[null,null],"localOffsetHours":[8,5.5],"stack":[["s1","3"],null]}""",
        )
        val assets = client.albumAssets("album")
        assertEquals(ZoneOffset.ofHours(8), assets[0].utcOffset)
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), assets[1].utcOffset)
        assertEquals(3, assets[0].stackCount)
        assertNull(assets[1].stackCount)
    }

    @Test fun bucketWithoutOffsetOrStackColumnsParsesToNull() = runBlocking {
        respond("""[{"timeBucket":"2026-10-01","count":1}]""")
        respond("""{"id":["a"],"fileCreatedAt":["2026-10-26T10:02:51"],"isImage":[true],"duration":[null]}""")
        val asset = client.albumAssets("album").single()
        assertNull(asset.utcOffset)
        assertNull(asset.stackCount)
    }

    @Test fun albumAssetDetailsFollowsCursor() = runBlocking {
        respond(fixture("search.json"))
        respond(lastSearchPage())
        val details = client.albumAssetDetails("album-1")
        assertEquals(4, details.size)
        val first = server.takeRequest()
        assertEquals("/api/search/metadata", first.path)
        assertEquals("POST", first.method)
        assertTrue(first.body.readUtf8().contains("\"albumIds\":{\"any\":[\"album-1\"]}"))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"cursor\":\"c1\""))
    }

    @Test fun parsesAssetDetails() = runBlocking {
        respond(lastSearchPage())
        val (plain, pixel) = client.albumAssetDetails("album-1")
        assertEquals("IMG_1234.JPG", plain.originalFileName)
        assertEquals("image/jpeg", plain.mimeType)
        assertEquals(426571L, plain.sizeBytes)
        assertEquals(2400, plain.width)
        assertEquals(1800, plain.height)
        assertEquals(Instant.parse("2026-10-15T13:14:22.000Z"), plain.takenAt)
        assertNull(plain.make)
        assertNull(plain.latitude)
        assertEquals("Google", pixel.make)
        assertEquals("Pixel 10 Pro", pixel.model)
        assertEquals(6.9, pixel.focalLengthMm!!, 0.0)
        assertEquals(1.7, pixel.fNumber!!, 0.0)
        assertEquals(175, pixel.iso)
        assertEquals(10.0, pixel.latitude!!, 0.0)
        assertEquals(20.0, pixel.longitude!!, 0.0)
    }

    @Test fun parsesExposureFraction() = runBlocking {
        respond(lastSearchPage())
        assertEquals(1.0 / 1058, client.albumAssetDetails("a")[1].exposureTimeSeconds!!, 1e-12)
    }

    @Test fun parsesExposureDecimal() = runBlocking {
        respond(lastSearchPage().replace("1/1058", "0.5"))
        assertEquals(0.5, client.albumAssetDetails("a")[1].exposureTimeSeconds!!, 0.0)
    }

    @Test fun assetDetailsReadsOneAsset() = runBlocking {
        val item = org.json.JSONObject(fixture("search.json")).getJSONObject("assets").getJSONArray("items").getJSONObject(1)
        respond(item.toString())
        val details = client.assetDetails("asset-1")
        assertEquals("PXL_20261013_042957294.jpg", details.originalFileName)
        assertEquals("/api/assets/asset-1", server.takeRequest().path)
    }

    @Test fun nonSuccessIsAnException() {
        respond("", 500)
        val failure = runCatching { runBlocking { client.albums() } }.exceptionOrNull()
        assertTrue(failure is ImmichException)
    }

    @Test fun unreadableAnswersAreExceptions() {
        fun failure(call: suspend () -> Any) = runCatching { runBlocking { call() } }.exceptionOrNull()
        respond(fixture("buckets.json"))
        respond(fixture("bucket.json").replace("2026-10-13T04:29:57.294", "yesterday"))
        assertTrue(failure { client.albumAssets("album-1") } is ImmichException)

        respond("""{"id": "a", "originalFileName": "a.jpg", "originalMimeType": "image/jpeg", "fileCreatedAt": "yesterday"}""")
        assertTrue(failure { client.assetDetails("a") } is ImmichException)

        respond(lastSearchPage().replace("\"originalFileName\"", "\"fileName\""))
        assertTrue(failure { client.albumAssetDetails("album-1") } is ImmichException)

        respond("<html>")
        assertTrue(failure { client.albums() } is ImmichException)
    }

    @Test fun urlsPointAtTheServer() {
        val base = connection.serverUrl
        assertEquals("$base/api/assets/x/thumbnail?size=thumbnail", client.thumbnailUrl("x"))
        assertEquals("$base/api/assets/x/thumbnail?size=preview", client.previewUrl("x"))
        assertEquals("$base/api/assets/x/thumbnail?size=fullsize", client.fullsizeUrl("x"))
        assertEquals("$base/api/assets/x/original", client.originalUrl("x"))
        assertEquals("$base/api/assets/x/video/playback", client.playbackUrl("x"))
    }

    @Test fun checkReportsEachFailure() = runBlocking {
        fun version(v: String) = respond(v)
        val v335 = """{"major":3,"minor":3,"patch":5,"prerelease":null}"""

        version("""{"major":3,"minor":2,"patch":0,"prerelease":null}""")
        assertEquals(ConnectionCheck.UnsupportedVersion(ServerVersion(3, 2, 0)), client.check(connection))

        version(v335); respond("", 401)
        assertEquals(ConnectionCheck.KeyRejected, client.check(connection))

        version(v335); respond("", 403)
        assertEquals(ConnectionCheck.MissingPermission, client.check(connection))

        version(v335); respond("[]")
        assertEquals(ConnectionCheck.Ok, client.check(connection))
    }

    @Test fun checkUsesTheCandidateOnly() = runBlocking {
        val other = MockWebServer().apply { start() }
        other.enqueue(MockResponse().setBody("""{"major":3,"minor":3,"patch":5}"""))
        other.enqueue(MockResponse().setBody("[]"))
        val candidate = ImmichConnection(other.url("/").toString().trimEnd('/'), "candidate-key")
        assertEquals(ConnectionCheck.Ok, client.check(candidate))
        assertEquals(0, server.requestCount)
        other.takeRequest()
        assertEquals("candidate-key", other.takeRequest().getHeader("x-api-key"))
        other.shutdown()
    }

    @Test fun checkSendsTheCandidateKeyThroughTheKeyInterceptor() = runBlocking {
        val shared = OkHttpClient.Builder().addNetworkInterceptor(ApiKeyInterceptor { connection }).build()
        server.enqueue(MockResponse().setBody("""{"major":3,"minor":3,"patch":5}"""))
        server.enqueue(MockResponse().setBody("[]"))
        assertEquals(ConnectionCheck.Ok, ImmichClient(shared, { connection }).check(connection.copy(apiKey = "new-key")))
        assertEquals("new-key", server.takeRequest().getHeader("x-api-key"))
        assertEquals("new-key", server.takeRequest().getHeader("x-api-key"))
    }

    @Test fun keyStaysBehindOnARedirectToAnotherHost() = runBlocking {
        val elsewhere = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", elsewhere.url("/login").toString()))
        elsewhere.enqueue(MockResponse().setBody("[]"))
        assertEquals(emptyList<Any>(), client.albums())
        assertEquals("test-key", server.takeRequest().getHeader("x-api-key"))
        assertNull(elsewhere.takeRequest().getHeader("x-api-key"))
        elsewhere.shutdown()
    }

    @Test fun malformedServerUrlIsUnreachable() = runBlocking {
        assertEquals(ConnectionCheck.Unreachable, client.check(ImmichConnection("not a url", "key")))
    }

    @Test fun unreachableServerIsReported() = runBlocking {
        server.shutdown()
        assertEquals(ConnectionCheck.Unreachable, client.check(connection))
    }
}

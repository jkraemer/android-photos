package net.jkraemer.photos.immich

import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import net.jkraemer.photos.core.MonthCount
import net.jkraemer.photos.core.PhotoFacts
import net.jkraemer.photos.core.ServerVersion
import net.jkraemer.photos.core.TextBox
import net.jkraemer.photos.media.ApiKeyInterceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

    @Test fun bucketCarriesPhotoFacts() = runBlocking {
        respond("""[{"timeBucket":"2026-10-01","count":2}]""")
        respond(
            """{"id":["a","b"],"fileCreatedAt":["2026-10-26T10:03:06.256","2026-10-26T10:02:51"],
            "isImage":[true,true],"duration":[null,null],"ratio":[0.753,null],"city":["Dauin",null],
            "country":["Philippines",null],"isFavorite":[true,false],"thumbhash":["6AcGBQBJWXiICHinaHh2aKqvte95",null]}""",
        )
        val assets = client.albumAssets("album")
        assertEquals(PhotoFacts(0.753f, "Dauin", "Philippines", true, "6AcGBQBJWXiICHinaHh2aKqvte95"), assets[0].facts)
        assertEquals(PhotoFacts(null, null, null, false, null), assets[1].facts)
    }

    @Test fun bucketWithoutFactColumnsHasNoFacts() = runBlocking {
        respond("""[{"timeBucket":"2026-10-01","count":1}]""")
        respond("""{"id":["a"],"fileCreatedAt":["2026-10-26T10:02:51"],"isImage":[true],"duration":[null]}""")
        assertNull(client.albumAssets("album").single().facts)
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

    private val date = "Thu, 29 Oct 2026 10:00:00 GMT"
    private val serverDate = Instant.parse("2026-10-29T10:00:00Z")

    private fun searchItem(id: String, name: String, mime: String = "image/jpeg", trashed: Boolean = false) = """
        {"id":"$id","originalFileName":"$name","originalMimeType":"$mime","fileCreatedAt":"2026-10-26T10:03:06.256Z",
         "localDateTime":"2026-10-26T18:03:06.256Z","updatedAt":"2026-10-26T10:03:57.626Z","isTrashed":$trashed,
         "visibility":"timeline","exifInfo":{"fileSizeInByte":10}}"""

    private fun searchPage(items: List<String>, next: String? = null) =
        """{"assets":{"items":[${items.joinToString(",")}],"nextCursor":${next?.let { "\"$it\"" }}}}"""

    @Test fun overviewSendsTheEtagAndReadsNotModified() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304).setHeader("Date", date))
        val answer = client.timelineOverview("\"1862-abc\"")
        assertEquals(Conditional.NotModified(serverDate), answer)
        val request = server.takeRequest()
        assertEquals("\"1862-abc\"", request.getHeader("If-None-Match"))
        assertEquals("/api/timeline/buckets?visibility=timeline&withPartners=false&withStacked=true", request.path)
    }

    @Test fun overviewReadsCountsAndEtag() = runBlocking {
        server.enqueue(
            MockResponse().setHeader("Date", date).setHeader("ETag", "\"e1\"")
                .setBody("""[{"timeBucket":"2026-10-01","count":55}]"""),
        )
        assertEquals(
            Conditional.Fresh(listOf(MonthCount("2026-10-01", 55)), "\"e1\"", serverDate),
            client.timelineOverview(null),
        )
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun monthReadsAssetsWithTheLibraryParameters() = runBlocking {
        server.enqueue(MockResponse().setHeader("Date", date).setHeader("ETag", "\"m1\"").setBody(fixture("bucket.json")))
        val answer = client.timelineMonth("2026-10-01", "\"old\"") as Conditional.Fresh
        assertEquals(3, answer.value.size)
        assertEquals("\"m1\"", answer.etag)
        val request = server.takeRequest()
        assertEquals("\"old\"", request.getHeader("If-None-Match"))
        assertEquals(
            "/api/timeline/bucket?timeBucket=2026-10-01&visibility=timeline&withPartners=false&withStacked=true",
            request.path,
        )
    }

    @Test fun monthNotModified() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304).setHeader("Date", date))
        assertEquals(Conditional.NotModified(serverDate), client.timelineMonth("2026-10-01", "\"m1\""))
    }

    @Test fun overviewFailureOtherThanNotModifiedIsAnError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        try {
            client.timelineOverview(null)
            fail("expected ImmichException")
        } catch (e: ImmichException) {
            assertTrue(e.message!!.contains("500"))
        }
    }

    @Test fun conditionalAnswerWithoutDateIsAnError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))
        try {
            client.timelineOverview("\"e1\"")
            fail("expected ImmichException")
        } catch (e: ImmichException) {
            assertTrue(e.message!!.contains("no Date header"))
        }
    }

    @Test fun changedSinceIncludesTrashedHits() = runBlocking {
        respond(searchPage(listOf(searchItem("a", "IMG_1.JPG", trashed = true))))
        val hits = client.changedSince(Instant.parse("2026-10-22T00:00:00Z"))
        val request = server.takeRequest()
        assertEquals("/api/search/metadata", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("2026-10-22T00:00:00Z", body.getJSONObject("filter").getJSONObject("updatedAt").getString("gt"))
        assertTrue(body.getBoolean("withExif"))
        assertEquals(1, hits.size)
        assertTrue(hits[0].isTrashed)
        assertEquals("2026-10-01", hits[0].month)
        assertEquals(Instant.parse("2026-10-26T10:03:57.626Z"), hits[0].updatedAt)
        assertEquals("IMG_1.JPG", hits[0].details.originalFileName)
    }

    @Test fun changedSinceFollowsTheCursor() = runBlocking {
        respond(searchPage(listOf(searchItem("a", "A.JPG")), next = "c1"))
        respond(searchPage(listOf(searchItem("b", "B.JPG"))))
        assertEquals(listOf("a", "b"), client.changedSince(Instant.EPOCH).map { it.details.id })
        server.takeRequest()
        assertEquals("c1", JSONObject(server.takeRequest().body.readUtf8()).getString("cursor"))
    }

    @Test fun assetsNamedAsksInChunksOf500() = runBlocking {
        respond(searchPage(listOf(searchItem("a", "n0.jpg"))))
        respond(searchPage(listOf(searchItem("b", "n500.jpg"))))
        val hits = client.assetsNamed((0..500).map { "n$it.jpg" })
        assertEquals(listOf("a", "b"), hits.map { it.details.id })
        val first = JSONObject(server.takeRequest().body.readUtf8())
        val second = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(500, first.getJSONObject("filter").getJSONObject("originalFileName").getJSONArray("in").length())
        assertEquals(1, second.getJSONObject("filter").getJSONObject("originalFileName").getJSONArray("in").length())
        assertTrue(first.getBoolean("withExif"))
        assertFalse(first.getJSONObject("filter").has("visibility"))
    }

    @Test fun assetsNamedWithoutNamesAsksNothing() = runBlocking {
        assertEquals(emptyList<Any>(), client.assetsNamed(emptyList()))
        assertEquals(0, server.requestCount)
    }

    @Test fun dngAssetIdsKeepRealDngsOnly() = runBlocking {
        respond(
            searchPage(
                listOf(searchItem("d", "A.dng", "image/dng"), searchItem("x", "B.dng", "image/jpeg")),
            ),
        )
        assertEquals(setOf("d"), client.dngAssetIds())
        val filter = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("filter")
        assertEquals(".dng", filter.getJSONObject("originalFileName").getString("endsWith"))
        assertEquals("timeline", filter.getJSONObject("visibility").getString("eq"))
    }

    @Test fun textBoxesKeepVisibleBoxesAsCorners() = runBlocking {
        respond(
            """[{"id":"o1","assetId":"a","x1":0.1,"y1":0.2,"x2":0.5,"y2":0.2,"x3":0.5,"y3":0.3,"x4":0.1,"y4":0.3,
                 "text":"Hello","isVisible":true,"boxScore":0.9,"textScore":0.8},
                {"id":"o2","assetId":"a","x1":0,"y1":0,"x2":1,"y2":0,"x3":1,"y3":1,"x4":0,"y4":1,
                 "text":"hidden","isVisible":false}]""",
        )
        val boxes = client.textBoxes("a")
        assertEquals("/api/assets/a/ocr", server.takeRequest().path)
        assertEquals(listOf(TextBox(listOf(0.1f, 0.5f, 0.5f, 0.1f), listOf(0.2f, 0.2f, 0.3f, 0.3f))), boxes)
    }

    @Test fun textBoxesOfAPhotoWithoutTextAreEmpty() = runBlocking {
        respond("[]")
        assertEquals(emptyList<TextBox>(), client.textBoxes("a"))
    }

    @Test fun mimeTypesAsksTheTimelineMonthWithoutExifAndFollowsTheCursor() = runBlocking {
        respond(searchPage(listOf(searchItem("a", "A.png", "image/png")), next = "c1"))
        respond(searchPage(listOf(searchItem("b", "B.jpg", "image/jpeg"))))
        val types = client.mimeTypes(Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z"))
        assertEquals(mapOf("a" to "image/png", "b" to "image/jpeg"), types)
        val first = server.takeRequest()
        assertEquals("/api/search/metadata", first.path)
        val body = JSONObject(first.body.readUtf8())
        val filter = body.getJSONObject("filter")
        assertEquals("2026-10-01T00:00:00Z", filter.getJSONObject("takenAt").getString("gte"))
        assertEquals("2026-11-01T00:00:00Z", filter.getJSONObject("takenAt").getString("lt"))
        assertEquals("timeline", filter.getJSONObject("visibility").getString("eq"))
        assertFalse(body.getBoolean("withExif"))
        assertEquals("c1", JSONObject(server.takeRequest().body.readUtf8()).getString("cursor"))
    }

    @Test fun stacksWithoutPermissionAreNone() = runBlocking {
        respond("""{"message":"Missing required permission: stack.read"}""", code = 403)
        assertEquals(emptyMap<String, String>(), client.stacks())
    }

    @Test fun stacksMapHiddenMembersToPrimary() = runBlocking {
        respond("""[{"id":"s","primaryAssetId":"p","assets":[{"id":"p"},{"id":"m"}]}]""")
        assertEquals(mapOf("m" to "p"), client.stacks())
        assertEquals("/api/stacks", server.takeRequest().path)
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

    @Test fun trashMovesTheAssetsToTheServersTrash() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        client.trash(linkedSetOf("a1", "b2"))
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/assets", request.path)
        assertEquals("test-key", request.getHeader("x-api-key"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(listOf("a1", "b2"), (0 until body.getJSONArray("ids").length()).map { body.getJSONArray("ids").getString(it) })
        assertFalse(body.getBoolean("force"))
    }

    @Test fun trashRefusedForAKeyWithoutAssetDeleteThrowsAPermissionError() = runBlocking {
        respond("""{"message":"Missing required permission: asset.delete"}""", 403)
        try {
            client.trash(setOf("a1"))
            fail("expected ImmichPermissionException")
        } catch (e: ImmichPermissionException) {
            assertTrue(e.message!!.contains("403"))
        }
    }

    @Test fun trashFailingOtherwiseThrows() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        try {
            client.trash(setOf("a1"))
            fail("expected ImmichException")
        } catch (e: ImmichException) {
            assertFalse(e is ImmichPermissionException)
            assertTrue(e.message!!.contains("500"))
        }
    }
}

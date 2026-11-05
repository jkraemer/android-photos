package net.jkraemer.photos.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTimelineTest {
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2026-05-29T04:15:36Z")

    private fun asset(id: String, takenAt: Instant = at, offset: ZoneOffset? = null, stack: Int? = null) =
        ImmichAsset(id, takenAt, isImage = true, durationMs = 0, utcOffset = offset, stackCount = stack)

    private fun details(id: String, name: String, takenAt: Instant = at, mime: String = "image/jpeg") =
        ImmichAssetDetails(
            id = id, originalFileName = name, mimeType = mime, sizeBytes = 100, width = null, height = null,
            takenAt = takenAt, make = null, model = null, lensModel = null, focalLengthMm = null, fNumber = null,
            exposureTimeSeconds = null, iso = null, latitude = null, longitude = null,
        )

    private fun hit(id: String, name: String, takenAt: Instant = at, trashed: Boolean = false, mime: String = "image/jpeg") =
        ImmichSearchHit(details(id, name, takenAt, mime), updatedAt = at, month = "2026-05-01", isTrashed = trashed)

    private fun file(id: Long, name: String, takenAt: Instant = at, inCameraRoll: Boolean = true) =
        LocalFile(id, name, 100, takenAt, inCameraRoll)

    private fun server(
        assets: List<ImmichAsset> = emptyList(),
        dngIds: Set<String> = emptySet(),
        stackMembers: Map<String, String> = emptyMap(),
        hits: List<ImmichSearchHit> = emptyList(),
    ) = ServerTimeline(assets, dngIds, stackMembers, hits)

    private fun merge(
        cameraRoll: List<MediaItem>,
        server: ServerTimeline?,
        phoneFiles: List<LocalFile> = emptyList(),
        phoneOffset: (Long) -> ZoneOffset? = { null },
    ) = libraryItems(cameraRoll, server, phoneFiles, phoneOffset, zone)

    @Test
    fun `without a server timeline the camera roll is shown as it is`() {
        val roll = listOf(item(2, at.plusSeconds(10)), item(1, at))

        assertEquals(listOf(roll[1], roll[0]), merge(roll, null))
    }

    @Test
    fun `a twin shows once under its phone id`() {
        val result = merge(
            listOf(item(1, at)),
            server(listOf(asset("a")), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(listOf(MediaId.Local(1)), result.map { it.id })
    }

    @Test
    fun `a twin takes its server asset's facts and id`() {
        val facts = PhotoFacts(0.75f, "Dauin", "Philippines", true, "hash")
        val result = merge(
            listOf(item(1, at)),
            server(listOf(asset("a").copy(facts = facts)), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(facts, result.single().facts)
        assertEquals("a", result.single().twinAssetId)
    }

    @Test
    fun `an uploaded camera-roll photo keeps its local id`() {
        val offset = ZoneOffset.ofHours(2)
        val result = merge(
            listOf(item(1, at)),
            server(listOf(asset("a", offset = offset, stack = 3)), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(
            listOf(item(1, at).copy(presence = Presence.PHONE_AND_SERVER, utcOffset = offset, stackCount = 3, twinAssetId = "a")),
            result,
        )
    }

    @Test
    fun `among files of the same name the twin matches size and time, and the camera roll's wins`() {
        val result = merge(
            listOf(item(1, at), item(2, at.plusSeconds(5)), item(3, at)),
            server(listOf(asset("a")), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(
                file(9, "IMG_1.jpg", inCameraRoll = false),
                file(2, "IMG_1.jpg", at.plusSeconds(5)),
                LocalFile(3, "IMG_1.jpg", 200, at, inCameraRoll = true),
                file(1, "IMG_1.jpg"),
            ),
        )

        assertEquals(
            listOf(Presence.PHONE_AND_SERVER, Presence.PHONE_ONLY, Presence.PHONE_ONLY),
            listOf(MediaId.Local(1), MediaId.Local(2), MediaId.Local(3)).map { id -> result.single { it.id == id }.presence },
        )
        assertEquals(3, result.size)
    }

    @Test
    fun `a twin outside the camera roll stays a server item shown from the phone`() {
        val result = merge(
            emptyList(),
            server(listOf(asset("a")), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(7, "IMG_1.jpg", inCameraRoll = false)),
        )

        assertEquals(1, result.size)
        assertEquals(MediaId.Remote("a"), result[0].id)
        assertEquals(7L, result[0].localTwin)
        assertEquals(Presence.SERVER_ONLY, result[0].presence)
    }

    @Test
    fun `a camera-roll twin missing from the camera roll list is treated as outside it`() {
        val result = merge(
            emptyList(),
            server(listOf(asset("a")), hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(7, "IMG_1.jpg", inCameraRoll = true)),
        )

        assertEquals(listOf(MediaId.Remote("a")), result.map { it.id })
        assertEquals(7L, result[0].localTwin)
        assertEquals(Presence.SERVER_ONLY, result[0].presence)
    }

    @Test
    fun `a file two hits match is shown once, as the timeline asset`() {
        val result = merge(
            listOf(item(1, at)),
            server(
                listOf(asset("a", offset = ZoneOffset.ofHours(2))),
                hits = listOf(hit("archived-copy", "IMG_1.jpg"), hit("a", "IMG_1.jpg")),
            ),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(listOf(MediaId.Local(1)), result.map { it.id })
        assertEquals(ZoneOffset.ofHours(2), result[0].utcOffset)
    }

    @Test
    fun `a twin of a stack member whose leader is not in the timeline stays visible`() {
        val result = merge(
            listOf(item(1, at)),
            server(stackMembers = mapOf("member" to "archived-leader"), hits = listOf(hit("member", "IMG_1.jpg"))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(listOf(MediaId.Local(1)), result.map { it.id })
        assertEquals(Presence.PHONE_AND_SERVER, result[0].presence)
    }

    @Test
    fun `a twin of a hidden stack member is folded away`() {
        val result = merge(
            listOf(item(1, at)),
            server(
                listOf(asset("leader", at.plusSeconds(5))),
                stackMembers = mapOf("member" to "leader"),
                hits = listOf(hit("member", "IMG_1.jpg")),
            ),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(listOf(MediaId.Remote("leader")), result.map { it.id })
    }

    @Test
    fun `an archived twin counts as backed up`() {
        val result = merge(
            listOf(item(1, at)),
            server(hits = listOf(hit("a", "IMG_1.jpg"))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(listOf(MediaId.Local(1)), result.map { it.id })
        assertEquals(Presence.PHONE_AND_SERVER, result[0].presence)
    }

    @Test
    fun `a trashed twin leaves the phone file local-only`() {
        val result = merge(
            listOf(item(1, at)),
            server(hits = listOf(hit("a", "IMG_1.jpg", trashed = true))),
            listOf(file(1, "IMG_1.jpg")),
        )

        assertEquals(Presence.PHONE_ONLY, result.single().presence)
    }

    @Test
    fun `server DNGs are hidden`() {
        val result = merge(
            emptyList(),
            server(listOf(asset("raw"), asset("jpg", at.plusSeconds(1))), dngIds = setOf("raw")),
        )

        assertEquals(listOf(MediaId.Remote("jpg")), result.map { it.id })
    }

    @Test
    fun `a server item takes its mime type from the hit when known`() {
        val result = merge(
            emptyList(),
            server(listOf(asset("a"), asset("b", at.plusSeconds(1))), hits = listOf(hit("a", "x.heic", mime = "image/heic"))),
        )

        assertEquals(listOf("image/heic", "image/jpeg"), result.map { it.mimeType })
    }

    @Test
    fun `local-only photos get their offset from the phone, others from the server`() {
        val asked = mutableListOf<Long>()
        val phone = ZoneOffset.ofHours(1)
        val remote = ZoneOffset.ofHours(9)
        val result = merge(
            listOf(item(1, at), item(2, at.plusSeconds(60))),
            server(
                listOf(asset("a", at.plusSeconds(60), offset = remote), asset("b", at.plusSeconds(120), offset = remote)),
                hits = listOf(hit("a", "IMG_2.jpg", at.plusSeconds(60))),
            ),
            listOf(file(2, "IMG_2.jpg", at.plusSeconds(60))),
        ) { asked += it; phone }

        assertEquals(listOf(1L), asked)
        val byId = result.associateBy { it.id }
        assertEquals(phone, byId.getValue(MediaId.Local(1)).utcOffset)
        assertEquals(remote, byId.getValue(MediaId.Local(2)).utcOffset)
        assertEquals(remote, byId.getValue(MediaId.Remote("b")).utcOffset)
    }

    @Test
    fun `phone and server items interleave by local capture time`() {
        val result = merge(
            listOf(item(1, at.plusSeconds(100))),
            server(listOf(asset("early", at), asset("late", at.plusSeconds(200)))),
        )

        assertEquals(listOf(MediaId.Remote("early"), MediaId.Local(1), MediaId.Remote("late")), result.map { it.id })
    }

    @Test
    fun `monthsToReload finds changed counts, new and gone months, hits and moved photos`() {
        val stored = listOf(MonthCount("2026-01-01", 3), MonthCount("2026-02-01", 2), MonthCount("2026-03-01", 5), MonthCount("2026-04-01", 1), MonthCount("2026-06-01", 7))
        val fresh = listOf(MonthCount("2026-01-01", 3), MonthCount("2026-02-01", 4), MonthCount("2026-04-01", 1), MonthCount("2026-05-01", 1), MonthCount("2026-06-01", 7))
        val hits = listOf(
            hit("edited", "a.jpg").copy(month = "2026-01-01"),
            hit("moved", "b.jpg").copy(month = "2026-04-01"),
            hit("same", "c.jpg").copy(month = "2026-04-01"),
        )
        val storedMonths = mapOf("moved" to "2026-06-01", "same" to "2026-04-01")

        val months = monthsToReload(stored, fresh, hits) { storedMonths[it] }

        assertEquals(setOf("2026-01-01", "2026-02-01", "2026-03-01", "2026-04-01", "2026-05-01", "2026-06-01"), months)
    }
}

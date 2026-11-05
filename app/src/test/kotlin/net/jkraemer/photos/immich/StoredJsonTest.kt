package net.jkraemer.photos.immich

import java.time.Instant
import net.jkraemer.photos.core.ImmichAsset
import net.jkraemer.photos.core.PhotoFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoredJsonTest {
    private val takenAt = Instant.parse("2026-10-26T10:03:06Z")

    @Test fun `an asset with facts survives storing`() {
        val asset = ImmichAsset("a", takenAt, isImage = true, durationMs = 0, facts = PhotoFacts(0.753f, "Dauin", "Philippines", true, "hash"))
        assertEquals(asset, assetFromJson(assetToJson(asset)))
    }

    @Test fun `an asset without facts is stored with a null facts key`() {
        val asset = ImmichAsset("a", takenAt, isImage = true, durationMs = 0)
        val json = assetToJson(asset)
        assertTrue(json.has("facts"))
        assertEquals(asset, assetFromJson(json))
    }

    @Test fun `facts with every optional part missing survive storing`() {
        val asset = ImmichAsset("a", takenAt, isImage = true, durationMs = 0, facts = PhotoFacts(null, null, null, false, null))
        assertEquals(asset, assetFromJson(assetToJson(asset)))
    }
}

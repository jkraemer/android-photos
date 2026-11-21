package net.jkraemer.photos.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionTest {
    private val t = Instant.parse("2026-10-22T12:00:00Z")

    @Test fun `a phone-only photo goes to the phone's trash only`() {
        val plan = deletionPlan(listOf(item(1, t).copy(presence = Presence.PHONE_ONLY)))
        assertEquals(emptySet<Any>(), plan.serverAssets)
        assertEquals(setOf(PhoneFile(1, MediaKind.IMAGE)), plan.phoneFiles)
    }

    @Test fun `a twin goes to both trashes`() {
        val plan = deletionPlan(listOf(item(2, t).copy(twinAssetId = "a", presence = Presence.PHONE_AND_SERVER)))
        assertEquals(setOf("a"), plan.serverAssets)
        assertEquals(setOf(PhoneFile(2, MediaKind.IMAGE)), plan.phoneFiles)
    }

    @Test fun `a server-only photo never takes its phone copy along`() {
        val plan = deletionPlan(listOf(remoteItem("b", t, localTwin = 7).copy(presence = Presence.SERVER_ONLY)))
        assertEquals(setOf("b"), plan.serverAssets)
        assertEquals(emptySet<Any>(), plan.phoneFiles)
    }

    @Test fun `without a server view a phone photo goes to the phone's trash`() {
        val plan = deletionPlan(listOf(item(3, t).copy(presence = null)))
        assertEquals(emptySet<Any>(), plan.serverAssets)
        assertEquals(setOf(PhoneFile(3, MediaKind.IMAGE)), plan.phoneFiles)
    }

    @Test fun `a stack is flagged`() {
        val plan = deletionPlan(listOf(item(5, t).copy(stackCount = 3, twinAssetId = "s")))
        assertTrue(plan.hasStack)
        assertEquals(emptySet<Any>(), plan.serverAssets)
        assertEquals(emptySet<Any>(), plan.phoneFiles)
    }

    @Test fun `a stack among other photos is flagged and leaves only theirs in the plan`() {
        val stack = item(5, t).copy(stackCount = 3, twinAssetId = "s")
        val twin = item(2, t).copy(twinAssetId = "a", presence = Presence.PHONE_AND_SERVER)
        val plan = deletionPlan(listOf(stack, twin))
        assertTrue(plan.hasStack)
        assertEquals(setOf("a"), plan.serverAssets)
        assertEquals(setOf(PhoneFile(2, MediaKind.IMAGE)), plan.phoneFiles)
    }

    @Test fun `a selection without a stack is not flagged`() {
        assertFalse(deletionPlan(listOf(item(1, t))).hasStack)
    }

    @Test fun `a video keeps its kind`() {
        val plan = deletionPlan(listOf(item(4, t, MediaKind.VIDEO, durationMs = 1000)))
        assertEquals(setOf(PhoneFile(4, MediaKind.VIDEO)), plan.phoneFiles)
    }

    @Test fun `count is the number of items`() {
        val plan = deletionPlan(listOf(item(1, t), remoteItem("b", t), item(5, t).copy(stackCount = 2)))
        assertEquals(3, plan.count)
    }

    @Test fun `a RAW cover names its DNG`() {
        assertEquals(
            "PXL_20261020_120000123.RAW-02.ORIGINAL.dng",
            rawCompanionName("PXL_20261020_120000123.RAW-01.COVER.jpg"),
        )
        assertNull(rawCompanionName("PXL_1.jpg"))
        assertNull(rawCompanionName("PXL_1.RAW-02.ORIGINAL.dng"))
    }
}

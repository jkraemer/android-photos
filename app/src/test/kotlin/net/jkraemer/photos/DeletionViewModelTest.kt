package net.jkraemer.photos

import android.util.Log
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.jkraemer.photos.core.DeletionPlan
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.immich.ImmichException
import net.jkraemer.photos.immich.ImmichPermissionException
import net.jkraemer.photos.media.Companions
import net.jkraemer.photos.media.MediaRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DeletionViewModelTest {
    private val t = Instant.parse("2026-11-20T12:00:00Z")
    private val twin = item(2, t).copy(twinAssetId = "a", presence = Presence.PHONE_AND_SERVER)

    private val trashed = mutableListOf<Set<String>>()
    private var trashFailure: Exception? = null
    private var trashAnswer: CompletableDeferred<Unit>? = null
    private var connectedServer: String? = "https://photos.example"

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val notChecked =
        DeletionState.Failed("The server couldn't be reached or answered with an error. Nothing was deleted.")
    private val unconfirmed = DeletionState.Failed(
        "The server didn't confirm the delete. Nothing was deleted on the phone; the server's copies may be in the Immich trash.",
    )

    private fun viewModel(
        repository: MediaRepository,
        androidConfirmsTrash: Boolean = true,
        companions: Companions = Companions { plan, _ -> plan },
    ) = DeletionViewModel(
        repository,
        trash = { ids ->
            trashAnswer?.await()
            trashFailure?.let { throw it }
            trashed += ids
        },
        companions = companions,
        androidConfirmsTrash = { androidConfirmsTrash },
        server = { connectedServer },
    )

    /** Every phone deletion [viewModel] asks for, as it asks. */
    private fun TestScope.deletedBy(viewModel: DeletionViewModel): List<Set<PhoneFile>> {
        val events = mutableListOf<Set<PhoneFile>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.deleted.toList(events) }
        return events
    }

    private fun confirming(count: Int, serverAssets: Set<String>, phoneFiles: Set<PhoneFile>) =
        DeletionState.Confirming(DeletionPlan(count, serverAssets, phoneFiles, hasStack = false))

    @Test fun `a twin is confirmed, trashed on the server, then on the phone`() = runTest {
        val answer = CompletableDeferred<Timeline?>()
        val repository = RefreshedRepository(fresh = { answer.await() })
        val viewModel = viewModel(repository)
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        assertEquals(DeletionState.Checking, viewModel.state.value)
        answer.complete(timeline(twin))
        assertEquals(confirming(1, setOf("a"), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)

        trashAnswer = CompletableDeferred()
        viewModel.confirm()
        assertEquals(DeletionState.Deleting, viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
        trashAnswer?.complete(Unit)
        assertEquals(listOf(setOf("a")), trashed)
        assertEquals(listOf(setOf(PhoneFile(2, MediaKind.IMAGE))), deleted)
        assertEquals(DeletionState.Idle, viewModel.state.value)
        assertEquals(3, repository.refreshes)
    }

    @Test fun `a photo backed up since the last refresh is deleted on the server too`() = runTest {
        val stored = item(2, t).copy(presence = Presence.PHONE_ONLY)
        val viewModel = viewModel(RefreshedRepository(stored = listOf(stored), fresh = { timeline(twin) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        assertEquals(confirming(1, setOf("a"), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
        viewModel.confirm()
        assertEquals(listOf(setOf("a")), trashed)
        assertEquals(listOf(setOf(PhoneFile(2, MediaKind.IMAGE))), deleted)
    }

    @Test fun `a photo backed up while the confirmation shows is confirmed again with its server copy`() = runTest {
        var onServer = timeline(item(2, t).copy(presence = Presence.PHONE_ONLY))
        val viewModel = viewModel(RefreshedRepository(fresh = { onServer }), androidConfirmsTrash = false)
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        assertEquals(confirming(1, emptySet(), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
        onServer = timeline(twin)
        viewModel.confirm()
        assertEquals(confirming(1, setOf("a"), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)

        trashAnswer = CompletableDeferred()
        viewModel.confirm()
        assertEquals(DeletionState.Deleting, viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
        trashAnswer?.complete(Unit)
        assertEquals(listOf(setOf("a")), trashed)
        assertEquals(listOf(setOf(PhoneFile(2, MediaKind.IMAGE))), deleted)
        assertEquals(DeletionState.Idle, viewModel.state.value)
    }

    @Test fun `what the server says at the confirmation decides`() = runTest {
        val atConfirm = listOf(timeline(), timeline(twin.copy(stackCount = 2)), null)
        var confirming = false
        val all = atConfirm.map { answer -> viewModel(RefreshedRepository(fresh = { if (confirming) answer else timeline(twin) })) }
        val deleted = all.map { deletedBy(it) }
        all.forEach { it.delete(setOf(MediaId.Local(2))) }
        assertTrue(all.all { it.state.value is DeletionState.Confirming })

        confirming = true
        all.forEach { it.confirm() }

        assertEquals(
            listOf(
                DeletionState.Idle,
                DeletionState.Failed("Stacks are deleted in the Immich app"),
                notChecked,
            ),
            all.map { it.state.value },
        )
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(List(3) { emptyList<Set<PhoneFile>>() }, deleted)
    }

    @Test fun `an unreachable server deletes nothing`() = runTest {
        val viewModel = viewModel(RefreshedRepository(stored = listOf(item(3, t)), fresh = { null }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(3)))
        assertEquals(notChecked, viewModel.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)

        viewModel.dismiss()
        assertEquals(DeletionState.Idle, viewModel.state.value)
    }

    @Test fun `a server that cannot name a RAW cover deletes nothing`() = runTest {
        val viewModel = viewModel(
            RefreshedRepository(fresh = { timeline(twin) }),
            companions = { _, _ -> throw ImmichException("/api/assets/a: HTTP 400") },
        )
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        assertEquals(notChecked, viewModel.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `a key without asset delete deletes nothing on the phone`() = runTest {
        trashFailure = ImmichPermissionException("/api/assets: HTTP 403")
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.confirm()
        assertEquals(
            DeletionState.Failed("The API key may not delete photos (it needs asset.delete). Nothing was deleted."),
            viewModel.state.value,
        )
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `a server that fails the trash deletes nothing on the phone`() = runTest {
        trashFailure = IOException("connection reset")
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.confirm()
        assertEquals(unconfirmed, viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `an unexpected error at any step deletes nothing`() = runTest {
        val failing: suspend () -> Nothing = { throw IllegalStateException("bug") }
        val atRefresh = viewModel(RefreshedRepository(fresh = failing))
        val atCompanions = viewModel(RefreshedRepository(fresh = { timeline(twin) }), companions = { _, _ -> failing() })
        val atTrash = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deleted = listOf(atRefresh, atCompanions, atTrash).map { deletedBy(it) }

        atRefresh.delete(setOf(MediaId.Local(2)))
        atCompanions.delete(setOf(MediaId.Local(2)))
        atTrash.delete(setOf(MediaId.Local(2)))
        trashFailure = IllegalStateException("bug")
        atTrash.confirm()

        assertEquals(listOf(notChecked, notChecked, unconfirmed), listOf(atRefresh, atCompanions, atTrash).map { it.state.value })
        assertEquals(List(3) { emptyList<Set<PhoneFile>>() }, deleted)
        assertEquals(
            listOf(
                "Refresh before deleting failed",
                "Finding RAW companions failed",
                "Trashing on the server failed",
            ),
            ShadowLog.getLogsForTag("DeletionViewModel").filter { it.type == Log.WARN && it.throwable is IllegalStateException }.map { it.msg },
        )
    }

    @Test fun `a server that cannot be reached logs nothing of its own`() = runTest {
        trashFailure = IOException("connection reset")
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.confirm()
        assertEquals(emptyList<ShadowLog.LogItem>(), ShadowLog.getLogsForTag("DeletionViewModel"))
    }

    @Test fun `a failed refresh after the delete leaves the delete done`() = runTest {
        val answers = mutableListOf(timeline(twin), timeline(twin), null)
        val viewModel = viewModel(RefreshedRepository(fresh = { answers.removeAt(0) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.confirm()
        assertEquals(listOf(setOf("a")), trashed)
        assertEquals(listOf(setOf(PhoneFile(2, MediaKind.IMAGE))), deleted)
        assertEquals(DeletionState.Idle, viewModel.state.value)
        assertTrue(
            ShadowLog.getLogsForTag("DeletionViewModel")
                .any { it.type == Log.INFO && it.msg.startsWith("Refresh after deleting failed") },
        )
    }

    @Test fun `a phone-only delete leaves the confirmation to Android`() = runTest {
        val repository = RefreshedRepository(fresh = { timeline(item(3, t)) })
        val viewModel = viewModel(repository, androidConfirmsTrash = true)
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(3)))
        assertEquals(listOf(setOf(PhoneFile(3, MediaKind.IMAGE))), deleted)
        assertEquals(DeletionState.Idle, viewModel.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(1, repository.refreshes)
    }

    @Test fun `with media management a phone-only delete asks first`() = runTest {
        val repository = RefreshedRepository(fresh = { timeline(item(3, t)) })
        val viewModel = viewModel(repository, androidConfirmsTrash = false)
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(3)))
        assertEquals(confirming(1, emptySet(), setOf(PhoneFile(3, MediaKind.IMAGE))), viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
        viewModel.confirm()
        assertEquals(listOf(setOf(PhoneFile(3, MediaKind.IMAGE))), deleted)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(DeletionState.Idle, viewModel.state.value)
        assertEquals(2, repository.refreshes)
    }

    @Test fun `a stack is refused`() = runTest {
        val stack = remoteItem("s", t).copy(stackCount = 3)
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(stack, item(3, t)) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Remote("s"), MediaId.Local(3)))
        assertEquals(DeletionState.Failed("Stacks are deleted in the Immich app"), viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `a delete asked for while one runs is ignored`() = runTest {
        val answer = CompletableDeferred<Timeline?>()
        val repository = RefreshedRepository(fresh = { answer.await() })
        val viewModel = viewModel(repository)

        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.delete(setOf(MediaId.Local(3)))
        assertEquals(1, repository.refreshes)
        answer.complete(timeline(twin, item(3, t)))
        assertEquals(confirming(1, setOf("a"), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
    }

    @Test fun `a server-only photo with a phone copy elsewhere leaves that copy alone`() = runTest {
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(remoteItem("r", t, localTwin = 7)) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Remote("r")))
        assertEquals(confirming(1, setOf("r"), emptySet()), viewModel.state.value)
        viewModel.confirm()
        assertEquals(listOf(setOf("r")), trashed)
        assertEquals(listOf(emptySet<PhoneFile>()), deleted)
    }

    @Test fun `items gone since the selection drop out`() = runTest {
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(4)))
        assertEquals(DeletionState.Idle, viewModel.state.value)
        viewModel.delete(setOf(MediaId.Local(2), MediaId.Local(4)))
        assertEquals(confirming(1, setOf("a"), setOf(PhoneFile(2, MediaKind.IMAGE))), viewModel.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `raw companions join the plan`() = runTest {
        val dng = PhoneFile(5, MediaKind.IMAGE)
        val companions = Companions { plan, _ -> plan.copy(serverAssets = plan.serverAssets + "a-dng", phoneFiles = plan.phoneFiles + dng) }
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }), companions = companions)
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        assertEquals(confirming(1, setOf("a", "a-dng"), setOf(PhoneFile(2, MediaKind.IMAGE), dng)), viewModel.state.value)
        viewModel.confirm()
        assertEquals(listOf(setOf("a", "a-dng")), trashed)
        assertEquals(listOf(setOf(PhoneFile(2, MediaKind.IMAGE), dng)), deleted)
    }

    @Test fun `dismissing the confirmation deletes nothing`() = runTest {
        val viewModel = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deleted = deletedBy(viewModel)

        viewModel.delete(setOf(MediaId.Local(2)))
        viewModel.dismiss()
        assertEquals(DeletionState.Idle, viewModel.state.value)
        viewModel.confirm()
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(emptyList<Set<PhoneFile>>(), deleted)
    }

    @Test fun `a server switched or disconnected meanwhile deletes nothing`() = runTest {
        val disconnectedWhileChecking = viewModel(
            RefreshedRepository(fresh = { connectedServer = null; timeline(item(2, t)) }),
        )
        val deletedWhileChecking = deletedBy(disconnectedWhileChecking)
        disconnectedWhileChecking.delete(setOf(MediaId.Local(2)))
        assertEquals(notChecked, disconnectedWhileChecking.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deletedWhileChecking)

        connectedServer = "https://photos.example"
        val switchedWhileConfirming = viewModel(RefreshedRepository(fresh = { timeline(twin) }))
        val deletedWhileConfirming = deletedBy(switchedWhileConfirming)
        switchedWhileConfirming.delete(setOf(MediaId.Local(2)))
        connectedServer = "https://other.example"
        switchedWhileConfirming.confirm()
        assertEquals(notChecked, switchedWhileConfirming.state.value)
        assertEquals(emptyList<Set<String>>(), trashed)
        assertEquals(emptyList<Set<PhoneFile>>(), deletedWhileConfirming)
    }

    @Test fun `a server connected or switched while companions are looked up deletes nothing`() = runTest {
        connectedServer = null
        val connectedMeanwhile = viewModel(
            RefreshedRepository(fresh = { timeline(item(2, t)) }),
            companions = { plan, _ -> connectedServer = "https://photos.example"; plan },
        )
        val deletedWhenConnected = deletedBy(connectedMeanwhile)
        connectedMeanwhile.delete(setOf(MediaId.Local(2)))
        assertEquals(notChecked, connectedMeanwhile.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deletedWhenConnected)

        val switchedMeanwhile = viewModel(
            RefreshedRepository(fresh = { timeline(item(2, t)) }),
            companions = { plan, _ -> connectedServer = "https://other.example"; plan },
        )
        val deletedWhenSwitched = deletedBy(switchedMeanwhile)
        switchedMeanwhile.delete(setOf(MediaId.Local(2)))
        assertEquals(notChecked, switchedMeanwhile.state.value)
        assertEquals(emptyList<Set<PhoneFile>>(), deletedWhenSwitched)
    }

    private fun timeline(vararg items: MediaItem) = Timeline(items.toList(), ZoneOffset.UTC)
}

/** A Library whose stored timeline is [stored] and whose refresh answers with [fresh], counting the refreshes asked for. */
private class RefreshedRepository(
    private val stored: List<MediaItem> = emptyList(),
    private val fresh: suspend () -> Timeline?,
) : MediaRepository {
    var refreshes = 0

    override fun timeline(): Flow<Timeline> = flowOf(Timeline(stored, ZoneOffset.UTC))

    override suspend fun freshTimeline(): Timeline? {
        refreshes++
        return fresh()
    }
}

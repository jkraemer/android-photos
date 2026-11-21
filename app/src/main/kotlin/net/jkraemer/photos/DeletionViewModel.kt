package net.jkraemer.photos

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import net.jkraemer.photos.core.DeletionPlan
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.deletionPlan
import net.jkraemer.photos.immich.ImmichPermissionException
import net.jkraemer.photos.media.Companions
import net.jkraemer.photos.media.MediaRepository

private const val TAG = "DeletionViewModel"
private const val UNREACHABLE = "Couldn't reach the server. Nothing was deleted."
private const val NO_PERMISSION = "The API key may not delete photos (it needs asset.delete). Nothing was deleted."
private const val STACK_NOTE = "Stacks are deleted in the Immich app"

/** Moves server assets to Immich's trash. */
fun interface ServerTrash {
    suspend fun trash(assetIds: Set<String>)
}

/** Where a delete stands; [Failed] says why nothing was deleted. */
sealed interface DeletionState {
    data object Idle : DeletionState
    data object Checking : DeletionState
    data class Confirming(val plan: DeletionPlan) : DeletionState
    data object Deleting : DeletionState
    data class Failed(val message: String) : DeletionState
}

/**
 * Runs a delete: asks the server what it holds now, works out the plan from that answer, has it
 * confirmed, trashes the server assets, and only then hands the phone files to [deleted] for Android's
 * trash. The plan is worked out with the server [server] names (its URL, null without a connection);
 * if that changes before the server step, the plan may miss server copies and nothing is deleted.
 * [androidConfirmsTrash] says Android shows its own dialog for a phone trash, which is then the only
 * confirmation a phone-only delete needs.
 */
class DeletionViewModel(
    private val repository: MediaRepository,
    private val trash: ServerTrash,
    private val companions: Companions,
    private val androidConfirmsTrash: () -> Boolean,
    private val server: () -> String?,
) : ViewModel() {
    private val _state = MutableStateFlow<DeletionState>(DeletionState.Idle)
    val state: StateFlow<DeletionState> = _state.asStateFlow()

    // A Channel keeps an event until the activity collects it, even across a rotation.
    private val phoneDeletions = Channel<Set<PhoneFile>>(Channel.BUFFERED)

    /** The camera-roll files to move to Android's trash, once per finished server step; possibly none. */
    val deleted: Flow<Set<PhoneFile>> = phoneDeletions.receiveAsFlow()

    /** The server the plan being confirmed was worked out with. */
    private var plannedWith: String? = null

    /** Starts deleting [ids]; ignored while another delete runs or waits for an answer. */
    fun delete(ids: Set<MediaId>) {
        if (_state.value != DeletionState.Idle) return
        _state.value = DeletionState.Checking
        val askedOf = server()
        viewModelScope.launch {
            val fresh = orNull("Refresh before deleting") { repository.freshTimeline() }
            if (fresh == null || server() != askedOf) {
                _state.value = DeletionState.Failed(UNREACHABLE)
                return@launch
            }
            val items = fresh.items.filter { it.id in ids }
            if (items.isEmpty()) {
                _state.value = DeletionState.Idle
                return@launch
            }
            val plan = deletionPlan(items)
            if (plan.hasStack) {
                _state.value = DeletionState.Failed(STACK_NOTE)
                return@launch
            }
            val withCompanions = orNull("Finding RAW companions") { companions.withRawCompanions(plan, items) }
            when {
                withCompanions == null || server() != askedOf -> _state.value = DeletionState.Failed(UNREACHABLE)
                withCompanions.serverAssets.isEmpty() && androidConfirmsTrash() -> {
                    phoneDeletions.send(withCompanions.phoneFiles)
                    _state.value = DeletionState.Idle
                }
                else -> {
                    plannedWith = askedOf
                    _state.value = DeletionState.Confirming(withCompanions)
                }
            }
        }
    }

    /** Deletes the plan being confirmed: on the server first, and on the phone only once the server has. */
    fun confirm() {
        val plan = (_state.value as? DeletionState.Confirming)?.plan ?: return
        _state.value = DeletionState.Deleting
        viewModelScope.launch {
            val failure = if (server() != plannedWith) UNREACHABLE else trashOnServer(plan.serverAssets)
            if (failure != null) {
                _state.value = DeletionState.Failed(failure)
                return@launch
            }
            phoneDeletions.send(plan.phoneFiles)
            _state.value = DeletionState.Idle
            // The trashed assets leave the grid with the next server timeline.
            if (plan.serverAssets.isNotEmpty() && orNull("Refresh after deleting") { repository.freshTimeline() } == null) {
                Log.i(TAG, "Refresh after deleting failed; the trashed assets show until the next refresh")
            }
        }
    }

    /** Closes the confirmation or the failure. */
    fun dismiss() {
        val state = _state.value
        if (state is DeletionState.Confirming || state is DeletionState.Failed) _state.value = DeletionState.Idle
    }

    /** Null when the server took [assetIds] (or there were none), else why nothing was deleted. */
    private suspend fun trashOnServer(assetIds: Set<String>): String? {
        if (assetIds.isEmpty()) return null
        return try {
            trash.trash(assetIds)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: ImmichPermissionException) {
            NO_PERMISSION
        } catch (_: IOException) {
            UNREACHABLE
        } catch (e: Exception) {
            Log.w(TAG, "Trashing on the server failed", e)
            UNREACHABLE
        }
    }

    /**
     * [block]'s result, or null if it failed in any way. A failure other than the server's is a bug
     * here: it is logged as [step]'s, and it too must end the delete rather than the view model's scope.
     */
    private suspend fun <T : Any> orNull(step: String, block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "$step failed", e)
        null
    }
}

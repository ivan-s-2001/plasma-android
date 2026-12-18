package app.plasmatv.tv.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.plasmatv.core.sync.DatasetChoice
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.TransferProgress
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.data.sync.PlasmaSyncController
import app.plasmatv.tv.data.sync.syncErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Which side replaces the other is decided here and nowhere in the screens.

internal fun DatasetChoice.pending(controller: CloudSyncController) = PendingChoice(localDateMs, cloudDateMs) { useCloud ->
    controller.confirm(useCloud, this)
}

internal fun DatasetChoice.pending(controller: PlasmaSyncController) = PendingChoice(localDateMs, cloudDateMs) { useServer ->
    controller.confirm(this, useServer)
}

/**
 * Compare the two sets, then apply the user's answer. [linked] runs once there is nothing left to ask,
 * before the state settles — a settled state therefore implies the callback already ran.
 * Settings and onboarding use it for the cloud storages; Plasma Sync asks inside its own panel flow.
 * [progress], when given, surfaces the route's counted work so a slow comparison shows «N из M»
 * instead of an indistinguishable eternal connecting line.
 */
internal class DataChoiceState(
    private val scope: CoroutineScope,
    private val connect: suspend () -> PendingChoice?,
    private val linked: () -> Unit,
    progress: kotlinx.coroutines.flow.StateFlow<TransferProgress?>? = null,
    private val onCancel: () -> Unit = {},
) {
    data class State(val choice: PendingChoice? = null, val busy: Boolean = false, val error: SyncError? = null,
        val progress: TransferProgress? = null)

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var progressJob: Job? = null

    init {
        progress?.let { flow ->
            progressJob = scope.launch { flow.collect { value -> mutableState.update { it.copy(progress = value) } } }
        }
    }

    /** Connects silently; a choice appears only when both sides hold different user data. */
    fun compare() = run(State()) {
        val choice = connect()
        if (choice == null) linked() else mutableState.update { it.copy(choice = choice) }
    }

    fun choose(useRemote: Boolean) {
        val choice = mutableState.value.choice ?: return
        run(State(choice)) {
            choice.confirm(useRemote)
            // Q-FLAKE 2026-12-10: notify before the state settles. The two writes are consecutive
            // (no suspension between them), so observing the settled state implies [linked] ran.
            linked()
            mutableState.value = State()
        }
    }

    /** Leaving the sheet answers nothing. */
    fun cancel() {
        job?.cancel()
        job = null
        onCancel()
        mutableState.value = State()
    }

    /** Stops the progress collector when the owning composable leaves composition. */
    fun dispose() {
        progressJob?.cancel()
        progressJob = null
        job?.cancel()
        job = null
    }

    private fun run(start: State, action: suspend () -> Unit) {
        if (mutableState.value.busy) return
        mutableState.value = start.copy(busy = true, error = null, progress = mutableState.value.progress)
        job = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val reason = syncErrorReason(e)
                mutableState.update { it.copy(error = reason, choice = it.choice.takeUnless { reason == SyncError.STALE_CHOICE }) }
            }
            mutableState.update { it.copy(busy = false) }
        }
    }
}

internal fun cloudDataChoice(scope: CoroutineScope, controller: CloudSyncController, linked: () -> Unit) =
    DataChoiceState(scope, { controller.connect()?.pending(controller) }, linked, controller.downloadProgress)

@Composable
internal fun CloudDataChoiceSheet(service: CloudService, data: DataChoiceState, errorText: (SyncError) -> String, onDismiss: () -> Unit) {
    val state by data.state.collectAsState()
    DatasetChoiceSheet(service.choice, state.choice, state.busy, state.error?.let(errorText), state.progress,
        data::choose, data::compare, onDismiss)
}

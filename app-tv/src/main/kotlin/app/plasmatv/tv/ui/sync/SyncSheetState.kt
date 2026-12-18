package app.plasmatv.tv.ui.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.ProviderAuthState
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.data.sync.syncErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The shared model of sheet operations (A48, review W2-a34 P3): onboarding and Settings used to keep
 * their own busy guard, operation job, error state and exception mapping. One host now — the screens
 * keep their own sheets, focus anchors and words; only the operation plumbing is shared.
 */
internal class SyncSheetHost(private val scope: CoroutineScope) {
    val busy = mutableStateOf(false)
    val error = mutableStateOf<SyncError?>(null)
    private var operation: Job? = null

    /** Runs [action] once at a time; a failure lands in [error] via [syncErrorReason]. */
    fun run(action: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error.value = syncErrorReason(e) }
            finally {
                // A cancelled earlier operation must not release the guard of a newer one.
                if (operation === coroutineContext[Job]) { operation = null; busy.value = false }
            }
        }
        operation = job
        job.start()
    }

    /** Cancels the running operation when a sheet closes; the guard is free at once. */
    fun cancel() { operation?.cancel(); operation = null; busy.value = false }
}

/** One cloud storage as both screens collect it: the controller's flows, without words. */
internal class CloudCardState(
    val controller: CloudSyncController,
    val auth: ProviderAuthState,
    val enabled: Boolean,
    val status: ProviderStatus?,
    val setupError: SyncError?,
    val migration: MigrationState?,
) {
    val authorized get() = auth.phase == ProviderAuthPhase.AUTHORIZED
}

@Composable
internal fun rememberCloudCardState(controller: CloudSyncController): CloudCardState {
    val auth by controller.authState.collectAsState()
    val enabled by controller.enabled.collectAsState()
    val statuses by controller.status.collectAsState()
    val setupError by controller.error.collectAsState()
    val migration by controller.migration.collectAsState()
    return CloudCardState(controller, auth, enabled, statuses[controller.providerId], setupError, migration)
}
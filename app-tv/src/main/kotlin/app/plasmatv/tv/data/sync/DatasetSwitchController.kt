package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.SyncError
import kotlinx.coroutines.flow.Flow

/**
 * 8b (owner decision 2026-12-10): the controller surface the mandatory dataset-switch question
 * drives. Cloud storage ([CloudSyncController]) and Plasma Sync ([PlasmaSyncController]) share the
 * SAME question, the SAME silent acceptance and the SAME answer path, so the root modal covers ANY
 * connected provider — one answer per new group, different groups in turn.
 */
interface DatasetSwitchController {
    /** Route id; also the key of this provider in [status]. */
    val providerId: String
    /** The controller's own error (null when none); the watcher reads it together with [status]. */
    val error: Flow<SyncError?>
    /** Per-route statuses of the runtime, keyed by route id. */
    val status: Flow<Map<String, ProviderStatus>>

    /** Silent acceptance of a proven foreign-group head; false when the user must decide. */
    suspend fun acceptForeignGroupIfProven(): Boolean

    /** Captures the compared group and the route that presented it. Null when the wait resolved. */
    suspend fun waitingQuestion(): DatasetSwitchQuestion?
}

class DatasetSwitchQuestion(
    val group: String,
    val localDateMs: Long? = null,
    val cloudDateMs: Long? = null,
    val confirm: suspend (useCloud: Boolean) -> Unit,
)

internal fun ProviderStatus?.awaitsDatasetChoice(): Boolean =
    this?.phase == ProviderPhase.PAUSED &&
        error in setOf(SyncError.INITIAL_CHOICE_REQUIRED, SyncError.BOOTSTRAP_REQUIRED, SyncError.GENERATION_CONFLICT)

internal fun needsDatasetChoice(error: SyncError?, status: ProviderStatus?): Boolean =
    error == SyncError.INITIAL_CHOICE_REQUIRED || (error == null && status.awaitsDatasetChoice())

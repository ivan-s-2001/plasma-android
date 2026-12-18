package app.plasmatv.core.sync

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope

/** Success scope is explicit: durable peer receipt is different from cloud storage. */
@kotlinx.serialization.Serializable
enum class DeliveryScope { PEER, STORAGE }
data class ExchangeResult(val provider: String, val scope: DeliveryScope, val uploaded: Int, val downloaded: Int, val error: SyncError? = null, val morePending: Boolean = false,
    /** The active generation's journal size the provider saw this pass: the runtime folds the journal
     * (generation switch) when it reaches [JOURNAL_CAP] instead of letting the cloud grow unbounded
     * (owner decision 2026-12-08). Null when the storage cannot count it. */
    val journalCount: Int? = null)
interface SyncProvider {
    val id: String
    val requiresNetwork: Boolean get() = true
    val deliveryScope: DeliveryScope get() = DeliveryScope.STORAGE
    /** Optional change hint stream; scheduler owns cancellation and retry. Polling remains authoritative. */
    suspend fun watchChanges(wake: () -> Unit) { kotlinx.coroutines.awaitCancellation() }
    suspend fun exchange(): ExchangeResult
}

/** Failure of one route never cancels the other; cancellation still propagates to all I/O. */
suspend fun exchangeOne(p: SyncProvider): ExchangeResult = try { p.exchange() }
    catch (e: Exception) { ExchangeResult(p.id, p.deliveryScope, 0, 0, exchangeError(e)) }

/** Include call sites without exception messages that may contain provider data. */
internal fun logSyncException(e: Exception) {
    java.util.logging.Logger.getLogger("SyncRuntime").warning(
        "${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}"
    )
}

/** Classify route failures without consuming structured cancellation. */
fun exchangeError(e: Exception): SyncError = when (e) {
    is CancellationException -> throw e
    is SyncFailure -> e.reason
    is java.net.SocketTimeoutException -> SyncError.TIMEOUT
    is IOException -> SyncError.OFFLINE
    is IllegalArgumentException -> SyncError.INVALID_DATA
    else -> { logSyncException(e); SyncError.TEMPORARY_FAILURE }
}

suspend fun exchangeAll(providers: List<SyncProvider>): List<ExchangeResult> = supervisorScope {
    providers.map { p -> async { exchangeOne(p) } }.map { it.await() }
}

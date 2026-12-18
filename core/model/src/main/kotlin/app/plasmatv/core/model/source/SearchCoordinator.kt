package app.plasmatv.core.model.source

import kotlinx.coroutines.flow.Flow

interface SearchCoordinator {
    /**
     * Cold flow. [refresh] bypasses completed cached answers, while still allowing concurrent
     * collectors to share the same active server request. Ordinary readers can still use a fresh
     * answer during a refresh. Failed and cancelled refreshes preserve its original expiry.
     * A request is cancelled when its last collector leaves.
     */
    fun search(query: TorrentSearchQuery, source: SearchMode, refresh: Boolean = false): Flow<SearchState>

    /** Reports each check as it starts and completes. At most two checks are active. */
    fun checkAll(): Flow<ServerCheck>

    suspend fun check(serverId: SearchServerId): ServerCheck?
}

sealed interface SearchState {
    data class Trying(val server: SearchServer, val index: Int, val total: Int, val failedBefore: List<ServerFailure>) : SearchState
    data class Results(val server: SearchServer, val items: List<SourceCandidate>, val elapsedMs: Long, val replaced: ServerFailure?) : SearchState
    data class Empty(val server: SearchServer, val recheckedOn: SearchServer?) : SearchState
    data class PinnedFailed(val server: SearchServer, val failure: ServerFailure) : SearchState
    data class AllFailed(val failures: List<ServerFailure>) : SearchState
    data class Offline(val ownTried: ServerFailure?) : SearchState
}

data class ServerFailure(val server: SearchServer, val reason: SearchFailureReason)

sealed interface SearchFailureReason {
    data object Timeout : SearchFailureReason
    data object NetworkError : SearchFailureReason
    data class Http5xx(val code: Int) : SearchFailureReason
    data class HttpError(val code: Int) : SearchFailureReason
    data class RateLimited(val retryAfter: Long?) : SearchFailureReason
    data object WrongKey : SearchFailureReason
    data object BadFormat : SearchFailureReason
    data object Disabled : SearchFailureReason
    data object Paused : SearchFailureReason
}

sealed interface ServerStatus {
    data object Unknown : ServerStatus
    data class Ok(val ms: Long) : ServerStatus
    data class Slow(val ms: Long) : ServerStatus
    data object Down : ServerStatus
    data object WrongKey : ServerStatus
    data class RateLimited(val untilMs: Long) : ServerStatus
    data object Off : ServerStatus
    data object Checking : ServerStatus
}

/** Observable status and timestamps are device-local. Wall-clock values use epoch milliseconds. */
data class ServerObservation(
    val status: ServerStatus = ServerStatus.Unknown,
    val checkedAtMs: Long? = null,
    val pausedUntilMs: Long? = null,
    val failure: SearchFailureReason? = null,
)

data class SearchRuntimeState(
    val servers: Map<SearchServerId, ServerObservation> = emptyMap(),
    val lastSuccessful: SearchServerId? = null,
)

data class ServerCheck(
    val server: SearchServer,
    val observation: ServerObservation,
    val result: SearchProbeResult? = null,
)

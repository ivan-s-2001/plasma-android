package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.SearchCoordinator
import app.plasmatv.core.model.source.SearchFailureReason
import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerGroup
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchState
import app.plasmatv.core.model.source.ServerCheck
import app.plasmatv.core.model.source.ServerFailure
import app.plasmatv.core.model.source.ServerObservation
import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchProvider
import app.plasmatv.core.model.source.TorrentSearchQuery
import app.plasmatv.core.network.NetworkCounters
import app.plasmatv.core.network.NetworkCounters.Operation.TORRENT_SEARCH
import app.plasmatv.core.network.NetworkCounters.Outcome as MetricOutcome
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Providers are prepared by the application and shared between consumers for the same configuration. */
class SearchEndpoint(
    val server: SearchServer,
    val provider: TorrentSearchProvider,
    val probe: suspend () -> SearchProbeResult,
)

interface SearchRuntimeStore {
    suspend fun read(): SearchRuntimeState
    suspend fun update(transform: (SearchRuntimeState) -> SearchRuntimeState)
}

class DefaultSearchCoordinator(
    private val endpoints: suspend () -> List<SearchEndpoint>,
    private val runtime: SearchRuntimeStore,
    private val online: () -> Boolean,
    private val wallTimeMs: () -> Long = System::currentTimeMillis,
    private val elapsedTimeMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    /** Supervising scope shared by all search consumers, typically the application. */
    private val requestScope: CoroutineScope,
) : SearchCoordinator {
    private data class Cached(val items: List<SourceCandidate>, val elapsedMs: Long, val expiresAtMs: Long)
    private data class CacheKey(
        val query: TorrentSearchQuery,
        val id: SearchServerId,
        val baseUrl: String,
        val provider: TorrentSearchProvider,
    )

    private sealed interface Outcome {
        data class Answer(val value: Cached, val fromCache: Boolean) : Outcome
        data class Failed(val reason: SearchFailureReason) : Outcome
    }

    private data class Completed(val endpoint: SearchEndpoint, val outcome: Outcome)
    private data class RaceResult(val winner: Completed?, val failures: List<ServerFailure>)

    private inner class Flight(key: CacheKey, endpoint: SearchEndpoint) {
        var subscribers = 0
        val request = requestScope.async(start = CoroutineStart.LAZY) {
            val outcome = searchEndpoint(endpoint, key.query)
            synchronized(lock) {
                if (flights[key] === this@Flight && outcome is Outcome.Answer) {
                    cache[key] = outcome.value
                    if (cache.size > CACHE_CAPACITY) cache.remove(cache.keys.first())
                }
            }
            outcome
        }
    }

    private val lock = Any()
    private val cache = LinkedHashMap<CacheKey, Cached>(CACHE_CAPACITY, 0.75f, true)
    private val flights = mutableMapOf<CacheKey, Flight>()
    private val checkSlots = Semaphore(2)

    override fun search(query: TorrentSearchQuery, source: SearchMode, refresh: Boolean): Flow<SearchState> = flow {
        val ordered = endpoints().sortedBy { it.server.position }
        val pinned = (source as? SearchMode.Pinned)?.let { mode -> ordered.firstOrNull { it.server.id == mode.serverId } }
        if (source is SearchMode.Pinned && pinned == null) {
            emit(SearchState.AllFailed(emptyList()))
            return@flow
        }

        val connected = online()
        if (!connected) {
            val own = (if (pinned == null) ordered else listOf(pinned))
                .firstOrNull { it.server.enabled && it.server.isLocalOwnServer() }
            if (own == null) {
                emit(SearchState.Offline(null))
            } else {
                emit(SearchState.Trying(own.server, 1, 1, emptyList()))
                when (val result = attempt(own, query, refresh)) {
                    is Outcome.Answer -> {
                        recordAnswer(own.server, result)
                        emit(SearchState.Results(own.server, result.value.items, result.value.elapsedMs, null))
                    }
                    is Outcome.Failed -> emit(SearchState.Offline(ServerFailure(own.server, result.reason)))
                }
            }
            return@flow
        }

        if (pinned != null) {
            emit(pinnedSearch(pinned, query, refresh))
            return@flow
        }

        val initial = runtime.read()
        val enabled = ordered.filter { it.server.enabled }
        val ready = enabled.filterNot { initial.isPaused(it.server.id) }
        val candidates = ready.ifEmpty { enabled }.sortedBy { it.server.id != initial.lastSuccessful }
        val skipped = ordered.mapNotNull {
            when {
                !it.server.enabled -> ServerFailure(it.server, SearchFailureReason.Disabled)
                it !in candidates -> ServerFailure(it.server, SearchFailureReason.Paused)
                else -> null
            }
        }
        val deadline = elapsedTimeMs() + SEARCH_LIMIT_MS
        val race = race(candidates, query, refresh, deadline)
        val winner = race.winner
        if (winner == null) {
            val failures = (race.failures + skipped).associateBy { it.server.id }
            emit(SearchState.AllFailed(ordered.mapNotNull { failures[it.server.id] }))
            return@flow
        }
        val first = candidates.first().server
        val replaced = if (winner.endpoint.server.id == first.id) null else
            race.failures.firstOrNull { it.server.id == first.id } ?: ServerFailure(first, SearchFailureReason.Timeout)
        val answer = (winner.outcome as Outcome.Answer).value
        if (answer.items.isNotEmpty()) {
            emit(SearchState.Results(winner.endpoint.server, answer.items, answer.elapsedMs, replaced))
        } else {
            emit(recheckEmpty(winner.endpoint.server, ordered, candidates, race.failures, query, refresh, deadline, replaced))
        }
    }

    private suspend fun FlowCollector<SearchState>.pinnedSearch(
        endpoint: SearchEndpoint,
        query: TorrentSearchQuery,
        refresh: Boolean,
    ): SearchState {
        val server = endpoint.server
        if (!server.enabled) return SearchState.PinnedFailed(server, ServerFailure(server, SearchFailureReason.Disabled))
        emit(SearchState.Trying(server, 1, 1, emptyList()))
        return when (val outcome = attempt(endpoint, query, refresh)) {
            is Outcome.Answer -> {
                recordAnswer(server, outcome)
                if (outcome.value.items.isEmpty()) SearchState.Empty(server, null)
                else SearchState.Results(server, outcome.value.items, outcome.value.elapsedMs, null)
            }
            is Outcome.Failed -> {
                recordFailure(server, outcome.reason)
                SearchState.PinnedFailed(server, ServerFailure(server, outcome.reason))
            }
        }
    }

    private suspend fun FlowCollector<SearchState>.race(
        candidates: List<SearchEndpoint>,
        query: TorrentSearchQuery,
        refresh: Boolean,
        deadline: Long,
    ): RaceResult = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope RaceResult(null, emptyList())

        val completed = Channel<Completed>(Channel.UNLIMITED)
        val active = linkedMapOf<SearchServerId, Job>()
        val failures = mutableListOf<ServerFailure>()
        var next = 0
        var hedgeAt = Long.MAX_VALUE
        suspend fun startNext() {
            val server = candidates[next++]
            val waiting = candidates.take(next - 1).filter { it.server.id in active }
                .map { ServerFailure(it.server, SearchFailureReason.Timeout) }
            emit(SearchState.Trying(server.server, next, candidates.size, failures.toList() + waiting))
            active[server.server.id] = launch {
                completed.send(Completed(server, attempt(server, query, refresh)))
            }
            hedgeAt = elapsedTimeMs() + HEDGE_DELAY_MS
        }

        try {
            startNext()
            while (active.isNotEmpty()) {
                val now = elapsedTimeMs()
                if (now >= deadline) break
                val until = if (next < candidates.size) minOf(deadline, hedgeAt) else deadline
                val outcome = if (until <= now) completed.tryReceive().getOrNull()
                else withTimeoutOrNull(until - now) { completed.receive() }
                if (outcome == null) {
                    if (next < candidates.size && elapsedTimeMs() < deadline) startNext()
                    continue
                }
                active.remove(outcome.endpoint.server.id)
                when (val result = outcome.outcome) {
                    is Outcome.Answer -> {
                        active.values.forEach(Job::cancel)
                        recordAnswer(outcome.endpoint.server, result)
                        return@coroutineScope RaceResult(outcome, failures.toList())
                    }
                    is Outcome.Failed -> {
                        failures += ServerFailure(outcome.endpoint.server, result.reason)
                        recordFailure(outcome.endpoint.server, result.reason)
                        if (next < candidates.size) startNext()
                    }
                }
            }
            for (server in candidates.take(next).filter { it.server.id in active }) {
                active.getValue(server.server.id).cancel()
                recordFailure(server.server, SearchFailureReason.Timeout)
            }
            val failed = failures.mapTo(HashSet()) { it.server.id }
            RaceResult(null, failures + candidates.filter { it.server.id !in failed }
                .map { ServerFailure(it.server, SearchFailureReason.Timeout) })
        } finally {
            active.values.forEach(Job::cancel)
            completed.cancel()
        }
    }

    private suspend fun recheckEmpty(
        first: SearchServer,
        ordered: List<SearchEndpoint>,
        candidates: List<SearchEndpoint>,
        failures: List<ServerFailure>,
        query: TorrentSearchQuery,
        refresh: Boolean,
        deadline: Long,
        replaced: ServerFailure?,
    ): SearchState {
        val differentGroup = if (first.group == SearchServerGroup.A) SearchServerGroup.B else SearchServerGroup.A
        val second = ordered.firstOrNull { endpoint ->
            endpoint in candidates && endpoint.server.group == differentGroup &&
                failures.none { it.server.id == endpoint.server.id }
        } ?: return SearchState.Empty(first, null)
        val remaining = deadline - elapsedTimeMs()
        if (remaining <= 0) return SearchState.Empty(first, null)
        return when (val result = withTimeoutOrNull(remaining) { attempt(second, query, refresh) }
            ?: Outcome.Failed(SearchFailureReason.Timeout)) {
            is Outcome.Answer -> {
                recordAnswer(second.server, result)
                if (result.value.items.isEmpty()) SearchState.Empty(first, second.server)
                else SearchState.Results(second.server, result.value.items, result.value.elapsedMs, replaced)
            }
            is Outcome.Failed -> {
                recordFailure(second.server, result.reason)
                SearchState.Empty(first, null)
            }
        }
    }

    private suspend fun attempt(endpoint: SearchEndpoint, query: TorrentSearchQuery, refresh: Boolean): Outcome {
        val key = CacheKey(query, endpoint.server.id, endpoint.server.baseUrl, endpoint.provider)
        var metric = MetricOutcome.MISS
        return NetworkCounters.shared.measure(TORRENT_SEARCH, {
            if (it is Outcome.Failed) MetricOutcome.ERROR else metric
        }) {
            val flight = synchronized(lock) {
                val previous = cache[key]
                // Ordinary readers can use a fresh answer while an explicit refresh is in flight.
                if (!refresh && previous != null && elapsedTimeMs() < previous.expiresAtMs) {
                    metric = MetricOutcome.HIT
                    return@measure Outcome.Answer(previous, fromCache = true)
                }
                val existing = flights[key]
                if (existing != null) {
                    metric = MetricOutcome.JOIN
                    existing.subscribers++
                    existing
                } else {
                    if (!refresh && previous != null) metric = MetricOutcome.STALE
                    Flight(key, endpoint).also { created ->
                        created.subscribers = 1
                        flights[key] = created
                        created.request.invokeOnCompletion {
                            synchronized(lock) { flights.remove(key, created) }
                        }
                    }
                }
            }
            try {
                flight.request.await()
            } finally {
                val cancel = synchronized(lock) {
                    --flight.subscribers == 0 && flights.remove(key, flight)
                }
                if (cancel) withContext(NonCancellable) { flight.request.cancelAndJoin() }
            }
        }
    }

    private suspend fun searchEndpoint(endpoint: SearchEndpoint, query: TorrentSearchQuery): Outcome {
        val started = elapsedTimeMs()
        return try {
            val items = withTimeoutOrNull(SERVER_LIMIT_MS) { endpoint.provider.search(query) }
                ?: return Outcome.Failed(SearchFailureReason.Timeout)
            val finished = elapsedTimeMs()
            val ttl = if (items.isEmpty()) EMPTY_TTL_MS else RESULT_TTL_MS
            Outcome.Answer(Cached(items, finished - started, finished + ttl), fromCache = false)
        } catch (e: TorrentSearchException) {
            Outcome.Failed(e.error.reason())
        }
    }

    override fun checkAll(): Flow<ServerCheck> = channelFlow {
        val connected = online()
        endpoints().sortedBy { it.server.position }.map { endpoint ->
            launch {
                val server = endpoint.server
                if (!server.enabled) {
                    send(ServerCheck(server, ServerObservation(ServerStatus.Off)))
                } else if (connected || server.isLocalOwnServer()) {
                    checkSlots.withPermit {
                        send(ServerCheck(server, ServerObservation(ServerStatus.Checking)))
                        send(probe(endpoint, connected))
                    }
                }
            }
        }.joinAll()
    }

    override suspend fun check(serverId: SearchServerId): ServerCheck? {
        val endpoint = endpoints().firstOrNull { it.server.id == serverId } ?: return null
        val connected = online()
        if (!connected && !endpoint.server.isLocalOwnServer()) return null
        return checkSlots.withPermit { probe(endpoint, connected) }
    }

    private suspend fun probe(endpoint: SearchEndpoint, connected: Boolean): ServerCheck {
        val result = withTimeoutOrNull(SERVER_LIMIT_MS) { endpoint.probe() } ?: SearchProbeResult.Timeout
        val observation = when (result) {
            is SearchProbeResult.Ok -> successObservation(result.ms)
            else -> failureObservation(result.reason(), pause = connected)
        }
        runtime.update { it.withObservation(endpoint.server.id, observation) }
        return ServerCheck(endpoint.server, observation, result)
    }

    private suspend fun recordAnswer(server: SearchServer, answer: Outcome.Answer) {
        runtime.update { state ->
            val current = if (answer.fromCache) state else
                state.withObservation(server.id, successObservation(answer.value.elapsedMs))
            current.copy(lastSuccessful = server.id)
        }
    }

    private suspend fun recordFailure(server: SearchServer, reason: SearchFailureReason) {
        runtime.update { it.withObservation(server.id, failureObservation(reason, pause = true)) }
    }

    private fun successObservation(ms: Long) =
        ServerObservation(if (ms > 3_000L) ServerStatus.Slow(ms) else ServerStatus.Ok(ms), checkedAtMs = wallTimeMs())

    private fun failureObservation(reason: SearchFailureReason, pause: Boolean): ServerObservation {
        val now = wallTimeMs()
        val retryMs = ((reason as? SearchFailureReason.RateLimited)?.retryAfter ?: 0L)
            .coerceIn(0L, (Long.MAX_VALUE - now.coerceAtLeast(0L)) / 1_000L) * 1_000L
        val until = now + maxOf(PAUSE_MS, retryMs)
        val status = when (reason) {
            SearchFailureReason.WrongKey -> ServerStatus.WrongKey
            is SearchFailureReason.RateLimited -> ServerStatus.RateLimited(until)
            else -> ServerStatus.Down
        }
        return ServerObservation(status, now, until.takeIf { pause }, reason)
    }

    private fun SearchRuntimeState.withObservation(id: SearchServerId, observation: ServerObservation) =
        copy(servers = servers + (id to observation))

    private fun SearchRuntimeState.isPaused(id: SearchServerId) = (servers[id]?.pausedUntilMs ?: Long.MIN_VALUE) > wallTimeMs()

    private companion object {
        const val CACHE_CAPACITY = 32
        const val RESULT_TTL_MS = 60_000L
        const val EMPTY_TTL_MS = 5_000L
        const val HEDGE_DELAY_MS = 4_000L
        const val SERVER_LIMIT_MS = 10_000L
        const val SEARCH_LIMIT_MS = 20_000L
        const val PAUSE_MS = 5 * 60_000L
    }
}

private fun SearchServer.isLocalOwnServer(): Boolean {
    if (isBuiltin) return false
    val host = baseUrl.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
    if (host == "localhost" || host.endsWith(".local")) return true
    val address = host.split('.').map { it.toIntOrNull() ?: return false }
    if (address.size != 4 || address.any { it !in 0..255 }) return false
    return address[0] == 10 || (address[0] == 192 && address[1] == 168) ||
        (address[0] == 172 && address[1] in 16..31)
}

private fun TorrentSearchError.reason(): SearchFailureReason = when (this) {
    TorrentSearchError.Timeout -> SearchFailureReason.Timeout
    TorrentSearchError.Unreachable -> SearchFailureReason.NetworkError
    is TorrentSearchError.Unauthorized -> SearchFailureReason.WrongKey
    is TorrentSearchError.RateLimited -> SearchFailureReason.RateLimited(retryAfterSeconds)
    is TorrentSearchError.HttpError -> httpFailure(httpCode)
    is TorrentSearchError.InvalidResponse, TorrentSearchError.NotConfigured -> SearchFailureReason.BadFormat
}

private fun SearchProbeResult.reason(): SearchFailureReason = when (this) {
    SearchProbeResult.Timeout -> SearchFailureReason.Timeout
    SearchProbeResult.NetworkError -> SearchFailureReason.NetworkError
    SearchProbeResult.WrongKey -> SearchFailureReason.WrongKey
    is SearchProbeResult.RateLimited -> SearchFailureReason.RateLimited(retryAfter)
    is SearchProbeResult.HttpError -> httpFailure(code)
    SearchProbeResult.BadFormat -> SearchFailureReason.BadFormat
    is SearchProbeResult.Ok -> error("Successful check has no failure")
}

private fun httpFailure(code: Int): SearchFailureReason =
    if (code in 500..599) SearchFailureReason.Http5xx(code) else SearchFailureReason.HttpError(code)

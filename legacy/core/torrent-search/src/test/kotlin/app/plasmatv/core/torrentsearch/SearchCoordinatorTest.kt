package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.*
import app.plasmatv.core.network.NetworkCounters
import app.plasmatv.core.network.NetworkCounters.Label
import app.plasmatv.core.network.NetworkCounters.Operation.TORRENT_SEARCH
import app.plasmatv.core.network.NetworkCounters.Outcome
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SearchCoordinatorTest {
    private val query = TorrentSearchQuery("Test media")
    private val release = SourceCandidate(ProviderId("fixture"), "fixture", "Test media", emptyList(),
        TorrentLocator.Magnet("magnet:?xt=urn:btih:0000000000000000000000000000000000000001", InfoHash.parse("0000000000000000000000000000000000000001")!!),
        null, null, null, null, Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)

    private class Runtime : SearchRuntimeStore {
        var state = SearchRuntimeState()
        override suspend fun read() = state
        override suspend fun update(transform: (SearchRuntimeState) -> SearchRuntimeState) {
            state = transform(state)
        }
    }

    private class Scenario(private val scope: TestScope, private val connected: Boolean) {
        val runtime = Runtime()
        val endpoints = mutableListOf<SearchEndpoint>()
        val starts = mutableListOf<Pair<String, Long>>()
        val cancellations = mutableListOf<String>()
        private val now get() = scope.testScheduler.currentTime

        val coordinator = DefaultSearchCoordinator({ endpoints.toList() }, runtime, { connected }, { now }, { now }, scope.backgroundScope)

        fun server(
            name: String,
            group: SearchServerGroup = SearchServerGroup.A,
            enabled: Boolean = true,
            url: String = "https://$name.example",
            probe: suspend () -> SearchProbeResult = { SearchProbeResult.Ok(100, SearchProbeDetails()) },
            search: suspend () -> List<SourceCandidate>,
        ): SearchServer {
            val server = SearchServer(SearchServerId(name), name, url, SearchServerType.JACRED,
                group != SearchServerGroup.OWN, group, enabled, endpoints.size)
            val provider = object : TorrentSearchProvider {
                override val id = ProviderId(name)
                override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> {
                    starts += name to now
                    return try {
                        search()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        cancellations += name
                        throw cancelled
                    }
                }
            }
            endpoints += SearchEndpoint(server, provider, probe)
            return server
        }
    }

    private fun failWith(reason: TorrentSearchError): Nothing = throw TorrentSearchException(reason)

    @Test fun `first success returns results without replacement and feeds the server cache`() = runTest {
        val s = Scenario(this, true)
        val first = s.server("first") { listOf(release) }
        s.server("second") { error("unexpected request") }
        repeat(2) {
            val result = s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results
            assertEquals(first, result.server)
            assertEquals(listOf(release), result.items)
            assertNull(result.replaced)
        }
        assertEquals(listOf("first" to 0L), s.starts)
        assertEquals(first.id, s.runtime.state.lastSuccessful)
        assertEquals(ServerStatus.Ok(0), s.runtime.state.servers[first.id]?.status)
    }

    @Test fun `concurrent readers share one call for the same pinned query`() = runTest {
        val s = Scenario(this, true)
        val server = s.server("first") { delay(1_000); listOf(release) }
        val mode = SearchMode.Pinned(server.id)
        val before = searchMetrics()
        val first = async { s.coordinator.search(query, mode).last() }
        val second = async { s.coordinator.search(query, mode).last() }

        assertTrue(first.await() is SearchState.Results)
        assertTrue(second.await() is SearchState.Results)
        assertEquals(listOf("first" to 0L), s.starts)
        assertEquals(mapOf(Outcome.MISS to 1L, Outcome.JOIN to 1L), searchMetricChanges(before))
    }

    @Test fun `expired empty pinned answer is fetched again`() = runTest {
        val s = Scenario(this, true)
        val server = s.server("first") { emptyList() }
        val mode = SearchMode.Pinned(server.id)

        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Empty)
        advanceTimeBy(5_000)
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Empty)
        assertEquals(listOf("first" to 0L, "first" to 5_000L), s.starts)
    }

    @Test fun `phone and TV share the first server while its hedge wins only on TV`() = runTest {
        val s = Scenario(this, true)
        val server = s.server("first") { delay(8_000); listOf(release) }
        val mirror = s.server("mirror", SearchServerGroup.B) { delay(1_000); listOf(release) }
        val tv = async { s.coordinator.search(query, SearchMode.Auto).last() }
        val phone = async { s.coordinator.search(query, SearchMode.Pinned(server.id)).last() }

        assertEquals(mirror, (tv.await() as SearchState.Results).server)
        assertFalse(phone.isCompleted)
        assertTrue(s.cancellations.isEmpty())
        assertEquals(server, (phone.await() as SearchState.Results).server)
        assertEquals(listOf("first" to 0L, "mirror" to 4_000L), s.starts)
    }

    @Test fun `transport is cancelled only when the last subscriber leaves`() = runTest {
        val s = Scenario(this, true)
        val mode = SearchMode.Pinned(s.server("first") { delay(8_000); listOf(release) }.id)
        val before = searchMetrics()
        val first = async { s.coordinator.search(query, mode).last() }
        val second = async { s.coordinator.search(query, mode).last() }
        runCurrent()

        first.cancelAndJoin()
        assertFalse(second.isCompleted)
        assertTrue(s.cancellations.isEmpty())
        second.cancelAndJoin()
        assertEquals(listOf("first"), s.cancellations)
        assertEquals(mapOf(Outcome.CANCEL to 2L), searchMetricChanges(before))
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Results)
        assertEquals(listOf("first" to 0L, "first" to 0L), s.starts)
    }

    private fun searchMetrics(): Map<Label, NetworkCounters.Totals> =
        NetworkCounters.shared.snapshot().filterKeys { it.operation == TORRENT_SEARCH }

    private fun searchMetricChanges(before: Map<Label, NetworkCounters.Totals>): Map<Outcome, Long> =
        searchMetrics().mapValues { (label, total) -> total.count - (before[label]?.count ?: 0) }
            .filterValues { it != 0L }.mapKeys { (label, _) -> label.outcome }

    @Test fun `empty answers across both groups are reused until explicit retry`() = runTest {
        val s = Scenario(this, true)
        val first = s.server("first") { emptyList() }
        val second = s.server("second", SearchServerGroup.B) { emptyList() }
        assertEquals(SearchState.Empty(first, second), s.coordinator.search(query, SearchMode.Auto).last())
        assertEquals(SearchState.Empty(second, first), s.coordinator.search(query, SearchMode.Auto).last())
        assertEquals(listOf("first" to 0L, "second" to 0L), s.starts)

        assertEquals(SearchState.Empty(first, second), s.coordinator.search(query, SearchMode.Auto, refresh = true).last())
        assertEquals(listOf("first", "second", "first", "second"), s.starts.map { it.first })
    }

    @Test fun `nonempty answer expires later than an empty answer`() = runTest {
        val s = Scenario(this, true)
        val mode = SearchMode.Pinned(s.server("first") { listOf(release) }.id)
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Results)
        advanceTimeBy(59_999)
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Results)
        assertEquals(1, s.starts.size)
        advanceTimeBy(1)
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Results)
        assertEquals(listOf("first" to 0L, "first" to 60_000L), s.starts)
    }

    @Test fun `fresh cached results remain available during and after a failed refresh`() = runTest {
        val s = Scenario(this, true)
        val finishRefresh = CompletableDeferred<Unit>()
        val mode = SearchMode.Pinned(s.server("first") {
            when (s.starts.size) {
                1 -> listOf(release)
                2 -> {
                    finishRefresh.await()
                    failWith(TorrentSearchError.Unreachable)
                }
                else -> error("Refresh failure should preserve the fresh cache entry")
            }
        }.id)
        val cached = s.coordinator.search(query, mode).last() as SearchState.Results
        val refresh = async { s.coordinator.search(query, mode, refresh = true).last() }
        runCurrent()
        assertEquals(2, s.starts.size)

        val reader = async { s.coordinator.search(query, mode).last() }
        runCurrent()
        assertTrue("A fresh cache hit must complete while refresh is suspended", reader.isCompleted)
        assertEquals(cached, reader.await())
        assertFalse(refresh.isCompleted)

        finishRefresh.complete(Unit)
        assertTrue(refresh.await() is SearchState.PinnedFailed)
        assertEquals(cached, s.coordinator.search(query, mode).last())
        assertEquals(2, s.starts.size)
    }

    @Test fun `cancelled refresh preserves the entry and a successful empty refresh replaces it`() = runTest {
        val s = Scenario(this, true)
        val mode = SearchMode.Pinned(s.server("first") {
            when (s.starts.size) {
                1 -> listOf(release)
                2 -> CompletableDeferred<List<SourceCandidate>>().await()
                3 -> emptyList()
                else -> error("Unexpected search")
            }
        }.id)
        val cached = s.coordinator.search(query, mode).last() as SearchState.Results
        val refresh = async { s.coordinator.search(query, mode, refresh = true).last() }
        runCurrent()
        refresh.cancelAndJoin()
        assertEquals(listOf("first"), s.cancellations)
        assertEquals(cached, s.coordinator.search(query, mode).last())
        assertEquals(2, s.starts.size)

        assertTrue(s.coordinator.search(query, mode, refresh = true).last() is SearchState.Empty)
        assertTrue(s.coordinator.search(query, mode).last() is SearchState.Empty)
        assertEquals(3, s.starts.size)
    }

    @Test fun `cache distinguishes addresses even when the same provider is reused`() = runTest {
        val s = Scenario(this, true)
        val changedRelease = release.copy(sourceId = "other-address")
        val server = s.server("first") { if (s.starts.size == 1) listOf(release) else listOf(changedRelease) }
        val endpoint = s.endpoints.single()
        val mode = SearchMode.Pinned(server.id)

        assertEquals(listOf(release), (s.coordinator.search(query, mode).last() as SearchState.Results).items)
        s.endpoints[0] = SearchEndpoint(server.copy(baseUrl = "https://different.example"), endpoint.provider, endpoint.probe)
        repeat(2) {
            assertEquals(listOf(changedRelease), (s.coordinator.search(query, mode).last() as SearchState.Results).items)
        }
        assertEquals(2, s.starts.size)
    }

    @Test fun `cancelled flight cannot publish a response after its subscriber leaves`() = runTest {
        val replacement = release.copy(sourceId = "replacement")
        var calls = 0
        var onResponseTime: (() -> Unit)? = null
        val server = BuiltinSearchServers.all.first()
        val provider = object : TorrentSearchProvider {
            override val id = ProviderId("fixture")
            override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> =
                if (++calls == 1) listOf(release) else listOf(replacement)
        }
        val coordinator = DefaultSearchCoordinator(
            { listOf(SearchEndpoint(server, provider) { error("Unexpected probe") }) },
            Runtime(), { true },
            elapsedTimeMs = {
                if (calls == 1) onResponseTime?.also { onResponseTime = null }?.invoke()
                testScheduler.currentTime
            },
            requestScope = backgroundScope,
        )
        val mode = SearchMode.Pinned(server.id)
        val first = async { coordinator.search(query, mode).last() }
        // Run the subscriber's cleanup after the provider returned, before the flight takes the cache lock.
        onResponseTime = {
            first.cancel()
            runCurrent()
        }
        runCurrent()
        assertTrue(first.isCancelled)
        first.join()

        assertEquals(listOf(replacement), (coordinator.search(query, mode).last() as SearchState.Results).items)
        assertEquals(2, calls)
    }

    @Test fun `late result with old server address or credential does not populate the new cache`() = runTest {
        for (changeAddress in listOf(false, true)) {
            val started = mutableListOf<SearchEndpointConfig>()
            val adapters = SearchServerAdapters(listOf(object : SearchServerAdapterFactory {
                override val type = SearchServerType.JACKETT
                override val acceptsApiKey = true
                override fun create(config: SearchEndpointConfig) = object : SearchServerAdapter {
                    override val id = config.id
                    override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> {
                        started += config
                        val old = config.baseUrl.host == "old.example" && config.apiKey == "fixture-old"
                        delay(if (old) 1_000 else 10)
                        return if (old) emptyList() else listOf(release)
                    }
                    override suspend fun probe() = SearchProbeResult.Ok(1, SearchProbeDetails())
                }
            }))
            var server = SearchServer(SearchServerId("own"), "Fixture", "https://old.example", SearchServerType.JACKETT,
                false, SearchServerGroup.OWN, true, 0)
            var apiKey = "fixture-old"
            val coordinator = DefaultSearchCoordinator(
                { adapters.endpoints(listOf(server), mapOf(server.id to apiKey)) }, Runtime(), { true },
                elapsedTimeMs = { testScheduler.currentTime }, requestScope = backgroundScope,
            )
            val mode = SearchMode.Pinned(server.id)
            val old = async { coordinator.search(query, mode).last() }
            runCurrent()
            if (changeAddress) server = server.copy(baseUrl = "https://updated.example")
            else apiKey = "fixture-updated"

            assertTrue(coordinator.search(query, mode).last() is SearchState.Results)
            assertTrue(old.await() is SearchState.Empty)
            assertTrue(coordinator.search(query, mode).last() is SearchState.Results)
            assertEquals(2, started.size)
        }
    }

    @Test fun `four second hedge keeps the first call until the second answers at five seconds`() = runTest {
        val s = Scenario(this, true)
        val first = s.server("first") { delay(8_000); listOf(release) }
        val second = s.server("second") { delay(1_000); listOf(release) }
        val search = async { s.coordinator.search(query, SearchMode.Auto).toList() }
        runCurrent()
        advanceTimeBy(3_999)
        assertEquals(listOf("first" to 0L), s.starts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("first" to 0L, "second" to 4_000L), s.starts)
        assertTrue(s.cancellations.isEmpty())
        advanceTimeBy(1_000)
        runCurrent()
        val states = search.await()
        val trying = states[1] as SearchState.Trying
        assertEquals(listOf(ServerFailure(first, SearchFailureReason.Timeout)), trying.failedBefore)
        assertEquals(2, trying.index)
        val answer = states.last() as SearchState.Results
        assertEquals(second, answer.server)
        assertEquals(ServerFailure(first, SearchFailureReason.Timeout), answer.replaced)
        assertEquals(listOf("first"), s.cancellations)
        assertNull(s.runtime.state.servers[first.id])
    }

    @Test fun `first still wins at six seconds when the hedge is slower`() = runTest {
        val s = Scenario(this, true)
        val first = s.server("first") { delay(6_000); listOf(release) }
        s.server("second") { delay(4_000); listOf(release) }
        val search = async { s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results }
        advanceTimeBy(6_000)
        runCurrent()
        val answer = search.await()
        assertEquals(first, answer.server)
        assertNull(answer.replaced)
        assertEquals(listOf("second"), s.cancellations)
        assertEquals(ServerStatus.Slow(6_000), s.runtime.state.servers[first.id]?.status)
    }

    @Test fun `server errors and network errors advance immediately and pause with retry after`() = runTest {
        val failures = listOf(
            TorrentSearchError.HttpError(500) to SearchFailureReason.Http5xx(500),
            TorrentSearchError.RateLimited(600) to SearchFailureReason.RateLimited(600),
            TorrentSearchError.Unauthorized(401) to SearchFailureReason.WrongKey,
            TorrentSearchError.InvalidResponse("fixture") to SearchFailureReason.BadFormat,
            TorrentSearchError.Unreachable to SearchFailureReason.NetworkError,
        )
        for ((error, reason) in failures) {
            val now = testScheduler.currentTime
            val s = Scenario(this, true)
            val first = s.server("first") { delay(7); failWith(error) }
            s.server("second") { listOf(release) }
            val result = s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results
            assertEquals(ServerFailure(first, reason), result.replaced)
            assertEquals(listOf("first" to now, "second" to now + 7), s.starts)
            val paused = if (error is TorrentSearchError.RateLimited) 600_000 else 300_000
            assertEquals(now + 7 + paused, s.runtime.state.servers[first.id]?.pausedUntilMs)
        }
    }

    @Test fun `one paused server is skipped while all paused servers restore the queue`() = runTest {
        val s = Scenario(this, true)
        val first = s.server("first") { listOf(release) }
        val second = s.server("second") { listOf(release) }
        val paused = ServerObservation(pausedUntilMs = 100_000)
        s.runtime.state = SearchRuntimeState(mapOf(first.id to paused))
        assertEquals(second, (s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results).server)
        s.runtime.state = SearchRuntimeState(mapOf(first.id to paused, second.id to paused))
        assertEquals(first, (s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results).server)
        assertEquals(listOf("second" to 0L, "first" to 0L), s.starts)
    }

    @Test fun `last success is first and disabled servers never run even if pinned`() = runTest {
        val s = Scenario(this, true)
        s.server("first") { error("wrong priority") }
        val disabled = s.server("disabled", enabled = false) { error("disabled") }
        val last = s.server("last") { listOf(release) }
        s.runtime.state = SearchRuntimeState(lastSuccessful = last.id)
        assertEquals(last, (s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results).server)
        assertEquals(SearchState.PinnedFailed(disabled, ServerFailure(disabled, SearchFailureReason.Disabled)),
            s.coordinator.search(query, SearchMode.Pinned(disabled.id)).last())
        assertEquals(listOf("last" to 0L), s.starts)
    }

    @Test fun `overall time expires at twenty seconds with a reason for every server`() = runTest {
        val s = Scenario(this, true)
        repeat(7) { index -> s.server("server$index") { delay(100_000); emptyList() } }
        val search = async { s.coordinator.search(query, SearchMode.Auto).last() as SearchState.AllFailed }
        advanceTimeBy(19_999)
        assertFalse(search.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        val failures = search.await().failures
        assertEquals(20_000L, testScheduler.currentTime)
        assertEquals(7, failures.size)
        assertTrue(failures.all { it.reason == SearchFailureReason.Timeout })
        assertFalse(s.starts.any { it.second >= 20_000 })
        assertEquals(10_000L, s.runtime.state.servers[s.endpoints.first().server.id]?.checkedAtMs)
    }

    @Test fun `empty A rechecks one B with both empty`() = runTest {
        val s = Scenario(this, true)
        val a = s.server("a") { emptyList() }
        s.server("same") { error("same group") }
        val b = s.server("b", SearchServerGroup.B) { emptyList() }
        s.server("other-b", SearchServerGroup.B) { error("only one recheck") }
        assertEquals(SearchState.Empty(a, b), s.coordinator.search(query, SearchMode.Auto).last())
        assertEquals(listOf("a" to 0L, "b" to 0L), s.starts)
    }

    @Test fun `empty A stays empty if B fails`() = runTest {
        val s = Scenario(this, true)
        val a = s.server("a") { emptyList() }
        s.server("b", SearchServerGroup.B) { failWith(TorrentSearchError.Unreachable) }
        s.server("other-b", SearchServerGroup.B) { error("only one recheck") }
        assertEquals(SearchState.Empty(a, null), s.coordinator.search(query, SearchMode.Auto).last())
        assertEquals(listOf("a" to 0L, "b" to 0L), s.starts)
    }

    @Test fun `empty A with a nonempty recheck presents B only`() = runTest {
        val s = Scenario(this, true)
        s.server("a") { emptyList() }
        val b = s.server("b", SearchServerGroup.B) { listOf(release) }
        assertEquals(SearchState.Results(b, listOf(release), 0, null), s.coordinator.search(query, SearchMode.Auto).last())
        assertEquals(b.id, s.runtime.state.lastSuccessful)
    }

    @Test fun `own empty result rechecks the first ready built in from A`() = runTest {
        val s = Scenario(this, true)
        val own = s.server("own", SearchServerGroup.OWN) { emptyList() }
        s.server("b", SearchServerGroup.B) { error("group B") }
        val a = s.server("a") { emptyList() }
        assertEquals(SearchState.Empty(own, a), s.coordinator.search(query, SearchMode.Auto).last())
    }

    @Test fun `pinned success and failure never switch`() = runTest {
        val s = Scenario(this, true)
        s.server("first") { error("must not fall back") }
        val pin = s.server("pin") { listOf(release) }
        val failed = s.server("failed") { failWith(TorrentSearchError.Unreachable) }
        assertEquals(pin, (s.coordinator.search(query, SearchMode.Pinned(pin.id)).last() as SearchState.Results).server)
        assertEquals(SearchState.PinnedFailed(failed, ServerFailure(failed, SearchFailureReason.NetworkError)),
            s.coordinator.search(query, SearchMode.Pinned(failed.id)).last())
        assertEquals(listOf("pin" to 0L, "failed" to 0L), s.starts)
    }

    @Test fun `offline never contacts public endpoints and accepts the first own LAN answer`() = runTest {
        val s = Scenario(this, false)
        val public = s.server("public") { error("public server") }
        s.server("public-own", SearchServerGroup.OWN) { error("public own server") }
        val lan = s.server("lan", SearchServerGroup.OWN, url = "http://172.31.0.2:9117") { listOf(release) }
        s.server("lan-two", SearchServerGroup.OWN, url = "http://jackett.local") { error("only one") }
        assertEquals(SearchState.Offline(null), s.coordinator.search(query, SearchMode.Pinned(public.id)).last())
        assertEquals(lan, (s.coordinator.search(query, SearchMode.Auto).last() as SearchState.Results).server)
        assertEquals(setOf(lan.id), s.runtime.state.servers.keys)
        assertEquals(listOf("lan" to 0L), s.starts)
    }

    @Test fun `offline own failure reports reason without pausing any server`() = runTest {
        val s = Scenario(this, false)
        s.server("public") { error("public server") }
        val lan = s.server("lan", SearchServerGroup.OWN, url = "http://localhost") { failWith(TorrentSearchError.Unreachable) }
        assertEquals(SearchState.Offline(ServerFailure(lan, SearchFailureReason.NetworkError)),
            s.coordinator.search(query, SearchMode.Auto).last())
        assertTrue(s.runtime.state.servers.isEmpty())
    }

    @Test fun `cancelling collection cancels both active jobs and stops future hedges`() = runTest {
        val s = Scenario(this, true)
        repeat(3) { index -> s.server("server$index") { delay(100_000); emptyList() } }
        val search = async { s.coordinator.search(query, SearchMode.Auto).collect() }
        advanceTimeBy(4_000)
        runCurrent()
        search.cancelAndJoin()
        advanceTimeBy(30_000)
        assertEquals(listOf("server0" to 0L, "server1" to 4_000L), s.starts)
        assertEquals(setOf("server0", "server1"), s.cancellations.toSet())
        assertTrue(s.runtime.state.servers.isEmpty())
    }

    @Test fun `check all emits partial results and runs no more than two probes at once`() = runTest {
        val s = Scenario(this, true)
        var checking = 0
        var peak = 0
        val reported = mutableListOf<ServerCheck>()
        repeat(5) { index ->
            s.server("server$index", enabled = index != 4, probe = {
                checking++
                peak = maxOf(peak, checking)
                delay(if (index == 0) 100 else 200)
                checking--
                SearchProbeResult.Ok(100, SearchProbeDetails())
            }) { error("check is not search") }
        }
        val check = async { s.coordinator.checkAll().toList(reported) }
        runCurrent()
        assertEquals(2, checking)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, reported.count { it.result != null })
        check.await()
        assertEquals(2, peak)
        assertEquals(4, reported.count { it.result != null })
        assertEquals(1, reported.count { it.observation.status == ServerStatus.Off })
        assertEquals(4, s.runtime.state.servers.size)
        assertNull(s.runtime.state.lastSuccessful)
    }
}

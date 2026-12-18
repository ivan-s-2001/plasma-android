package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.core.network.NetworkCounters
import app.plasmatv.core.network.NetworkCounters.Operation.TORRSERVER_STATS
import app.plasmatv.core.network.NetworkCounters.Outcome
import app.plasmatv.tv.playback.SessionStats
import app.plasmatv.tv.playback.TorrentSessionHolder
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/**
 * A60-3: one owner of the statistics poll of the active session. The audit (A60 P1) found the
 * preparation splash, the player controls, the heartbeat and the phone each running their own stats
 * loop against one session. These probes drive the consumers the way the screens do — through
 * [TorrentSelection.statsAt] — and count the reads the session actually receives, the same count the
 * PlasmaNet `torrserver_stats` counter records per call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActiveSessionStatsTest {
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val otherHash = InfoHash.parse("b".repeat(40))!!
    private fun source(hash: InfoHash = this.hash) = SourceCandidate(
        ProviderId("test"), hash.hex, "Sintel", listOf("Blender"),
        TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
        Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
    )
    private val video = TorrentFile(TorrentFileId(42), "Season 2/S02E03.mkv", 1000)
    private val subtitle = TorrentFile(TorrentFileId(7), "S02E03.ru.srt", 100)

    private inner class Session(override val infoHash: InfoHash = hash) : TorrentSession {
        val metadata = TorrentMetadata(hash, "Test", listOf(subtitle, video, TorrentFile(TorrentFileId(43), "S02E04.mkv", 1000)))
        var closed = 0
        val prepared = mutableListOf<TorrentFileId>()
        override suspend fun awaitMetadata(timeout: Duration) = metadata
        override suspend fun prepare(fileId: TorrentFileId): StreamHandle { prepared += fileId; return StreamHandle("http://example.test/stream", 1000, null) }
        override suspend fun close() { closed++ }
        var statsCalls = 0
        var statsError: Exception? = null
        /** Distinguishes this session's snapshots so a stale read is observable. */
        var statsValue: Long = 0
        /** Suspends forever, so a read is left in flight when the owner is stopped. */
        var statsHangs = false
        /** Optional gate to pause an in-flight stats() call until released by the test. */
        var statsGate: CompletableDeferred<Unit>? = null
        var statsStarted = 0
        var statsCancelled = 0
        override suspend fun stats(): TorrentStats = NetworkCounters.shared.measure(TORRSERVER_STATS) {
            statsCalls++
            statsStarted++
            try {
                if (statsHangs) awaitCancellation()
                statsGate?.await()
            } catch (e: CancellationException) {
                statsCancelled++
                throw e
            }
            statsError?.let { throw it }
            TorrentStats(TorrentState.WORKING, null, null, null, null, statsValue)
        }
    }

    private class Engine(private val openSession: suspend () -> TorrentSession) : TorrentEngine {
        override suspend fun probe() = "MatriX.test"
        override suspend fun open(locator: TorrentLocator) = openSession()
    }

    private fun selection(testScope: TestScope, engine: Engine) =
        TorrentSelection(
            testScope,
            TorrentSessionHolder(testScope.backgroundScope),
            StandardTestDispatcher(testScope.testScheduler),
            nowMs = { testScope.testScheduler.currentTime },
        ) { engine }

    private fun torrserverStatsCount(outcome: Outcome? = null): Long =
        NetworkCounters.shared.snapshot().entries.sumOf { (label, totals) ->
            if (label.operation == TORRSERVER_STATS && (outcome == null || label.outcome == outcome)) totals.count else 0L
        }

    // (1) The audit scenario: the preparing splash, the player controls and the phone on one session,
    // with the heartbeat as the owner's idle rate underneath. One owner, one read per fastest period.

    @Test fun `all consumers on one session poll at most once per period`() = runTest {
        val session = Session().apply { statsValue = 42 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val beforeSubscribe = torrserverStatsCount(Outcome.MISS)
        // The three polling consumers of the audit, each subscribing at its own rate. The heartbeat is
        // the owner's idle rate, subsumed while these subscriptions are active.
        val seen = List(3) { mutableListOf<TorrentStats?>() }
        val consumers = listOf(1_000L, 2_000L, 2_000L).mapIndexed { i, interval ->
            launch { selection.statsAt(interval).collect { seen[i] += it } }
        }
        runCurrent()
        assertEquals("initial read must fire once for all consumers", 1L, torrserverStatsCount(Outcome.MISS) - beforeSubscribe)
        seen.forEach { list -> assertEquals(42L, list.lastOrNull()?.preloadedBytes) }

        val beforeWindow = torrserverStatsCount(Outcome.MISS)
        advanceTimeBy(5_000); runCurrent()
        val requests = torrserverStatsCount(Outcome.MISS) - beforeWindow
        // One owner at the fastest period (1 s): exact 5 reads over 5 s (lower and upper bounds via PlasmaNet).
        assertTrue("expected at least 5 PlasmaNet torrserver_stats reads over 5 s, got $requests", requests >= 5L)
        assertTrue("expected at most 5 PlasmaNet torrserver_stats reads over 5 s, got $requests", requests <= 5L)
        assertEquals(6, session.statsCalls)
        consumers.forEach(Job::cancel)
        selection.clear(); runCurrent()
    }

    // (2) One owner per active session: rate, heartbeat, lifetime and snapshot isolation.

    @Test fun `the poll runs at the fastest active subscription`() = runTest {
        val session = Session()
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val slow = launch { selection.statsAt(10_000).collect {} }
        val fast = launch { selection.statsAt(1_000).collect {} }
        runCurrent()
        val before = session.statsCalls
        advanceTimeBy(3_000); runCurrent()
        val requests = session.statsCalls - before
        // At the 1 s rate there are reads at 1, 2 and 3 s; the 10 s subscriber alone would give none.
        assertTrue("expected the fast rate to drive the poll, got $requests reads over 3 s", requests >= 2)
        slow.cancel(); fast.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `heartbeat keeps polling while no consumer reads`() = runTest {
        val session = Session()
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val before = session.statsCalls
        advanceTimeBy(25_000); runCurrent()
        val requests = session.statsCalls - before
        // Idle owner: the 10 s heartbeat, so reads at 10 and 20 s within the window.
        assertEquals(2, requests)
        selection.clear(); runCurrent()
    }

    @Test fun `last unwatch at the timer boundary switches back to heartbeat before reading`() = runTest {
        val session = Session()
        val owner = SessionStats(backgroundScope, session, heartbeatMs = 10_000L,
            nowMs = { testScheduler.currentTime })
        owner.start()
        val phone = launch(UnconfinedTestDispatcher(testScheduler)) { owner.snapshots(2_000L).collect {} }
        runCurrent()
        assertEquals(1, session.statsCalls)
        launch { delay(2_000L); phone.cancelAndJoin() }
        runCurrent()
        advanceTimeBy(2_000L); runCurrent()
        assertEquals("unwatch at the 2s timeout must prevent that read", 1, session.statsCalls)
        advanceTimeBy(7_999L); runCurrent()
        assertEquals(1, session.statsCalls)
        advanceTimeBy(1L); runCurrent()
        assertEquals("heartbeat resumes at 10s", 2, session.statsCalls)
        owner.stop()
    }

    @Test fun `changing the session resets the snapshot and cancels the old poll`() = runTest {
        val first = Session().apply { statsValue = 1 }
        val second = Session(otherHash).apply { statsValue = 2 }
        var opened = 0
        val selection = selection(this, Engine { if (opened++ == 0) first else second })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val seen = mutableListOf<TorrentStats?>()
        val consumer = launch { selection.statsAt(1_000).collect { seen += it } }
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        val firstCallsBefore = first.statsCalls
        assertTrue("the first session must be polled while active", firstCallsBefore >= 1)
        assertEquals(1L, seen.lastOrNull()?.preloadedBytes)
        seen.clear()
        // A new release replaces the session: the snapshot resets to null, the old poll stops and closes.
        selection.select(source(otherHash)); runCurrent()
        assertTrue("consumer must observe null reset when session changes", seen.contains(null))
        selection.prepare(video.id); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertEquals("the old session must be closed", 1, first.closed)
        assertEquals("the old poll must stop", firstCallsBefore, first.statsCalls)
        assertTrue("the new session is polled", second.statsCalls >= 1)
        assertEquals(2L, seen.lastOrNull()?.preloadedBytes)
        consumer.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `closing the session stops the poll and clears the snapshot`() = runTest {
        val session = Session().apply { statsValue = 9 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val seen = mutableListOf<TorrentStats?>()
        val consumer = launch { selection.statsAt(1_000).collect { seen += it } }
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        val before = session.statsCalls
        assertTrue("the session must be polled while open", before >= 1)
        assertEquals(9L, seen.lastOrNull()?.preloadedBytes)
        selection.clear(); runCurrent()
        assertNull("closing the session must reset the consumer's snapshot to null", seen.last())
        val afterClose = mutableListOf<TorrentStats?>()
        val idleConsumer = launch { selection.statsAt(1_000).collect { afterClose += it } }
        runCurrent()
        assertEquals("closed selection must emit null to subscribers", listOf<TorrentStats?>(null), afterClose)
        idleConsumer.cancel()
        advanceTimeBy(20_000); runCurrent()
        assertEquals("no read after the session is closed", before, session.statsCalls)
        consumer.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `a consumer never sees another session's stats`() = runTest {
        val first = Session().apply { statsValue = 1 }
        val second = Session(otherHash).apply { statsValue = 2 }
        var opened = 0
        val selection = selection(this, Engine { if (opened++ == 0) first else second })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val seen = mutableListOf<TorrentStats?>()
        val consumer = launch { selection.statsAt(1_000).collect { seen += it } }
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertTrue("the consumer must see the first session's snapshot", seen.any { it?.preloadedBytes == 1L })
        seen.clear()
        // Switch to the second torrent; the consumer follows the owner to the new session.
        selection.select(source(otherHash)); runCurrent()
        selection.prepare(video.id); runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertTrue("the new session's snapshot must arrive", seen.any { it?.preloadedBytes == 2L })
        assertFalse("the old session's snapshot must never arrive", seen.any { it?.preloadedBytes == 1L })
        consumer.cancel()
        selection.clear(); runCurrent()
    }

    // (3) Cancellation is not swallowed and the poll stops with the session; failures keep the contract.

    @Test fun `cancelling the last consumer leaves the heartbeat only`() = runTest {
        val session = Session()
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val consumer = launch { selection.statsAt(1_000).collect {} }
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        val whileActive = session.statsCalls
        assertTrue("the consumer must have driven reads while active", whileActive >= 1)
        consumer.cancel(); runCurrent()
        val afterCancel = session.statsCalls
        advanceTimeBy(5_000); runCurrent()
        // With no consumer the owner falls back to the 10 s heartbeat, not the 1 s rate.
        val idle = session.statsCalls - afterCancel
        assertTrue("expected the heartbeat rate after the consumer left, got $idle reads over 5 s", idle <= 1)
        selection.clear(); runCurrent()
    }

    @Test fun `a failing stats read while Ready is tolerated and the owner keeps polling`() = runTest {
        val session = Session().apply { statsValue = 123 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Ready)

        val seen = mutableListOf<TorrentStats?>()
        val consumer = launch { selection.statsAt(1_000).collect { seen += it } }
        runCurrent()
        assertEquals(123L, seen.lastOrNull()?.preloadedBytes)

        // Server fails while Ready: session stays alive, but snapshot clears to null (no frozen stale values).
        session.statsError = TorrentEngineException(TorrentEngineError.Timeout)
        advanceTimeBy(1_000); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Ready)
        assertNull("failed stats read in Ready must clear snapshot instead of freezing stale values", seen.last())

        // Owner keeps polling and publishes fresh stats once the server recovers.
        session.statsError = null
        session.statsValue = 456
        advanceTimeBy(1_000); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Ready)
        assertEquals(456L, seen.lastOrNull()?.preloadedBytes)

        consumer.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `a failing stats read while selecting exposes the loss and stops the poll`() = runTest {
        val session = Session().apply { statsError = TorrentEngineException(TorrentEngineError.SessionClosed) }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        advanceTimeBy(10_000); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Failed)
        assertEquals(1, session.closed)
        val stoppedAt = session.statsCalls
        advanceTimeBy(20_000); runCurrent()
        assertEquals("the poll must stop with the session", stoppedAt, session.statsCalls)
        selection.clear(); runCurrent()
    }

    @Test fun `stopping the owner cancels an in-flight read without reporting a failure`() = runTest {
        // Direct SessionStats probe without TorrentSelection.clear() masking onFailure via session = null:
        // guarantees CancellationException is rethrown and never passed to onFailure (kills m4).
        val session = Session().apply { statsHangs = true }
        val failures = mutableListOf<Exception>()
        val owner = SessionStats(
            backgroundScope,
            session,
            nowMs = { testScheduler.currentTime },
            onFailure = { failures += it },
        )
        owner.start()
        val consumer = launch { owner.snapshots(1_000).collect {} }
        runCurrent()
        assertEquals("read must be in flight", 1, session.statsStarted)
        owner.stop(); runCurrent()
        assertEquals("in-flight stats() must be cancelled on stop", 1, session.statsCancelled)
        assertTrue("CancellationException must never be reported to onFailure, got $failures", failures.isEmpty())
        consumer.cancel()
    }

    // (4) P1-2: immediate first snapshot, no abort of in-flight stats on watch/unwatch, no starvation.

    @Test fun `first snapshot arrives without waiting a full period and survives fast preparing to controls handoff`() = runTest {
        val session = Session().apply { statsValue = 77 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()

        val preparingSeen = mutableListOf<TorrentStats?>()
        val preparing = launch { selection.statsAt(1_000).collect { preparingSeen += it } }
        runCurrent()
        assertEquals("first snapshot must arrive immediately on subscribe", 77L, preparingSeen.lastOrNull()?.preloadedBytes)
        assertEquals(1, session.statsCalls)

        // First frame arrives at 800 ms: PreparingView unmounts, Controls (2 s) mounts right away.
        advanceTimeBy(800); runCurrent()
        preparing.cancel(); runCurrent()
        val controlsSeen = mutableListOf<TorrentStats?>()
        val controls = launch { selection.statsAt(2_000).collect { controlsSeen += it } }
        runCurrent()
        assertEquals("controls must immediately see the fresh snapshot", 77L, controlsSeen.lastOrNull()?.preloadedBytes)
        assertEquals("must not violate <= 1 read per current 2 s period", 1, session.statsCalls)

        controls.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `watch and unwatch do not cancel an in-flight stats read`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val session = Session().apply { statsValue = 55; statsGate = gate }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()

        val seen = mutableListOf<TorrentStats?>()
        val splash = launch { selection.statsAt(1_000).collect { seen += it } }
        runCurrent()
        if (session.statsStarted == 0) { advanceTimeBy(1_000); runCurrent() }
        assertEquals("first read must be in flight", 1, session.statsStarted)

        // Phone (2 s) connects and disconnects while the 1 s read is still in flight.
        val phone = launch { selection.statsAt(2_000).collect {} }
        runCurrent()
        phone.cancel(); runCurrent()
        assertEquals("watch/unwatch must not cancel an in-flight stats() call", 0, session.statsCancelled)

        gate.complete(Unit); runCurrent()
        assertEquals(55L, seen.lastOrNull()?.preloadedBytes)

        splash.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `frequent watch and unwatch churn does not starve heartbeat or a faster subscriber`() = runTest {
        val session = Session().apply { statsValue = 11 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()

        // Heartbeat starvation check: brief 10 s subscriptions every 4 s for 32 s must not reset heartbeat to 0.
        repeat(8) {
            val brief = launch { selection.statsAt(10_000).collect {} }
            runCurrent()
            advanceTimeBy(500); runCurrent()
            brief.cancel(); runCurrent()
            advanceTimeBy(3_500); runCurrent()
        }
        assertTrue("heartbeat must not starve over 32 s of churn, got ${session.statsCalls}", session.statsCalls >= 3)

        // Faster subscriber starvation check: steady 1 s consumer while 2 s consumer flickers every 400 ms for 4 s.
        val steady = launch { selection.statsAt(1_000).collect {} }
        runCurrent()
        val before = session.statsCalls
        repeat(10) {
            val flicker = launch { selection.statsAt(2_000).collect {} }
            runCurrent()
            advanceTimeBy(200); runCurrent()
            flicker.cancel(); runCurrent()
            advanceTimeBy(200); runCurrent()
        }
        val reads = session.statsCalls - before
        assertTrue("steady 1 s consumer must not starve when 2 s consumer flickers, got $reads reads in 4 s", reads >= 3)

        steady.cancel()
        selection.clear(); runCurrent()
    }

    // (5) P2-1: multithreaded Dispatchers.Default session switch never interleaves old session stats after new session.

    @Test fun `rapid session switches on Dispatchers Default never emit old session stats after new session`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val holder = TorrentSessionHolder(scope)
        val currentId = java.util.concurrent.atomic.AtomicLong(0)
        val engine = Engine {
            val id = currentId.incrementAndGet()
            Session(if (id % 2 == 1L) hash else otherHash).apply { statsValue = id }
        }
        val selection = TorrentSelection(scope, holder, Dispatchers.Default) { engine }
        val seen = java.util.Collections.synchronizedList(mutableListOf<Long?>())
        val consumer = scope.launch {
            selection.statsAt(1L).collect { stats -> seen += stats?.preloadedBytes }
        }
        try {
            repeat(60) { i ->
                val targetHash = if (i % 2 == 0) hash else otherHash
                selection.select(source(targetHash))
                withTimeout(5_000) {
                    selection.state.first { it is TorrentSelectionState.Files }
                }
                delay(5)
            }
            selection.clear()
            withTimeout(5_000) {
                while (seen.lastOrNull() != null) delay(1)
            }
            // Monotonicity check: once a newer session's id is observed, an older session's id must never appear after it.
            val snapshot = synchronized(seen) { seen.toList() }
            assertTrue("expected snapshots from multiple sessions, got ${snapshot.size}", snapshot.filterNotNull().distinct().size >= 5)
            var maxSeen = 0L
            for (value in snapshot) {
                if (value != null) {
                    assertTrue(
                        "stale session stats ($value) arrived after newer session ($maxSeen)",
                        value >= maxSeen,
                    )
                    maxSeen = value
                }
            }
        } finally {
            consumer.cancelAndJoin()
            selection.clear()
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    // (6) P2-3: switching episodes within the same torrent reuses the single SessionStats owner.

    @Test fun `switching episodes within the same torrent does not start a second stats loop`() = runTest {
        val session = Session().apply { statsValue = 33 }
        val selection = selection(this, Engine { session })
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val ready = selection.state.value as TorrentSelectionState.Ready

        val phone = launch { selection.statsAt(2_000).collect {} }
        runCurrent()

        val switchSeen = mutableListOf<TorrentStats?>()
        var switchJob: Job? = null
        val standby = selection.stage(ready, source(), onSession = { torrent ->
            switchJob = launch {
                app.plasmatv.tv.playback.switchStatsFlow(selection, torrent, 1_000).collect { switchSeen += it }
            }
        }) { files ->
            files.metadata.videoFiles.last()
        }
        runCurrent()
        assertEquals(33L, switchSeen.lastOrNull()?.preloadedBytes)

        val before = torrserverStatsCount(Outcome.MISS)
        advanceTimeBy(5_000); runCurrent()
        val requests = torrserverStatsCount(Outcome.MISS) - before
        // Single owner at 1 s (fastest of 1 s switch + 2 s phone + 10 s heartbeat): exact 5 reads in 5 s,
        // never 5 + 2..3 from a second independent stats loop on the same active session.
        assertTrue("expected at least 5 reads over 5 s, got $requests", requests >= 5L)
        assertTrue("expected at most 5 reads over 5 s (no second stats loop), got $requests", requests <= 5L)

        switchJob?.cancel()
        standby.commit()
        standby.finish()
        phone.cancel()
        selection.clear(); runCurrent()
    }

    @Test fun `switching to a different torrent polls the transient candidate session`() = runTest {
        val first = Session(hash).apply { statsValue = 10 }
        val second = Session(otherHash).apply { statsValue = 20 }
        var opened = 0
        val selection = selection(this, Engine { if (opened++ == 0) first else second })
        selection.select(source(hash)); runCurrent()
        selection.prepare(video.id); runCurrent()
        val ready = selection.state.value as TorrentSelectionState.Ready

        val switchSeen = mutableListOf<TorrentStats?>()
        var switchJob: Job? = null
        val standby = selection.stage(ready, source(otherHash), onSession = { torrent ->
            switchJob = launch {
                app.plasmatv.tv.playback.switchStatsFlow(selection, torrent, 1_000).collect { switchSeen += it }
            }
        }) { files ->
            files.metadata.videoFiles.first()
        }
        runCurrent()
        assertEquals(20L, switchSeen.lastOrNull()?.preloadedBytes)
        assertEquals(1, second.statsCalls)

        switchJob?.cancel()
        standby.finish()
        selection.clear(); runCurrent()
    }
}

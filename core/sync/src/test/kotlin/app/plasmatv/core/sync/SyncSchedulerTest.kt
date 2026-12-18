package app.plasmatv.core.sync

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSchedulerTest {
    @Test fun schedulerOwnsOneWatcherAndCancelsOnRemoval() = runTest {
        var starts = 0; var stops = 0; var calls = 0
        var hint: (() -> Unit)? = null
        val p = object : SyncProvider {
            override val id = "plasma-sync"
            override suspend fun exchange(): ExchangeResult { calls++; return success(id) }
            override suspend fun watchChanges(wake: () -> Unit) {
                starts++; hint = wake
                try { awaitCancellation() } finally { stops++ }
            }
        }
        val scheduler = SyncScheduler(backgroundScope, listOf(p))
        runCurrent(); assertEquals(1, starts)
        hint!!(); runCurrent(); assertEquals(2, calls); assertEquals(1, starts)
        scheduler.updateProviders(emptyList()); runCurrent(); assertEquals(1, stops)
        scheduler.close()
    }

    /** Owner decision 2026-12-08: a journal that reached the cap asks the runtime to fold it. */
    @Test fun aJournalAtTheCapRunsMaintenanceInsideTheWorker() = runTest {
        val maintained = mutableListOf<String>()
        val p = Provider("google") { success("google").copy(journalCount = JOURNAL_CAP) }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), onMaintenance = { maintained += it })
        repeat(3) { scheduler.request(); runCurrent() }
        assertEquals(listOf("google", "google", "google"), maintained)
        scheduler.close()
    }

    @Test fun maintenanceIsSkippedWhenTheJournalIsSmallOrThePassFailed() = runTest {
        val maintained = mutableListOf<String>()
        val p = Provider("google") { call ->
            if (call == 2) throw IOException()
            success("google").copy(journalCount = if (call == 1) JOURNAL_CAP - 1 else JOURNAL_CAP)
        }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { testScheduler.currentTime },
            retryClock = { testScheduler.currentTime }, retryDelayMs = { 0 }, onMaintenance = { maintained += it })
        runCurrent()                        // small journal: no maintenance
        scheduler.request(); runCurrent()   // failed pass: no maintenance
        advanceTimeBy(1); runCurrent()      // backoff elapsed; at-cap success runs maintenance
        assertEquals(listOf("google"), maintained)
        scheduler.close()
    }
    @Test fun failedExchangeStopsWatcherUntilRetrySucceeds() = runTest {
        var starts = 0; var stops = 0; var calls = 0
        var hint: (() -> Unit)? = null
        val p = object : SyncProvider {
            override val id = "plasma-sync"
            override suspend fun exchange(): ExchangeResult {
                if (++calls == 2) throw SyncFailure(SyncError.OFFLINE)
                return success(id)
            }
            override suspend fun watchChanges(wake: () -> Unit) {
                starts++; hint = wake
                try { awaitCancellation() } finally { stops++ }
            }
        }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { testScheduler.currentTime },
            retryClock = { testScheduler.currentTime }, retryDelayMs = { 1000 })
        runCurrent(); assertEquals(1, starts); assertEquals(0, stops)
        hint!!(); runCurrent()
        assertEquals(ProviderPhase.WAITING_RETRY, scheduler.status.value.getValue(p.id).phase)
        assertEquals(1, stops); assertEquals(1, starts)
        advanceTimeBy(1000); runCurrent()
        assertEquals(3, calls); assertEquals(2, starts); assertEquals(1, stops)
        scheduler.close()
    }
    private class Provider(override val id: String, val action: suspend (Int) -> ExchangeResult) : SyncProvider {
        override val deliveryScope = DeliveryScope.PEER
        var calls = 0
        override suspend fun exchange(): ExchangeResult = action(++calls)
    }
    private fun success(id: String, more: Boolean = false) = ExchangeResult(id, DeliveryScope.PEER, 1, 1, morePending = more)
    @Test fun retryIsIndependentAndChangesDoNotBypassBackoff() = runTest {
        val lan = Provider("lan") { success("lan") }
        val cloud = Provider("cloud") { if (it < 3) throw IOException() else success("cloud") }
        val scheduler = SyncScheduler(backgroundScope, listOf(lan, cloud), clock = { testScheduler.currentTime }, retryClock = { testScheduler.currentTime }, retryDelayMs = { 1000 })
        runCurrent()
        assertEquals(1, lan.calls); assertEquals(1, cloud.calls)
        assertEquals(ProviderPhase.WAITING_RETRY, scheduler.status.value.getValue("cloud").phase)
        repeat(5) { scheduler.request() }; runCurrent()
        assertEquals(2, lan.calls); assertEquals(1, cloud.calls)
        advanceTimeBy(1000); runCurrent()
        assertEquals(2, cloud.calls); assertEquals(2, lan.calls)
        advanceTimeBy(1000); runCurrent()
        assertEquals(3, cloud.calls)
        assertEquals(2000L, scheduler.status.value.getValue("cloud").lastSuccessMs)
        scheduler.close()
    }
    @Test fun storageContentionRetriesWithoutManualResume() = runTest {
        val provider = Provider("cloud") { if (it == 1) throw SyncFailure(SyncError.TEMPORARY_FAILURE) else success("cloud") }
        val scheduler = SyncScheduler(backgroundScope, listOf(provider), clock = { testScheduler.currentTime },
            retryClock = { testScheduler.currentTime }, retryDelayMs = { 1000 })
        runCurrent()
        assertEquals(ProviderPhase.WAITING_RETRY, scheduler.status.value.getValue("cloud").phase)
        advanceTimeBy(1000); runCurrent()
        assertEquals(ProviderPhase.IDLE, scheduler.status.value.getValue("cloud").phase)
        scheduler.close()
    }

    @Test fun actionableFailureStaysPausedAcrossNetworkWakeUntilExplicitResume() = runTest {
        val p = Provider("lan") { if (it == 1) throw SyncFailure(SyncError.PENDING_LIMIT) else success("lan") }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { testScheduler.currentTime }, retryClock = { testScheduler.currentTime })
        runCurrent(); assertEquals(ProviderPhase.PAUSED, scheduler.status.value.getValue("lan").phase)
        scheduler.request(); scheduler.networkAvailable(false); runCurrent()
        assertEquals(ProviderPhase.PAUSED, scheduler.status.value.getValue("lan").phase)
        scheduler.networkAvailable(true); advanceTimeBy(100_000); runCurrent()
        assertEquals(1, p.calls)
        scheduler.resume("lan"); runCurrent()
        assertEquals(2, p.calls); assertEquals(ProviderPhase.IDLE, scheduler.status.value.getValue("lan").phase)
        scheduler.close()
    }
    @Test fun progressIsBatchedButSignificantChangesAreImmediateAndPartialDrainContinues() = runTest {
        val p = Provider("lan") { success("lan", more = it == 1) }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { testScheduler.currentTime }, retryClock = { testScheduler.currentTime }, progressBatchMs = 15_000)
        runCurrent(); assertEquals(2, p.calls)
        repeat(10) { scheduler.changed(progressOnly = true) }; runCurrent()
        advanceTimeBy(14_999); runCurrent(); assertEquals(2, p.calls)
        advanceTimeBy(1); runCurrent(); assertEquals(3, p.calls)
        scheduler.changed(progressOnly = false); runCurrent(); assertEquals(4, p.calls)
        scheduler.close()
    }
    @Test fun removalCancelsInFlightExchangeAndRestoredPauseIsPreserved() = runTest {
        val stopped = CompletableDeferred<Unit>()
        val p = Provider("lan") { try { awaitCancellation() } finally { stopped.complete(Unit) } }
        val initial = ProviderStatus("paused", DeliveryScope.PEER, ProviderPhase.PAUSED, error = SyncError.AUTHORIZATION)
        val paused = Provider("paused") { success("paused") }
        val scheduler = SyncScheduler(backgroundScope, listOf(p, paused), initialStatus = mapOf("paused" to initial))
        runCurrent(); assertEquals(0, paused.calls)
        scheduler.updateProviders(listOf(paused)); runCurrent()
        assertTrue(stopped.isCompleted)
        assertEquals(ProviderPhase.DISABLED, scheduler.status.value.getValue("lan").phase)
        scheduler.resume("paused"); runCurrent(); assertEquals(1, paused.calls)
        scheduler.close()
    }
    @Test fun networkReturnExpeditesRetryWithoutPollingOffline() = runTest {
        val p = Provider("lan") { if (it == 1) throw IOException() else success("lan") }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { testScheduler.currentTime }, retryClock = { testScheduler.currentTime }, retryDelayMs = { 60_000 })
        runCurrent(); scheduler.networkAvailable(false); runCurrent()
        advanceTimeBy(120_000); runCurrent(); assertEquals(1, p.calls)
        scheduler.networkAvailable(true); runCurrent(); assertEquals(2, p.calls)
        scheduler.close()
    }
    @Test fun changingWallClockDoesNotDelayTransportRetry() = runTest {
        var wallOffset = 100_000L
        val p = Provider("lan") { if (it == 1) throw IOException() else success("lan") }
        val scheduler = SyncScheduler(backgroundScope, listOf(p), clock = { wallOffset + testScheduler.currentTime },
            retryClock = { testScheduler.currentTime }, retryDelayMs = { 1000 })
        runCurrent(); assertEquals(1, p.calls)
        wallOffset -= 1_000_000_000L
        advanceTimeBy(1000); runCurrent()
        assertEquals(2, p.calls)
        scheduler.close()
    }

}

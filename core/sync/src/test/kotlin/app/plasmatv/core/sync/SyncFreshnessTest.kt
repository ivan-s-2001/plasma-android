package app.plasmatv.core.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SyncFreshnessTest {
    private val status = MutableStateFlow<Map<String, ProviderStatus>>(emptyMap())
    private val network = MutableStateFlow(true)
    private val foreground = MutableStateFlow<Long?>(null)
    private var now = 1_000_000L

    private fun freshness(scope: kotlinx.coroutines.test.TestScope) =
        SyncFreshnessTracker(scope.backgroundScope, status, network, foreground, clock = { now })

    private fun route(id: String = "gd", phase: ProviderPhase = ProviderPhase.IDLE,
        lastAttempt: Long? = null, lastSuccess: Long? = null, error: SyncError? = null) =
        ProviderStatus(id, DeliveryScope.PEER, phase, lastAttemptMs = lastAttempt, lastSuccessMs = lastSuccess, error = error)

    @Test fun `no enabled routes is always fresh`() = runTest {
        val f = freshness(this)
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
        status.value = mapOf("gd" to route(phase = ProviderPhase.DISABLED, error = SyncError.AUTHORIZATION))
        runCurrent()
        assertEquals("a disabled route with an error is not a route", SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `start catches up until the first exchange completes`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now))
        runCurrent()
        assertEquals(SyncFreshness.CatchingUp, f.state.value)
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `a route that completes with an error is failed`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.WAITING_RETRY, lastAttempt = now, error = SyncError.OFFLINE))
        runCurrent()
        assertEquals(SyncFreshness.Failed, f.state.value)
    }

    @Test fun `a restored error without a new attempt is failed too`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.PAUSED, lastAttempt = now - 10 * 60 * 60 * 1000,
            error = SyncError.AUTHORIZATION))
        runCurrent()
        assertEquals("the previous session's error is a failure now", SyncFreshness.Failed, f.state.value)
    }

    @Test fun `a transient error restored from an earlier session keeps catching up`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.WAITING_RETRY, lastAttempt = now - 10 * 60 * 1000,
            error = SyncError.OFFLINE))
        runCurrent()
        assertEquals("an old offline error with a retry ahead does not cancel catching up", SyncFreshness.CatchingUp, f.state.value)
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `before the first statuses the state is catching up`() = runTest {
        val f = freshness(this)
        assertEquals("no stale flash before the first emission", SyncFreshness.CatchingUp, f.state.value)
    }

    @Test fun `no network is failed`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now))
        runCurrent()
        network.value = false
        runCurrent()
        assertEquals(SyncFreshness.Failed, f.state.value)
    }

    @Test fun `the appearance of the network re-arms catching up`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.WAITING_NETWORK))
        network.value = false
        runCurrent()
        assertEquals(SyncFreshness.Failed, f.state.value)
        now += 1_000
        network.value = true
        runCurrent()
        assertEquals(SyncFreshness.CatchingUp, f.state.value)
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `a foreground return after a long absence re-arms`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
        foreground.value = now
        runCurrent()
        assertEquals("a first foreground is not an absence", SyncFreshness.Fresh, f.state.value)
        now += FOREGROUND_STALE_MS
        foreground.value = now
        runCurrent()
        assertEquals(SyncFreshness.CatchingUp, f.state.value)
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `a short foreground absence keeps the data fresh`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        foreground.value = now
        runCurrent()
        now += FOREGROUND_STALE_MS - 1
        foreground.value = now
        runCurrent()
        assertEquals("a short absence keeps the data fresh", SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `several routes, one failed, is failed`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf(
            "gd" to route("gd", lastAttempt = now, lastSuccess = now),
            "od" to route("od", phase = ProviderPhase.PAUSED, lastAttempt = now, error = SyncError.PENDING_LIMIT),
            "yd" to route("yd", lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Failed, f.state.value)
    }

    @Test fun `a route still exchanging keeps catching up`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.RUNNING, lastAttempt = now))
        runCurrent()
        assertEquals(SyncFreshness.CatchingUp, f.state.value)
    }

    @Test fun `more pending keeps catching up until the pass fully completes`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(phase = ProviderPhase.WAITING_RETRY, lastAttempt = now, lastSuccess = now - 5))
        runCurrent()
        assertEquals("a pass with morePending did not complete", SyncFreshness.CatchingUp, f.state.value)
    }

    @Test fun `a success older than the arming does not complete the catch-up`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now - 1))
        runCurrent()
        assertEquals("the previous session's success is not this start's exchange", SyncFreshness.CatchingUp, f.state.value)
    }

    @Test fun `a background exchange failure after fresh is failed, a later success is fresh again`() = runTest {
        val f = freshness(this)
        runCurrent()
        status.value = mapOf("gd" to route(lastAttempt = now, lastSuccess = now))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
        status.value = mapOf("gd" to route(phase = ProviderPhase.WAITING_RETRY, lastAttempt = now + 1000, lastSuccess = now, error = SyncError.TIMEOUT))
        runCurrent()
        assertEquals(SyncFreshness.Failed, f.state.value)
        status.value = mapOf("gd" to route(lastAttempt = now + 2000, lastSuccess = now + 2000))
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }

    @Test fun `a foreground return with no routes stays fresh`() = runTest {
        val f = freshness(this)
        runCurrent()
        foreground.value = now
        now += FOREGROUND_STALE_MS
        foreground.value = now
        runCurrent()
        assertEquals(SyncFreshness.Fresh, f.state.value)
    }
}
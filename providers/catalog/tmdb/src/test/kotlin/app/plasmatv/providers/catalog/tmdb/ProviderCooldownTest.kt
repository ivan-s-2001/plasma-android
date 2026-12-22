package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import java.time.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProviderCooldownTest {
    private class MutableClock(var time: Long = 1_000L) : Clock() {
        override fun instant() = Instant.ofEpochMilli(time)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private suspend fun error(block: suspend () -> Any?): CatalogError =
        try { block(); throw AssertionError("expected CatalogException") } catch (e: CatalogException) { e.error }

    @Test fun authFailureSuppressesRepeatsAndRecovers() = runTest {
        val clock = MutableClock()
        val gate = ProviderCooldown(clock)
        var calls = 0
        assertEquals(CatalogError.Unauthorized, error { gate.run { calls++; throw CatalogException(CatalogError.Unauthorized) } })
        repeat(10) { assertEquals(CatalogError.Unauthorized, error { gate.run { calls++ } }) }
        assertEquals(1, calls)
        clock.time += 120_001
        assertEquals(42, gate.run { calls++; 42 })
        assertEquals(2, calls)
        assertEquals(43, gate.run { calls++; 43 })
        assertEquals(3, calls)
    }

    @Test fun rateLimitRespectsBoundedRetryAfterAndOnlyOneProbe() = runTest {
        val clock = MutableClock()
        val gate = ProviderCooldown(clock)
        assertEquals(CatalogError.RateLimited(90), error { gate.run { throw CatalogException(CatalogError.RateLimited(90)) } })
        clock.time += 89_000
        assertEquals(CatalogError.RateLimited(1), error { gate.run { fail("must not call") } })
        clock.time += 1_000
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val first = async { gate.run { entered.complete(Unit); finish.await(); 1 } }
        entered.await()
        assertTrue(error { gate.run { fail("one probe at a time") } } is CatalogError.RateLimited)
        finish.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(2, gate.run { 2 })
    }

    @Test fun repeatedNetworkFailurePausesButItemNotFoundDoesNot() = runTest {
        val clock = MutableClock()
        val gate = ProviderCooldown(clock)
        repeat(2) { assertEquals(CatalogError.Unreachable, error { gate.run { throw CatalogException(CatalogError.Unreachable) } }) }
        assertEquals(CatalogError.Unreachable, error { gate.run { fail("must not call") } })
        clock.time += 31_000
        assertEquals(CatalogError.NotFound, error { gate.run { throw CatalogException(CatalogError.NotFound) } })
        assertEquals("ok", gate.run { "ok" })
    }
}

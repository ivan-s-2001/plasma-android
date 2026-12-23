package app.plasmatv.tv.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InspectionFlightsTest {
    @Test fun parallelIdenticalInspectionsShareOneLoad() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val first = async { flights.await<String>("release") { loads++; gate.await(); "metadata" } }
        runCurrent()
        val second = async { flights.await<String>("release") { loads++; "second-loaded" } }
        runCurrent()
        gate.complete(Unit)
        assertEquals("metadata", first.await())
        assertEquals("metadata", second.await())
        assertEquals(1, loads)
    }

    @Test fun differentKeysDoNotShareALoad() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val first = async { flights.await<String>("release-a") { loads++; gate.await(); "a" } }
        runCurrent()
        val second = async { flights.await<String>("release-b") { loads++; gate.await(); "b" } }
        runCurrent()
        gate.complete(Unit)
        assertEquals("a", first.await())
        assertEquals("b", second.await())
        assertEquals(2, loads)
    }

    @Test fun errorReachesEveryWaiter() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val flights = InspectionFlights(scope)
        val gate = CompletableDeferred<Unit>()
        val first = async { runCatching { flights.await<String>("release") { gate.await(); throw IllegalStateException("boom") } } }
        runCurrent()
        val second = async { runCatching { flights.await<String>("release") { "second-loaded" } } }
        runCurrent()
        gate.complete(Unit)
        val e1 = first.await().exceptionOrNull()
        val e2 = second.await().exceptionOrNull()
        scope.cancel()
        assertEquals("boom", e1?.message)
        assertEquals("boom", e2?.message)
    }

    @Test fun lastWaiterLeavingCancelsTheLoad() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loadCancelled = false
        val gate = CompletableDeferred<String>()
        val first = async { flights.await<String>("release") { try { gate.await() } finally { loadCancelled = true } } }
        val second = async { flights.await<String>("release") { "second-loaded" } }
        runCurrent()
        first.cancelAndJoin()
        assertFalse("load outlives a waiter while another still waits", loadCancelled)
        second.cancelAndJoin()
        runCurrent()
        assertTrue("load cancelled when the last waiter leaves", loadCancelled)
    }

    @Test fun aCompletedLoadIsNotRejoinedByALaterRequest() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        assertEquals("one", flights.await<String>("release") { loads++; "one" })
        assertEquals("two", flights.await<String>("release") { loads++; "two" })
        assertEquals(2, loads)
    }
}
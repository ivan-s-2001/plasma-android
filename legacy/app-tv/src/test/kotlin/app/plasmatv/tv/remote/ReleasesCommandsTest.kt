package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReleasesCommandsTest {
    private val command = Command("id", "releases.search", ReleasesSearchArgs("tmdb:movie:1"))
    @Test fun operationIsOwnedAndHasTypedResultAndEvents() = runTest {
        val events = mutableListOf<BackendEvent>()
        val operations = RemoteOperations(this, events::add)
        val id = operations.start(command, "a") { operations.progress(it, "searching"); ReleasesSearchResult(emptyList()) }
        assertNull(operations.get(id, "b"))
        runCurrent()
        val result = operations.get(id, "a")!!
        assertEquals(OperationState.succeeded, result.state)
        assertEquals("releases.search", result.result!!.commandType)
        assertEquals(listOf("operation.progress", "operation.done"), events.map { it.type })
        assertEquals(result, ProtocolCodec.json.decodeFromString(Operation.serializer(), ProtocolCodec.json.encodeToString(Operation.serializer(), result)))
    }
    @Test fun timeoutCancelsUnderlyingSearchAndReleasesResources() = runTest {
        var released = false
        val operations = RemoteOperations(this, {}, timeoutMs = 500)
        val id = operations.start(command, "a") { try { awaitCancellation() } finally { released = true } }
        advanceUntilIdle()
        assertTrue(released)
        assertEquals(ErrorCode.TIMEOUT, operations.get(id, "a")!!.error!!.code)
    }
    @Test fun replacementWaitsForCancellationCleanup() = runTest {
        var released = false
        val operations = RemoteOperations(this, {})
        val id = operations.start(command, "a") { try { awaitCancellation() } finally { withContext(NonCancellable) { delay(20); released = true } } }
        runCurrent()
        operations.cancelAndJoin(id)
        assertTrue(released)
        assertEquals(OperationState.cancelled, operations.get(id, "a")!!.state)
    }
    @Test fun cancellationBeforeDispatchStillSettlesOperation() = runTest {
        val operations = RemoteOperations(this, {})
        val id = operations.start(command, "a") { error("cancelled operation must not start") }
        operations.cancelAndJoin(id)
        assertEquals(OperationState.cancelled, operations.get(id, "a")!!.state)
    }
}

package app.plasmatv.core.sync

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class SyncRuntimeFailureTest {
    private val core = SyncCore(object : SyncStore {
        val state = SyncState("group", "device", "generation")
        override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
    })

    private open class Store : SyncRuntimeStore {
        override val revisions = emptyFlow<Pair<Long, Long>>()
        override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
        override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
    }

    @Test fun initializationReportsReadFailure() = runBlocking {
        val escaped = CompletableDeferred<Throwable>()
        val runtime = SyncRuntime(CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, e -> escaped.complete(e) }),
            core, object : Store() { override suspend fun loadStatus(): Map<String, ProviderStatus> = throw IOException() })
        try {
            runtime.start()
            assertEquals(SyncError.STORAGE, withTimeout(2000) { runtime.setupError.filterNotNull().first() })
            assertFalse(escaped.isCompleted)
        } finally { runtime.shutdown() }
    }

    @Test fun initializationRetriesTemporaryStorageFailure() = runBlocking {
        var attempts = 0
        val runtime = SyncRuntime(this, core, object : Store() {
            override suspend fun loadStatus(): Map<String, ProviderStatus> {
                if (++attempts == 1) throw SyncFailure(SyncError.TEMPORARY_FAILURE)
                return emptyMap()
            }
        })
        try {
            withTimeout(5000) {
                runtime.start()
                assertEquals(SyncError.TEMPORARY_FAILURE, runtime.setupError.filterNotNull().first())
                runtime.setupError.first { it == null }
                assertEquals(2, attempts)
            }
        } finally { runtime.shutdown() }
    }

    @Test fun syncHandlerRecognizesStorageAndDelegatesUnexpectedFailures() = runBlocking {
        for (error in listOf(SyncFailure(SyncError.STORAGE), IllegalStateException("catalog"), OutOfMemoryError())) {
            val escaped = CompletableDeferred<Throwable>()
            val runtime = SyncRuntime(CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, e -> escaped.complete(e) }),
                core, object : Store() { override suspend fun saveStatus(state: Map<String, ProviderStatus>) { throw error } })
            try {
                runtime.start()
                withTimeout(2000) {
                    if (error is SyncFailure) assertEquals(error.reason, runtime.setupError.filterNotNull().first())
                    else {
                        assertSame(error, escaped.await())
                        assertNull(runtime.setupError.value)
                    }
                }
            } finally { runtime.shutdown() }
        }
    }

    @Test fun unexpectedExchangeFailureBacksOffWhileCancellationEscapes() {
        assertEquals(SyncError.TEMPORARY_FAILURE, exchangeError(IllegalStateException()))
        assertThrows(CancellationException::class.java) { exchangeError(CancellationException()) }
    }

    /** DS 7.8 / research §1: freshness re-arms after a long absence, so the foreground time is recorded. */
    @Test fun onForegroundRecordsTheWallClock() = runBlocking {
        val runtime = SyncRuntime(CoroutineScope(SupervisorJob()), core, object : Store() {}, nowMs = { 42_000L })
        try {
            runtime.onForeground()
            assertEquals(42_000L, runtime.foregroundAt.value)
        } finally { runtime.shutdown() }
    }
}

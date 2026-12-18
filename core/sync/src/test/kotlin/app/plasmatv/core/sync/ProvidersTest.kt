package app.plasmatv.core.sync

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ProvidersTest {
    @Test fun independentProviderFailureAndCancellation() = runBlocking {
        fun provider(name: String, error: SyncError?) = object : SyncProvider {
            override val id = name
            override suspend fun exchange() = ExchangeResult(name, DeliveryScope.STORAGE, if (error == null) 1 else 0, 0, error)
        }
        val result = exchangeAll(listOf(provider("other-provider", null), provider("google", SyncError.AUTHORIZATION)))
        assertNull(result[0].error); assertEquals(SyncError.AUTHORIZATION, result[1].error)
        val blocked = object : SyncProvider {
            override val id = "blocked"
            override suspend fun exchange(): ExchangeResult { awaitCancellation() }
        }
        val job = launch { exchangeAll(listOf(blocked)) }; yield(); job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }
}

package app.plasmatv.tv.remote

import app.plasmatv.remote.server.*
import java.io.IOException
import java.net.ServerSocket
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class RemoteServerControllerTest {
    private class Store : SessionStore {
        @Volatile var failWrite = false
        @Volatile var failRead = false
        @Volatile var cancelRead = false
        @Volatile var writes = 0
        var saved = emptyList<StoredSession>()
        override suspend fun read(): List<StoredSession> {
            if (cancelRead) throw CancellationException("Store cancelled")
            if (failRead) throw IOException("Store unavailable")
            return saved
        }
        override suspend fun write(sessions: List<StoredSession>) {
            writes++
            if (failWrite) throw IOException("Store unavailable")
            saved = sessions
        }
    }
    private class Harness(initialEnabled: Boolean = true, val store: Store = Store()) {
        val errors = mutableListOf<Throwable>()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> synchronized(errors) { errors.add(e) } })
        val enabled = MutableStateFlow(initialEnabled)
        val addresses = MutableStateFlow(setOf("127.0.0.1"))
        @Volatile var closed = false
        val controller = RemoteServerController(RemoteControllerEnvironment(owner, enabled, { enabled.value = it }, addresses,
            store, AssetSource { null }, true, 0..0, { closed = true }))
        suspend fun status(expected: RemoteServerStatus): RemoteServerState = withTimeout(3000) { controller.state.first { it.status == expected } }
        suspend fun close() { owner.coroutineContext[Job]!!.cancelAndJoin() }
    }

    @Test fun `initial disabled clear failure remains observable and retry clears stale sessions before enabling`() = runBlocking {
        val store = Store().apply {
            failWrite = true
            saved = listOf(StoredSession("old", "non-credential-hash", "Phone", 0, 0))
        }
        val h = Harness(false, store)
        try {
            h.status(RemoteServerStatus.StorageError)
            val writes = store.writes
            delay(50); assertEquals(writes, store.writes) // No automatic retry loop.
            h.controller.setEnabled(true)
            withTimeout(3000) { while (store.writes == writes) delay(1) }
            assertEquals(RemoteServerStatus.StorageError, h.controller.state.value.status)
            assertTrue(h.controller.state.value.addresses.isEmpty())
            store.failWrite = false
            h.controller.retry()
            h.status(RemoteServerStatus.Listening)
            assertTrue(store.saved.isEmpty())
            assertFalse(h.closed)
            assertTrue(h.errors.isEmpty())
        } finally { h.close() }
    }

    @Test fun `initial read failure retries on network change and cancellation releases port`() = runBlocking {
        val h = Harness(store = Store().apply { failRead = true })
        try {
            h.status(RemoteServerStatus.StorageError)
            h.store.failRead = false
            h.addresses.value = setOf("127.0.0.1", "10.0.0.1")
            val port = URI(h.status(RemoteServerStatus.Listening).addresses.first()).port
            h.close()
            assertEquals(RemoteServerStatus.Disabled, h.controller.state.value.status)
            ServerSocket(port).use { assertTrue(it.isBound) }
            assertTrue(h.closed)
            assertTrue(h.errors.isEmpty())
        } finally { h.close() }
    }

    @Test fun `store cancellation is not translated to storage error`() = runBlocking {
        val h = Harness(store = Store().apply { cancelRead = true })
        try {
            withTimeout(3000) { while (!h.closed) delay(1) }
            assertEquals(RemoteServerStatus.Disabled, h.controller.state.value.status)
            assertTrue(h.errors.isEmpty())
        } finally { h.close() }
    }

    @Test fun `store failure during HTTP authentication closes listener and retries explicitly`() = runBlocking {
        val h = Harness()
        try {
            val address = h.status(RemoteServerStatus.Listening).addresses.single()
            val port = URI(address).port
            h.store.failRead = true
            val request = java.net.URI("$address/api/state").toURL().openConnection() as java.net.HttpURLConnection
            request.connectTimeout = 1000; request.readTimeout = 1000
            request.setRequestProperty("Cookie", "${RemoteLimits.COOKIE}=${java.util.UUID.randomUUID()}")
            try { runCatching { request.responseCode } } finally { request.disconnect() }
            h.status(RemoteServerStatus.StorageError)
            ServerSocket(port).use { assertTrue(it.isBound) }
            h.store.failRead = false
            h.controller.retry()
            h.status(RemoteServerStatus.Listening)
            assertTrue(h.errors.isEmpty())
        } finally { h.close() }
    }

    @Test fun `disable store failure reports error closes port and collector survives reenable`() = runBlocking {
        val h = Harness()
        try {
            val listening = h.status(RemoteServerStatus.Listening)
            val port = URI(listening.addresses.single()).port
            h.store.failWrite = true
            h.controller.setEnabled(false)
            h.status(RemoteServerStatus.StorageError)
            ServerSocket(port).use { assertTrue(it.isBound) }
            assertFalse(h.closed)
            h.store.failWrite = false
            h.controller.setEnabled(true)
            h.status(RemoteServerStatus.Listening)
            assertTrue(h.errors.isEmpty())
        } finally { h.close() }
        assertTrue(h.closed)
    }
}

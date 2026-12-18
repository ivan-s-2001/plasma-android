package app.plasmatv.remote.server

import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.lang.reflect.InvocationHandler

class RevocationRaceTest {
    @Test fun `closed socket in revoke snapshot does not interrupt other sockets`() = runBlocking {
        withTimeout(5000) {
            val store = MemoryStore()
            val sessions = Sessions(store)
            val paired = sessions.pair(sessions.openPairing().token, null, "local", "")
            val scope = CoroutineScope(SupervisorJob())
            val server = RemoteServer(FakeBackend(), sessions, AssetSource { null }, { emptySet() }, true, scope)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val closed = Channel<Frame>(Channel.UNLIMITED)
            val socketJob = Job()
            val racing = object : Channel<Frame> by closed {
                override suspend fun send(element: Frame) {
                    entered.complete(Unit)
                    release.await()
                    closed.send(element)
                }
            }
            val healthy = Channel<Frame>(Channel.UNLIMITED)
            val healthyJob = Job()
            val first = socket(racing, socketJob)
            val second = socket(healthy, healthyJob)
            // Install the exact snapshot state: disconnect cleanup has not removed the first socket yet.
            val field = RemoteServer::class.java.getDeclaredField("sockets").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val sockets = field.get(server) as MutableMap<DefaultWebSocketServerSession, StoredSession>
            sockets[first] = paired.session
            sockets[second] = paired.session
            try {
                val revoke = async { server.revoke(paired.session.deviceId) }
                entered.await() // Snapshot taken, send started; now the socket disconnects.
                socketJob.cancelAndJoin()
                closed.cancel(CancellationException("Socket disconnected"))
                release.complete(Unit)
                revoke.await()
                assertTrue((healthy.receive() as Frame.Text).readText().contains("session.revoked"))
                assertTrue(healthy.receive() is Frame.Close)
                assertTrue(healthyJob.isCancelled)
                assertNull(sessions.authenticate(paired.cookie))
                server.revoke(paired.session.deviceId) // Repeated revoke and close are harmless.
                assertTrue(store.saved.isEmpty())
                assertTrue(currentCoroutineContext().isActive)
                // Cancellation of the revoke caller must still propagate, unlike socket-local cancellation.
                sockets.clear()
                val blocked = Channel<Frame>()
                val blockedJob = Job()
                sockets[socket(blocked, blockedJob)] = paired.session
                var completed = false
                val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                    server.revoke(paired.session.deviceId)
                    completed = true
                }
                cancelled.cancelAndJoin()
                assertFalse(completed)
                assertTrue(blockedJob.isCancelled)
                blocked.cancel()
            } finally { scope.cancel(); socketJob.cancel(); healthyJob.cancel(); closed.cancel(); healthy.cancel() }
        }
    }

    private fun socket(outgoing: Channel<Frame>, job: Job): DefaultWebSocketServerSession =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DefaultWebSocketServerSession::class.java)) { proxy, method, args ->
            when (method.name) {
                "send" -> InvocationHandler.invokeDefault(proxy, method, *args!!)
                "flush" -> Unit
                "getOutgoing" -> outgoing
                "getCoroutineContext" -> job
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "TestSocket"
                else -> error("Unexpected socket call: ${method.name}")
            }
        } as DefaultWebSocketServerSession
}

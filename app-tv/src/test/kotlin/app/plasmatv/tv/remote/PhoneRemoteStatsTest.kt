package app.plasmatv.tv.remote

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.*
import app.plasmatv.remote.protocol.*
import app.plasmatv.remote.server.*
import app.plasmatv.tv.playback.SessionStats
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneRemoteStatsTest {
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!

    private class MemoryStore : SessionStore {
        var saved = emptyList<StoredSession>()
        override suspend fun read() = saved
        override suspend fun write(sessions: List<StoredSession>) { saved = sessions }
    }

    private class FakeSession(private val speed: Double = 100_000.0) : TorrentSession {
        override val infoHash: InfoHash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
        val statsCalls = AtomicInteger()
        override suspend fun awaitMetadata(timeout: Duration) = TorrentMetadata(infoHash, "Test", emptyList())
        override suspend fun prepare(fileId: TorrentFileId) = StreamHandle("http://example.test/stream", 1000, null)
        override suspend fun stats(): TorrentStats {
            statsCalls.incrementAndGet()
            return TorrentStats(TorrentState.WORKING, 10, 5, 3, speed, 1024L)
        }
        override suspend fun close() = Unit
    }

    private class EventBackend(val output: MutableSharedFlow<BackendEvent> = MutableSharedFlow(extraBufferCapacity = 64)) : RemoteBackend {
        override val events: Flow<BackendEvent> = output.asSharedFlow()
        override suspend fun snapshot() = BackendSnapshot(
            ProfileSnapshot(null, 0, emptyList()),
            null,
            Connections(ConnectionStatus.notConfigured, ConnectionStatus.notConfigured, ConnectionStatus.notConfigured),
            Revisions(0, 0, 0),
        )
        override suspend fun execute(command: Command, client: ClientInfo) =
            CommandOutcome.Failure(command.id, RemoteError(ErrorCode.UNSUPPORTED, "test"))
        override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null
    }

    private class WsListener : WebSocket.Listener {
        val opened = CompletableFuture<Unit>()
        val closed = CompletableFuture<Int>()
        override fun onOpen(webSocket: WebSocket) { opened.complete(Unit); webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            webSocket.request(1); return null
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            closed.complete(statusCode); return null
        }
    }

    @Test fun `enabled remote server with no connected phones does not subscribe to 2s stats`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val enabled = MutableStateFlow(true)
        val addresses = MutableStateFlow(setOf("127.0.0.1"))
        val store = MemoryStore()
        val backend = EventBackend()
        val controller = RemoteServerController(
            RemoteControllerEnvironment(owner, enabled, { enabled.value = it }, addresses, store, AssetSource { null }, true, 0..0),
        )
        controller.attachBackend(backend)
        try {
            val listening = withTimeout(5_000) { controller.state.first { it.status == RemoteServerStatus.Listening } }
            val baseUrl = listening.addresses.single()
            val port = URI(baseUrl).port

            // TransportState subscribes to backend.events via SharingStarted.Lazily on server start,
            // so output.subscriptionCount is already > 0 even with zero phones connected.
            withTimeout(3_000) { backend.output.subscriptionCount.first { it > 0 } }
            assertTrue("no phones are connected yet", controller.state.value.connectedDeviceIds.isEmpty())

            val subscribed = phoneStatsSubscribed(controller)
            assertFalse("must not subscribe to stats when no phone is connected", subscribed.first())

            val session = FakeSession()
            val stats = SessionStats(owner, session, heartbeatMs = 60_000L)
            stats.start()
            val latestStats = MutableStateFlow<TorrentStats?>(null)
            val bridge = owner.launch {
                collectPhoneStats(subscribed, stats::snapshots, latestStats, intervalMs = 50L)
            }
            try {
                // With 0 phones connected, even after 250 ms (5x the 50 ms phone period) no phone poll runs.
                delay(250)
                assertEquals("no phone poll while zero phones connected", 0, session.statsCalls.get())
                assertNull("latestStats stays null without connected phones", latestStats.value)

                // Pair and open a real WebSocket /api/events client.
                controller.openPairing()
                val pairing = withTimeout(3_000) { controller.state.mapNotNull { it.pairing }.first() }
                val http = HttpClient.newHttpClient()
                val pairReq = HttpRequest.newBuilder(URI("$baseUrl/api/pair"))
                    .POST(HttpRequest.BodyPublishers.ofString("""{"token":"${pairing.token}"}"""))
                    .build()
                val pairRes = http.send(pairReq, HttpResponse.BodyHandlers.ofString())
                assertEquals(200, pairRes.statusCode())
                val cookie = pairRes.headers().firstValue("Set-Cookie").get().substringBefore(';')
                val csrf = Json.parseToJsonElement(pairRes.body()).jsonObject["csrfToken"]!!.jsonPrimitive.content

                val listener = WsListener()
                val ws = http.newWebSocketBuilder()
                    .header("Cookie", cookie)
                    .subprotocols("csrf.$csrf")
                    .buildAsync(URI("ws://127.0.0.1:$port/api/events"), listener)
                    .join()
                listener.opened.join()

                withTimeout(3_000) { controller.state.first { it.connectedDeviceIds.isNotEmpty() } }
                val received = withTimeout(3_000) { latestStats.filterNotNull().first() }
                assertEquals(1024L, received.preloadedBytes)
                assertTrue("connected phone drives stats reads", session.statsCalls.get() >= 1)

                // Disconnect the phone: latestStats must clear and polling must fall back to heartbeat.
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join()
                withTimeout(3_000) { controller.state.first { it.connectedDeviceIds.isEmpty() } }
                withTimeout(3_000) { latestStats.first { it == null } }
                val callsAfterDisconnect = session.statsCalls.get()
                delay(200)
                assertEquals("no phone poll after phone disconnects", callsAfterDisconnect, session.statsCalls.get())
            } finally {
                bridge.cancelAndJoin()
                stats.stop()
            }
        } finally {
            owner.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test fun `without connected phones session stats runs at 10s heartbeat instead of 2s`() = runTest {
        val session = FakeSession()
        val stats = SessionStats(backgroundScope, session, nowMs = { testScheduler.currentTime })
        stats.start()
        val connected = MutableStateFlow(false)
        val latestStats = MutableStateFlow<TorrentStats?>(null)
        val bridge = launch {
            collectPhoneStats(connected, stats::snapshots, latestStats, intervalMs = PHONE_STATS_INTERVAL_MS)
        }
        runCurrent()

        advanceTimeBy(25_000); runCurrent()
        assertEquals("idle heartbeat only (10s, 20s) when no phone is connected", 2, session.statsCalls.get())
        assertNull(latestStats.value)

        // Phone connects: stats polls at 2s and updates latestStats.
        connected.value = true; runCurrent()
        val beforeConnect = session.statsCalls.get()
        advanceTimeBy(6_000); runCurrent()
        assertNotNull(latestStats.value)
        assertTrue("connected phone polls at 2s rate", session.statsCalls.get() - beforeConnect >= 3)

        // Phone disconnects: latestStats clears and poll returns to 10s heartbeat.
        connected.value = false; runCurrent()
        assertNull(latestStats.value)
        val afterDisconnect = session.statsCalls.get()
        advanceTimeBy(25_000); runCurrent()
        assertEquals("returns to 10s heartbeat after disconnect", 2, session.statsCalls.get() - afterDisconnect)

        bridge.cancel()
        stats.stop()
    }
}

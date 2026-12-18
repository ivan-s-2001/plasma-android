package app.plasmatv.remote.server

import app.plasmatv.remote.protocol.*
import java.net.URI
import java.net.http.*
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal class MemoryStore : SessionStore {
    var saved = emptyList<StoredSession>()
    override suspend fun read() = saved
    override suspend fun write(sessions: List<StoredSession>) { saved = sessions }
}
internal class FakeBackend : RemoteBackend {
    val count = AtomicInteger()
    val stream = MutableSharedFlow<BackendEvent>(extraBufferCapacity = 32)
    override val events = stream.asSharedFlow()
    override suspend fun snapshot() = BackendSnapshot(ProfileSnapshot(null, 0, emptyList()), null,
        Connections(ConnectionStatus.notConfigured, ConnectionStatus.notConfigured, ConnectionStatus.notConfigured), Revisions(0, 0, 0))
    override suspend fun execute(command: Command, client: ClientInfo): CommandOutcome {
        count.incrementAndGet(); delay(50)
        return CommandOutcome.Failure(command.id, RemoteError(ErrorCode.UNSUPPORTED, "Unavailable"))
    }
    override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null
}

class SecurityTest {
    @Test fun `LAN checks are literal private IPv4 and debug loopback only`() {
        for (debug in listOf(false, true)) {
            val policy = LanPolicy(debug, { setOf("192.168.0.2") }, { 8095 })
            listOf("10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1").forEach { assertTrue(policy.privateClient(it)) }
            listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "::1", "localhost", "10.0.0.999", "10.0.0.1.evil").forEach { assertFalse(policy.privateClient(it)) }
            assertEquals(debug, policy.privateClient("127.0.0.1"))
            assertTrue(policy.authority("192.168.0.2:8095", "http://192.168.0.2:8095"))
            assertFalse(policy.authority("evil:8095", null))
            assertFalse(policy.authority("192.168.0.2:8095", "http://192.168.0.2:8095.evil"))
            assertFalse(policy.authority("192.168.0.2:8095", "http://192.168.0.2:8095/path"))
            assertFalse(policy.authority("192.168.0.2:8095", "null"))
        }
    }
}

class PairingTest {
    @Test fun `single use expiry rotation and rate limit`() = runBlocking {
        var time = 1000L
        val sessions = Sessions(MemoryStore()) { time }
        val qr = sessions.openPairing()
        assertTrue(qr.token.length >= 22)
        sessions.pair(qr.token, null, "a", "iPhone Safari")
        try { sessions.pair(qr.token, null, "a", ""); fail() } catch (_: Sessions.PairFailure) {}
        val expired = sessions.openPairing(); time += RemoteLimits.PAIR_TTL
        try { sessions.pair(null, expired.code, "b", ""); fail() } catch (_: Sessions.PairFailure) {}
        val initial = sessions.openPairing()
        repeat(8) { i ->
            try { sessions.pair(null, "invalid", "client-$i", ""); fail() } catch (_: Sessions.PairFailure) {}
        }
        assertNotEquals(initial.token, sessions.currentPairing()!!.token)
        repeat(8) { try { sessions.pair(null, "invalid", "rate", "") } catch (_: Sessions.PairFailure) {} }
        try { sessions.pair(null, "invalid", "rate", ""); fail() } catch (e: Sessions.PairFailure) { assertTrue(e.limited) }
    }
}

class SessionTest {
    @Test fun `hash persistence renewal TTL and revoke`() = runBlocking {
        var time = 1000L
        val store = MemoryStore()
        var sessions = Sessions(store) { time }
        val pair = sessions.openPairing()
        val result = sessions.pair(null, pair.code, "192.168.1.1", "iPhone Safari")
        assertEquals("iPhone · Safari", result.session.displayName)
        assertFalse(store.saved.toString().contains(result.cookie))
        assertFalse(store.saved.toString().contains(result.csrfToken))
        sessions = Sessions(store) { time }
        time += RemoteLimits.SESSION_TTL - 1
        assertNotNull(sessions.authenticate(result.cookie))
        time += RemoteLimits.SESSION_TTL - 1
        assertNotNull(sessions.authenticate(result.cookie))
        sessions.revoke(result.session.deviceId)
        assertNull(sessions.authenticate(result.cookie))
        val next = sessions.openPairing(); val renewed = sessions.pair(next.token, null, "a", "")
        time += RemoteLimits.SESSION_TTL
        assertNull(sessions.authenticate(renewed.cookie))
    }
    @Test fun `touch ignores unknown and expired sessions`() = runBlocking {
        var time = 1_000L
        val store = MemoryStore()
        val sessions = Sessions(store) { time }
        val id = sessions.pair(null, sessions.openPairing().code, "a", "iPhone Safari").session.deviceId
        sessions.touch("unknown")
        assertEquals(1_000L, store.saved.single().lastAccessMs)
        time += RemoteLimits.SESSION_TTL
        sessions.touch(id)
        assertEquals(1_000L, store.saved.single().lastAccessMs)
    }
}

class IdempotencyTest {
    @Test fun `parallel retries share execution and cancellation does not duplicate`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var time = 0L
            val dedup = CommandDeduplicator(owner) { time }
            val backend = FakeBackend()
            val client = ClientInfo("a", "phone")
            val command = (ProtocolCodec.decodeCommand("""{"id":"${UUID.randomUUID()}","type":"catalog.search","args":{"query":"movie"}}""") as CommandDecode.Valid).command
            val results = List(10) { async { dedup.execute(command, client, backend) } }.awaitAll()
            assertEquals(1, backend.count.get()); assertTrue(results.all { it == results.first() })
            dedup.execute(command, client.copy(clientId = "b"), backend); assertEquals(2, backend.count.get())
            time += RemoteLimits.DEDUP_TTL
            dedup.execute(command, client, backend); assertEquals(3, backend.count.get())
            val disconnected = command.copy(id = UUID.randomUUID().toString())
            val caller = launch { dedup.execute(disconnected, client, backend) }
            withTimeout(2000) { while (backend.count.get() < 4) delay(1) }
            caller.cancelAndJoin()
            dedup.execute(disconnected, client, backend)
            assertEquals(4, backend.count.get())
        } finally { owner.cancel() }
    }
}

class EventsTest {
    /** Emits [event] until the transport publishes it, so a collector that has not subscribed yet
      *  under load cannot drop the probe. Returns the sequence the publication advanced to. */
    private suspend fun publishProbe(backend: FakeBackend, transport: TransportState, event: BackendEvent, windowMs: Long = 2000): Long {
        var published = -1L
        withTimeout(60_000) {
            while (published < 0) {
                val before = transport.snapshot().sequence
                backend.stream.emit(event)
                if (withTimeoutOrNull(windowMs) { while (transport.snapshot().sequence <= before) delay(10) } != null)
                    published = transport.snapshot().sequence
            }
        }
        return published
    }

    @Test fun `snapshot cursor epoch slow subscriber and position coalescing`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val backend = FakeBackend(); val transport = TransportState(backend, owner)
            val closed = CompletableDeferred<Unit>()
            transport.subscribe { closed.complete(Unit) }
            backend.stream.subscriptionCount.first { it > 0 }
            // Readiness signal instead of a fixed delay: the probe is republished until the
            // collector publishes it, so no event of the burst can be lost to a late subscriber.
            val base = publishProbe(backend, transport, BackendEvent("library.changed", LibraryChangedEvent(-1)))
            repeat(34) { backend.stream.emit(BackendEvent("library.changed", LibraryChangedEvent(it.toLong()))) }
            withTimeout(15_000) { while (transport.snapshot().sequence < base + 34) delay(10) }
            withTimeout(15_000) { closed.await() } // The bounded queue overflowed: the slow peer is dropped.
            val snapshot = transport.snapshot(); assertEquals(base + 34, snapshot.sequence)
            assertNotEquals(snapshot.epoch, TransportState(backend, owner).epoch)
            // Position coalescing: a probe proves the position collector is live, then the burst
            // collapses into the next sample. The probe itself is the sample that precedes it.
            val posBase = publishProbe(backend, transport, BackendEvent("playback.position", PlaybackPositionEvent("probe", -1, 0)), windowMs = 3000)
            val channel = transport.subscribe {}
            repeat(10) { backend.stream.emit(BackendEvent("playback.position", PlaybackPositionEvent("play", it.toLong(), 1000))) }
            val event = withTimeout(15_000) { ProtocolCodec.decodeEvent(Json.parseToJsonElement(channel.receive()).jsonObject) } as RemoteEvent
            assertEquals(posBase + 1, event.sequence); assertEquals("playback.position", event.type)
            transport.stop()
        } finally { owner.cancel() }
    }
}

class HttpTransportTest {
    private companion object { const val PORT_ATTEMPTS = 20 }
    @Test fun `storage failure during disable still closes the port`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val broken = object : SessionStore {
            override suspend fun read() = emptyList<StoredSession>()
            override suspend fun write(sessions: List<StoredSession>) { throw java.io.IOException("Unavailable store") }
        }
        val server = RemoteServer(FakeBackend(), Sessions(broken), AssetSource { null }, { setOf("127.0.0.1") }, true, owner)
        try {
            val port = server.start(0..0)
            try { server.stop(clearSessions = true); fail() } catch (_: java.io.IOException) {}
            java.net.ServerSocket(port).use { assertTrue(it.isBound) }
        } finally { server.stop(); owner.cancel() }
    }
    @Test fun `occupied port falls back and shutdown releases listener`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // This test occupies the blocked port itself and takes the fallback port from the OS,
            // verifying it is free by binding it here before the server binds it. An external process
            // may still take the fallback in between, so a taken pair is retried with a fresh port.
            // REV-FLAKY-SYNC-P3 P2-2: only the pair selection and server.start are retried — a
            // BindException after stop() is a product race in the shutdown, not a taken port, and must
            // fail the test at once instead of hiding behind 20 retries.
            var last: Exception? = null
            var server: RemoteServer? = null
            var actual = -1
            var attempt = 0
            while (server == null && attempt < PORT_ATTEMPTS) {
                attempt++
                val blocker = java.net.ServerSocket(0)
                val occupied = blocker.localPort
                val candidate = RemoteServer(FakeBackend(), Sessions(MemoryStore()), AssetSource { null }, { setOf("127.0.0.1") }, true, owner)
                var stopped = false
                try {
                    val fallback = java.net.ServerSocket(occupied + 1) // BindException when taken externally.
                    fallback.close()
                    actual = candidate.start(occupied..(occupied + 1))
                    assertEquals(occupied + 1, actual)
                    stopped = true
                    server = candidate
                } catch (e: java.net.BindException) {
                    last = e // Fallback taken externally; retry with a fresh pair.
                } catch (e: IllegalStateException) {
                    last = e // Fallback taken between the probe and the server bind; retry.
                } finally {
                    blocker.close()
                    if (!stopped) candidate.stop() // Release any partial bind on the failure paths.
                }
            }
            val started = requireNotNull(server) { "No free port pair after $PORT_ATTEMPTS attempts: $last" }
            started.stop() // Shutdown must release the listener before the port is reused.
            java.net.ServerSocket(actual).use { assertTrue(it.isBound) }
        } finally { owner.cancel() }
    }
    private class Listener : WebSocket.Listener {
        val messages = LinkedBlockingQueue<String>()
        val closed = CompletableFuture<Int>()
        override fun onOpen(webSocket: WebSocket) { webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            messages.add(data.toString()); webSocket.request(1); return null
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? { closed.complete(statusCode); return null }
    }
    @Test fun `connected devices follow open sockets and disconnect renews last access`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var time = 1_000L
        val store = MemoryStore()
        val sessions = Sessions(store) { time }
        val server = RemoteServer(FakeBackend(), sessions, AssetSource { null }, { setOf("127.0.0.1") }, true, owner)
        try {
            val port = server.start(0..0)
            val client = HttpClient.newHttpClient()
            suspend fun connect(agent: String): Pair<String, () -> WebSocket> {
                val paired = sessions.pair(null, sessions.openPairing().code, "127.0.0.1", agent)
                val cookie = "${RemoteLimits.COOKIE}=${paired.cookie}"
                return paired.session.deviceId to {
                    client.newWebSocketBuilder().header("Cookie", cookie).subprotocols("csrf.${paired.csrfToken}")
                        .buildAsync(URI("ws://127.0.0.1:$port/api/events"), Listener()).join()
                }
            }
            suspend fun connected(vararg ids: String) =
                withTimeout(3000) { server.connectedDeviceIds.first { it == ids.toSet() } }
            fun lastAccess(id: String) = store.saved.single { it.deviceId == id }.lastAccessMs
            val (first, openFirst) = connect("iPhone Safari")
            val (second, openSecond) = connect("Android Chrome")
            assertTrue(server.connectedDeviceIds.value.isEmpty()) // Pairing alone opens no socket.
            val tab = openFirst(); val otherTab = openFirst(); openSecond()
            connected(first, second)
            time = 50_000L
            tab.sendClose(WebSocket.NORMAL_CLOSURE, "done").join()
            withTimeout(3000) { while (lastAccess(first) != 50_000L) delay(5) }
            connected(first, second) // The second tab keeps the device connected.
            time = 90_000L
            otherTab.sendClose(WebSocket.NORMAL_CLOSURE, "done").join()
            connected(second)
            assertEquals(90_000L, lastAccess(first))
            server.revoke(second)
            connected()
            assertEquals(listOf(first), store.saved.map { it.deviceId }) // Disconnect never restores a revoked session.
        } finally { server.stop(); owner.cancel() }
    }
    @Test fun `real CIO authorization headers body limits WS events and revoke`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val backend = FakeBackend(); val sessions = Sessions(MemoryStore())
        val server = RemoteServer(backend, sessions, AssetSource { if (it == "index.html") "pair".toByteArray() else null }, { setOf("127.0.0.1") }, true, owner)
        try {
            val port = server.start(0..0); val base = "http://127.0.0.1:$port"
            val client = HttpClient.newHttpClient()
            fun request(path: String, body: String? = null, cookie: String? = null, csrf: String? = null, origin: String? = null): HttpResponse<String> {
                val b = HttpRequest.newBuilder(URI("$base$path"))
                if (body != null) b.POST(HttpRequest.BodyPublishers.ofString(body))
                cookie?.let { b.header("Cookie", it) }; csrf?.let { b.header("X-CSRF-Token", it) }; origin?.let { b.header("Origin", it) }
                return client.send(b.build(), HttpResponse.BodyHandlers.ofString())
            }
            assertEquals(200, request("/").statusCode())
            assertEquals(200, request("/search").statusCode())
            val unauthorized = request("/api/state"); assertEquals(401, unauthorized.statusCode())
            assertTrue(unauthorized.body().contains("\"id\":null"))
            assertEquals(403, request("/api/state", origin = "http://evil").statusCode())
            java.net.Socket("127.0.0.1", port).use { raw ->
                raw.getOutputStream().write("GET /api/state HTTP/1.1\r\nHost: evil.invalid:$port\r\nConnection: close\r\n\r\n".toByteArray())
                assertTrue(raw.getInputStream().bufferedReader().readLine().contains("403"))
            }
            assertEquals(413, request("/api/pair", "x".repeat(RemoteLimits.BODY_BYTES + 1)).statusCode())
            val chunked = HttpRequest.newBuilder(URI("$base/api/pair")).POST(HttpRequest.BodyPublishers.ofInputStream {
                java.io.ByteArrayInputStream(ByteArray(RemoteLimits.BODY_BYTES + 1) { 32 })
            }).build()
            assertEquals(413, client.send(chunked, HttpResponse.BodyHandlers.ofString()).statusCode())
            assertEquals(401, request("/api/pair", "{}" + " ".repeat(RemoteLimits.BODY_BYTES - 2)).statusCode())
            val pair = sessions.openPairing()
            fun pairFixture(name: String) = Json.parseToJsonElement(java.io.File(System.getProperty("remote.fixtures"), "pair/$name").readText()).jsonObject
            val tokenBody = JsonObject(pairFixture("token.request.json") + ("token" to JsonPrimitive(pair.token)))
            val paired = request("/api/pair", tokenBody.toString())
            assertEquals(200, paired.statusCode())
            val pairedBody = Json.parseToJsonElement(paired.body()).jsonObject
            assertEquals(pairFixture("success.response.json").keys, pairedBody.keys)
            val cookieHeader = paired.headers().firstValue("Set-Cookie").get()
            assertTrue(cookieHeader.contains("HttpOnly")); assertTrue(cookieHeader.contains("SameSite=Strict")); assertTrue(cookieHeader.contains("Max-Age=2592000"))
            val cookie = cookieHeader.substringBefore(';')
            val nextPairing = sessions.openPairing()
            val repeatBody = JsonObject(tokenBody + ("token" to JsonPrimitive(nextPairing.token)))
            repeat(2) {
                val repeated = request("/api/pair", repeatBody.toString(), cookie)
                assertEquals(200, repeated.statusCode())
                assertEquals(pairedBody, Json.parseToJsonElement(repeated.body()).jsonObject)
                assertEquals(cookie, repeated.headers().firstValue("Set-Cookie").get().substringBefore(';'))
                assertEquals(1, sessions.devices().size)
                assertEquals(nextPairing.token, sessions.currentPairing()?.token)
            }
            val state = request("/api/state", cookie = cookie); assertEquals(200, state.statusCode())
            assertEquals("no-store", state.headers().firstValue("Cache-Control").get())
            val csrf = state.headers().firstValue("X-CSRF-Token").get()
            assertEquals(pairedBody.getValue("csrfToken").jsonPrimitive.content, csrf)
            assertEquals(403, request("/api/commands", "{}", cookie).statusCode())
            assertEquals(404, request("/api/missing", "{}", cookie, csrf).statusCode())
            assertEquals(404, request("/api/operations/missing", cookie = cookie).statusCode())
            val id = UUID.randomUUID().toString().uppercase()
            val body = """{"id":"$id","type":"catalog.search","args":{"query":"movie"}}"""
            val first = request("/api/commands", body, cookie, csrf)
            assertEquals(200, first.statusCode()); assertTrue(first.body().contains(id.lowercase()))
            assertEquals(first.body(), request("/api/commands", body, cookie, csrf).body()); assertEquals(1, backend.count.get())
            try {
                client.newWebSocketBuilder().header("Cookie", cookie).buildAsync(URI(base.replace("http:", "ws:") + "/api/events"), Listener()).join(); fail()
            } catch (_: java.util.concurrent.CompletionException) {}
            val listener = Listener()
            val socket = client.newWebSocketBuilder().header("Cookie", cookie).subprotocols("csrf.$csrf")
                .buildAsync(URI(base.replace("http:", "ws:") + "/api/events"), listener).join()
            assertEquals("csrf.$csrf", socket.subprotocol)
            val extraSockets = List(7) { client.newWebSocketBuilder().header("Cookie", cookie).subprotocols("csrf.$csrf")
                .buildAsync(URI(base.replace("http:", "ws:") + "/api/events"), Listener()).join() }
            try {
                client.newWebSocketBuilder().header("Cookie", cookie).subprotocols("csrf.$csrf")
                    .buildAsync(URI(base.replace("http:", "ws:") + "/api/events"), Listener()).join(); fail()
            } catch (e: java.util.concurrent.CompletionException) {
                assertEquals(429, (e.cause as WebSocketHandshakeException).response.statusCode())
            }
            extraSockets.forEach { it.sendClose(1000, "done").join() }
            delay(100)
            val forbiddenListener = Listener()
            val forbiddenSocket = client.newWebSocketBuilder().header("Cookie", cookie).subprotocols("csrf.$csrf")
                .buildAsync(URI(base.replace("http:", "ws:") + "/api/events"), forbiddenListener).join()
            forbiddenSocket.sendText("{}", true).join()
            assertEquals(1008, forbiddenListener.closed.get(3, TimeUnit.SECONDS).toInt())
            delay(50); backend.stream.emit(BackendEvent("library.changed", LibraryChangedEvent(1)))
            val event = listener.messages.poll(3, TimeUnit.SECONDS); assertNotNull(event); assertTrue(event.contains("sequence"))
            val firstDevice = sessions.devices().single().deviceId
            val secondPair = sessions.openPairing()
            val codeBody = JsonObject(pairFixture("code.request.json") + ("code" to JsonPrimitive(secondPair.code)))
            val secondCookie = request("/api/pair", codeBody.toString())
                .headers().firstValue("Set-Cookie").get().substringBefore(';')
            val before = Json.parseToJsonElement(request("/api/state", cookie = secondCookie).body()).jsonObject["sequence"]
            server.revoke(firstDevice)
            val revoked = listener.messages.poll(3, TimeUnit.SECONDS); assertNotNull(revoked); assertFalse(revoked.contains("sequence")); assertTrue(revoked.contains("session.revoked"))
            assertEquals(1008, listener.closed.get(3, TimeUnit.SECONDS).toInt())
            assertEquals(401, request("/api/state", cookie = cookie).statusCode())
            val unaffected = request("/api/state", cookie = secondCookie)
            assertEquals(200, unaffected.statusCode())
            assertEquals(before, Json.parseToJsonElement(unaffected.body()).jsonObject["sequence"])
            repeat(8) { request("/api/pair", pairFixture("code.request.json").toString()) }
            val limited = request("/api/pair", pairFixture("code.request.json").toString())
            assertEquals(429, limited.statusCode())
            assertEquals(pairFixture("rate-limited.response.json"), Json.parseToJsonElement(limited.body()))
        } finally { server.stop(); owner.cancel() }
    }
}

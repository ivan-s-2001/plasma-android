package app.plasmatv.remote.server

import app.plasmatv.remote.protocol.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.util.AttributeKey
import io.ktor.utils.io.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.time.Duration.Companion.seconds

fun interface AssetSource { suspend fun read(path: String): ByteArray? }

/** Owns CIO and all client jobs; callers invoke start/stop off the main thread. No request logging. */
class RemoteServer(
    private val backend: RemoteBackend,
    val sessions: Sessions,
    private val assets: AssetSource,
    private val addresses: () -> Set<String>,
    private val debug: Boolean,
    parentScope: CoroutineScope,
    private val tmdbProxyUrl: suspend () -> String = { "" },
    private val onConnected: suspend (StoredSession) -> Unit = {},
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job + Dispatchers.IO)
    private val transport = TransportState(backend, scope)
    private val commands = CommandDeduplicator(scope)
    private val socketsLock = Mutex()
    private val sockets = mutableMapOf<DefaultWebSocketServerSession, StoredSession>()
    private val mutableConnected = MutableStateFlow<Set<String>>(emptySet())
    /** Devices with at least one open event socket right now. Local to the TV: not part of the phone protocol. */
    val connectedDeviceIds: StateFlow<Set<String>> = mutableConnected.asStateFlow()
    private val upgrading = mutableSetOf<String>()
    private val socketLease = AttributeKey<String>("remote.socket.lease")
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    var port: Int = 0
        private set
    private val policy = LanPolicy(debug, addresses) { port }
    private val authenticated = AttributeKey<StoredSession>("remote.session")

    suspend fun start(ports: IntRange = 8095..8099): Int {
        check(server == null)
        var last: Exception? = null
        for (candidate in ports) {
            port = candidate
            val engine = embeddedServer(CIO, host = "0.0.0.0", port = candidate) { configure() }
            try { engine.start(wait = false); port = engine.engine.resolvedConnectors().single().port; server = engine; return port }
            catch (e: CancellationException) { engine.stop(0, 1000); throw e }
            catch (e: Exception) { engine.stop(0, 1000); last = e }
        }
        throw IllegalStateException("Remote port unavailable", last)
    }

    suspend fun revoke(deviceId: String) {
        sessions.revoke(deviceId)
        val targets = socketsLock.withLock { sockets.filterValues { it.deviceId == deviceId }.keys.toList() }
        for (socket in targets) closeRevoked(socket)
    }

    private suspend fun closeRevoked(socket: DefaultWebSocketServerSession) {
        try {
            withTimeoutOrNull(1000) {
                socket.send(ProtocolCodec.encodeEvent(SessionRevokedMessage(SessionRevokedEvent("revoked"))).toString())
                socket.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Session revoked"))
            }
        } catch (_: CancellationException) {
            // A disconnected socket can cancel its send while the revoke caller is still active.
            currentCoroutineContext().ensureActive()
        }
        catch (_: Exception) { /* Already disconnected; the persisted credential is still revoked. */ }
        finally { socket.cancel() }
    }

    suspend fun stop(clearSessions: Boolean = false) {
        withContext(NonCancellable) {
            try {
                if (clearSessions) {
                    sessions.clear()
                    socketsLock.withLock { sockets.keys.toList() }.forEach { closeRevoked(it) }
                }
            } finally {
                try { transport.stop() }
                finally {
                    try { server?.stop(0, 1000) }
                    finally { server = null; job.cancelAndJoin() }
                }
            }
        }
    }

    private fun Application.configure() {
        install(WebSockets) { maxFrameSize = RemoteLimits.BODY_BYTES.toLong(); pingPeriod = 30.seconds; timeout = 15.seconds }
        intercept(ApplicationCallPipeline.Call) {
            val path = call.request.path()
            call.response.header("Content-Security-Policy", remoteContentSecurityPolicy(tmdbProxyUrl()))
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header("Referrer-Policy", "no-referrer")
            if (path.startsWith("/api/")) call.response.header("Cache-Control", "no-store")
            val denied = when {
                !policy.privateClient(call.request.local.remoteAddress) -> ErrorCode.FORBIDDEN_ORIGIN
                !policy.authority(call.request.header("Host"), call.request.header("Origin")) -> ErrorCode.FORBIDDEN_ORIGIN
                (call.request.header("Content-Length")?.toLongOrNull() ?: 0) > RemoteLimits.BODY_BYTES -> ErrorCode.PAYLOAD_TOO_LARGE
                else -> null
            }
            if (denied != null) { call.error(denied); finish(); return@intercept }
            if (path.startsWith("/api/") && path != "/api/pair") {
                val cookie = call.request.cookies[RemoteLimits.COOKIE]
                val session = sessions.authenticate(cookie)
                if (session == null) { call.error(ErrorCode.UNAUTHORIZED); finish(); return@intercept }
                call.attributes.put(authenticated, session)
                call.response.headers.append(HttpHeaders.SetCookie, cookieHeader(cookie!!))
                val isSocket = path == "/api/events"
                val expected = csrf(cookie)
                val offered = if (isSocket) call.request.header("Sec-WebSocket-Protocol")?.split(',')?.map(String::trim)
                    ?.firstOrNull { same(it, "csrf.$expected") }
                    else call.request.header("X-CSRF-Token")
                if ((isSocket || call.request.httpMethod != HttpMethod.Get) &&
                    (offered == null || !same(offered, if (isSocket) "csrf.$expected" else expected))) {
                    call.error(ErrorCode.CSRF); finish(); return@intercept
                }
                if (isSocket) {
                    val lease = java.util.UUID.randomUUID().toString()
                    val reserved = socketsLock.withLock {
                        if (sockets.size + upgrading.size >= RemoteLimits.SOCKETS) false
                        else { upgrading.add(lease); true }
                    }
                    if (!reserved) {
                        call.error(ErrorCode.RATE_LIMITED); finish(); return@intercept
                    }
                    // An authenticated peer that never completes upgrade cannot hold a slot indefinitely.
                    call.attributes.put(socketLease, lease)
                    scope.launch { delay(10_000); socketsLock.withLock { upgrading.remove(lease) } }
                    call.response.header("Sec-WebSocket-Protocol", offered!!)
                }
            }
            try { proceed() }
            catch (e: CancellationException) { throw e }
            catch (_: BodyTooLarge) { call.error(ErrorCode.PAYLOAD_TOO_LARGE) }
            catch (_: IllegalArgumentException) { call.error(ErrorCode.BAD_REQUEST) }
            catch (_: Exception) { call.error(ErrorCode.INTERNAL) }
        }
        routing {
            post("/api/pair") {
                val body = ProtocolCodec.json.parseToJsonElement(call.limitedBody()).jsonObject
                fun field(name: String) = body[name]?.jsonPrimitive?.also { require(it.isString) }?.content
                try {
                    val result = sessions.pair(field("token"), field("code"), call.request.local.remoteAddress,
                        call.request.header("User-Agent").orEmpty(), call.request.cookies[RemoteLimits.COOKIE])
                    call.response.headers.append(HttpHeaders.SetCookie, cookieHeader(result.cookie))
                    onConnected(result.session)
                    call.respondText(buildJsonObject { put("csrfToken", result.csrfToken); put("deviceId", result.session.deviceId) }.toString(), ContentType.Application.Json)
                } catch (e: Sessions.PairFailure) { call.error(if (e.limited) ErrorCode.RATE_LIMITED else ErrorCode.UNAUTHORIZED) }
            }
            get("/api/state") {
                val cookie = call.request.cookies[RemoteLimits.COOKIE]!!
                call.response.header("X-CSRF-Token", csrf(cookie))
                call.respondText(ProtocolCodec.json.encodeToString(transport.snapshot()), ContentType.Application.Json)
            }
            post("/api/commands") {
                when (val decoded = ProtocolCodec.decodeCommand(call.limitedBody())) {
                    is CommandDecode.Rejected -> call.respondText(ProtocolCodec.encodeOutcome("", CommandOutcome.Failure(decoded.id, decoded.error)).toString(), ContentType.Application.Json, HttpStatusCode.BadRequest)
                    is CommandDecode.Valid -> {
                        val s = call.attributes[authenticated]
                        val result = commands.execute(decoded.command, ClientInfo(s.deviceId, s.displayName), backend)
                        call.respondText(ProtocolCodec.encodeOutcome(decoded.command.type, result).toString(), ContentType.Application.Json)
                    }
                }
            }
            get("/api/operations/{id}") {
                val s = call.attributes[authenticated]
                val operation = backend.operation(call.parameters["id"]!!, ClientInfo(s.deviceId, s.displayName))
                if (operation == null) call.error(ErrorCode.NOT_FOUND)
                else call.respondText(ProtocolCodec.json.encodeToString(operation), ContentType.Application.Json)
            }
            webSocket("/api/events") {
                val session = call.attributes[authenticated]
                val admitted = socketsLock.withLock {
                    val reserved = upgrading.remove(call.attributes[socketLease])
                    if (!reserved || sockets.size >= RemoteLimits.SOCKETS) false
                    else { sockets[this] = session; publishConnected(); true }
                }
                if (!admitted) { close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Socket limit")); return@webSocket }
                var channel: Channel<String>? = null
                try {
                    if (sessions.authenticate(call.request.cookies[RemoteLimits.COOKIE]) == null) { closeRevoked(this); return@webSocket }
                    channel = transport.subscribe { cancel() }
                    coroutineScope {
                        val output = launch { for (event in channel) send(event) }
                        val expiry = launch {
                            while (isActive) {
                                delay(60_000)
                                if (sessions.authenticate(call.request.cookies[RemoteLimits.COOKIE]) == null) { closeRevoked(this@webSocket); break }
                            }
                        }
                        try {
                            for (frame in incoming) if (frame is Frame.Text || frame is Frame.Binary) {
                                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Events only")); break
                            }
                        } finally { output.cancel(); expiry.cancel() }
                    }
                } finally { withContext(NonCancellable) {
                    channel?.let { transport.unsubscribe(it) }
                    // Publish socket ownership immediately; stats polling must stop even if the
                    // access-time write is blocked on the session store.
                    socketsLock.withLock { sockets.remove(this@webSocket); publishConnected() }
                    try { sessions.touch(session.deviceId) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* The store reports its own failure; the socket is released anyway. */ }
                } }
            }
            get("/{path...}") {
                val path = call.request.path().removePrefix("/")
                if (path.startsWith("api/") || path.split('/').any { it == ".." } || '\\' in path || '\u0000' in path) {
                    call.error(ErrorCode.NOT_FOUND); return@get
                }
                val file = path.ifEmpty { "index.html" }
                val bytes = assets.read(file) ?: if ('.' !in file) assets.read("index.html") else null
                if (bytes == null) { call.error(ErrorCode.NOT_FOUND); return@get }
                val type = when (file.substringAfterLast('.', "html")) {
                    "js" -> "text/javascript"; "css" -> "text/css"; "svg" -> "image/svg+xml"
                    "png" -> "image/png"; "woff2" -> "font/woff2"; "ttf" -> "font/ttf"; "html" -> "text/html"
                    else -> "application/octet-stream"
                }
                call.respondBytes(bytes, ContentType.parse(type))
            }
            route("/{path...}") { handle { call.error(ErrorCode.NOT_FOUND) } }
        }
    }

    /** Call only while holding [socketsLock]. */
    private fun publishConnected() { mutableConnected.value = sockets.values.mapTo(HashSet()) { it.deviceId } }

    private class BodyTooLarge : Exception()
    private suspend fun ApplicationCall.limitedBody(): String {
        val channel = receiveChannel()
        val bytes = ByteArray(RemoteLimits.BODY_BYTES + 1)
        var size = 0
        while (size < bytes.size) {
            val n = channel.readAvailable(bytes, size, bytes.size - size)
            if (n == -1) break
            size += n
        }
        if (size > RemoteLimits.BODY_BYTES) throw BodyTooLarge()
        return bytes.decodeToString(0, size, throwOnInvalidSequence = true)
    }
    private fun cookieHeader(value: String) = "${RemoteLimits.COOKIE}=$value; HttpOnly; SameSite=Strict; Path=/; Max-Age=${RemoteLimits.SESSION_TTL / 1000}"
    private suspend fun ApplicationCall.error(code: ErrorCode) {
        val status = when (code) {
            ErrorCode.UNAUTHORIZED -> HttpStatusCode.Unauthorized
            ErrorCode.FORBIDDEN_ORIGIN, ErrorCode.CSRF -> HttpStatusCode.Forbidden
            ErrorCode.PAYLOAD_TOO_LARGE -> HttpStatusCode.PayloadTooLarge
            ErrorCode.RATE_LIMITED -> HttpStatusCode.TooManyRequests
            ErrorCode.NOT_FOUND -> HttpStatusCode.NotFound
            ErrorCode.INTERNAL -> HttpStatusCode.InternalServerError
            else -> HttpStatusCode.BadRequest
        }
        respondText(ProtocolCodec.encodeOutcome("", CommandOutcome.Failure(null, RemoteError(code, code.name))).toString(), ContentType.Application.Json, status)
    }
}

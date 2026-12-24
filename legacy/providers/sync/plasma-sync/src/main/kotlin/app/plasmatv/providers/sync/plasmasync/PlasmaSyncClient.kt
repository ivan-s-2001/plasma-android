package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.network.execute
import app.plasmatv.core.network.BodyTooLargeException
import app.plasmatv.core.sync.*
import inet.ipaddr.AddressStringParameters
import inet.ipaddr.IPAddressString
import inet.ipaddr.IPAddressStringParameters
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** The server rejected the request with HTTP 429. A missing or invalid Retry-After is null. */
class PlasmaSyncRateLimitFailure(val retryAfterSeconds: Long?) : SyncFailure(SyncError.QUOTA)

/** API v1. No redirects, unbounded reads or inherited logging interceptors carrying credentials.
 * HTTP literals are checked before the call; DNS results are checked on every resolution for a connection.
 * With [expectedServerId] the token travels only over a connection on which `/v1/info` has named that server
 * and a supported protocol:
 * the address may be taken over by another one while this client lives. A different `serverId` calls
 * [unauthorized] and ends the use of the token by this client. A server that closes the connection after
 * every answer cannot be identified and is reported as offline.
 * Cancelling any operation closes the HTTP call, including a pending long poll. */
class PlasmaSyncClient(client: OkHttpClient, address: String,
    private val token: suspend () -> String? = { null },
    private val unauthorized: suspend () -> Unit = {},
    private val expectedServerId: String? = null,
) {
    val url = cleanAddress(address)
    /** Connections that named [expectedServerId] themselves. */
    private val identified: MutableSet<Connection> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    /** Another server answered this address. */
    @Volatile private var replaced = false
    private val http = client.newBuilder().apply {
        interceptors().clear(); networkInterceptors().clear()
        followRedirects(false); followSslRedirects(false)
        proxy(Proxy.NO_PROXY)
        connectionPool(ConnectionPool())
        // A cached `/v1/info` would name a server that no connection has asked.
        cache(null)
        // Runs for every attempt, OkHttp's own retries included, once the connection is chosen and before
        // anything is written to it.
        addNetworkInterceptor { chain ->
            val request = chain.request()
            val connection = chain.connection()
            request.tag(Carrier::class.java)?.connection = connection
            if (expectedServerId != null && request.header("Authorization") != null &&
                (connection == null || connection !in identified)) throw UnidentifiedConnection()
            chain.proceed(request)
        }
        dns { host -> client.dns.lookup(host).also { addresses ->
            if (url.scheme == "http" && (addresses.isEmpty() || addresses.any { !privateAddress(it) }))
                throw NonPrivateDnsAnswer()
        } }
    }.build()
    @Volatile var retryAfterSeconds: Long = 0; private set
    private var limits: JsonObject? = null
    internal val maxSnapshotBlocks get() = (limit("maxBlocksPerSnapshot") ?: MAX_SNAPSHOT_BLOCKS.toLong())
        .coerceAtMost(MAX_SNAPSHOT_BLOCKS.toLong()).toInt()
    internal val pollTimeout get() = (limit("maxLongPollSeconds") ?: 25).coerceIn(1, 25)

    private fun limit(key: String): Long? = limits?.get(key)?.let { it.nonNegativeLong() }

    suspend fun json(path: String, method: String = "GET", body: JsonElement? = null,
        authenticated: Boolean = true, retryRateLimit: Boolean = true): JsonElement = withContext(Dispatchers.IO) {
        decode(request(path, method, body?.toString()?.toByteArray(),
            authenticated = authenticated, retryRateLimit = retryRateLimit))
    }

    suspend fun request(path: String, method: String = "GET", bytes: ByteArray? = null,
        authenticated: Boolean = true, binary: Boolean = false, retryRateLimit: Boolean = true): ByteArray {
        if (!authenticated) return send(path, method, bytes, false, binary, retryRateLimit)
        // A kept connection passes at once; otherwise identify a connection and send again.
        repeat(IDENTITY_ATTEMPTS) {
            if (replaced) throw SyncFailure(SyncError.AUTHORIZATION)
            if (limits == null) identify()
            try {
                return send(path, method, bytes, true, binary, retryRateLimit)
            } catch (_: UnidentifiedConnection) {
                identify()
            }
        }
        throw SyncFailure(SyncError.OFFLINE)
    }

    private suspend fun identify() {
        val carrier = Carrier()
        val info = withContext(Dispatchers.IO) { decode(send("info", "GET", null, false, false, true, carrier)) }
        if (expectedServerId != null && info.text("serverId") != expectedServerId) {
            replaced = true
            identified.clear()
            unauthorized()
            throw SyncFailure(SyncError.AUTHORIZATION)
        }
        if (!info.supportsProtocolV1())
            throw SyncFailure(SyncError.UPDATE_REQUIRED)
        limits = info.record()["limits"]?.record() ?: JsonObject(emptyMap())
        // Last: a connection rejected above must not carry the token on the next attempt.
        if (expectedServerId != null) carrier.connection?.let(identified::add)
    }

    private suspend fun send(path: String, method: String, bytes: ByteArray?, authenticated: Boolean, binary: Boolean,
        retryRateLimit: Boolean, carrier: Carrier? = null): ByteArray {
        val baseUrl = httpConnectionUrl(url)
        if (bytes != null) {
            val key = when { binary -> "maxBlockBytes"; method == "PUT" -> "maxPacketBytes"; else -> "maxJSONBodyBytes" }
            val maximum = limit(key) ?: when (key) {
                "maxBlockBytes" -> 256L * 1024; "maxPacketBytes" -> MAX_PACKET_BYTES.toLong(); else -> 16L * 1024
            }
            if (bytes.size > maximum) throw SyncFailure(SyncError.INVALID_DATA)
        }
        if (retryAfterSeconds > 0) delay(retryAfterSeconds.coerceAtMost(Long.MAX_VALUE / 1000) * 1000)
        val target = baseUrl.newBuilder().encodedPath(baseUrl.encodedPath.trimEnd('/') + "/v1/" + path.substringBefore('?'))
            .encodedQuery(path.substringAfter('?', "").ifEmpty { null }).build()
        val builder = Request.Builder().url(target).header("Plasma-Sync-Protocol", "1")
        carrier?.let { builder.tag(Carrier::class.java, it) }
        if (authenticated) builder.header("Authorization", "Bearer ${token() ?: throw SyncFailure(SyncError.AUTHORIZATION)}")
        val body = bytes?.toRequestBody((if (binary) "application/octet-stream" else "application/json").toMediaType())
        if (bytes != null) builder.header("Content-Digest", "sha-256=:${Base64.getEncoder().encodeToString(sha(bytes))}:")
        builder.method(method, body)
        try {
            val result = http.execute(builder.build(), Dispatchers.IO) { response ->
                val retryAfter = response.header("Retry-After")?.let { value ->
                    value.toLongOrNull()?.coerceAtLeast(0) ?: runCatching {
                        (java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toEpochSecond() - java.time.Instant.now().epochSecond).coerceAtLeast(0)
                    }.getOrNull()
                }
                retryAfterSeconds = retryAfter ?: 0
                if (response.code == 429) throw PlasmaSyncRateLimitFailure(retryAfter)
                val source = response.body.source()
                val max = 6L * 1024 * 1024
                if (response.body.contentLength() > max || source.request(max + 1)) throw SyncFailure(SyncError.INVALID_DATA)
                val data = source.buffer.readByteArray()
                if (!response.isSuccessful) {
                    val code = (runCatching { decode(data) }.getOrNull() as? JsonObject)
                        ?.get("code")?.let { (it as? JsonPrimitive)?.contentOrNull }
                    throw SyncFailure(error(response.code, code))
                }
                response.header("Content-Digest")?.let { digest ->
                    if (digest != "sha-256=:${Base64.getEncoder().encodeToString(sha(data))}:") throw SyncFailure(SyncError.INVALID_DATA)
                }
                data
            }
            return result
        } catch (e: SyncFailure) {
            if (e.reason == SyncError.QUOTA && retryRateLimit && retryAfterSeconds > 0)
                return send(path, method, bytes, authenticated, binary, retryRateLimit = false, carrier)
            if (authenticated && e.reason == SyncError.AUTHORIZATION) unauthorized()
            throw e
        } catch (e: UnidentifiedConnection) { throw e }
        catch (_: NonPrivateDnsAnswer) { throw SyncFailure(SyncError.HTTPS_REQUIRED) }
        catch (_: BodyTooLargeException) { throw SyncFailure(SyncError.INVALID_DATA) }
        catch (_: InterruptedIOException) { throw SyncFailure(SyncError.TIMEOUT) }
        catch (_: IOException) { throw SyncFailure(SyncError.OFFLINE) }
    }

    companion object {
        private const val IDENTITY_ATTEMPTS = 4
        private val literals = IPAddressStringParameters.Builder()
            .allowEmpty(false).allowAll(false).allowPrefix(false).allowMask(false)
            .setRangeOptions(AddressStringParameters.RangeParameters.NO_RANGE)
            .allow_inet_aton(true).apply {
                getIPv4AddressParametersBuilder().allowBinary(false)
                getIPv6AddressParametersBuilder().allowBase85(false).allowZone(false)
            }.toParams()

        fun cleanAddress(address: String): HttpUrl {
            val u = address.toHttpUrlOrNull() ?: throw SyncFailure(SyncError.INVALID_DATA)
            if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null)
                throw SyncFailure(SyncError.INVALID_DATA)
            return u
        }
        /** Check and canonicalize HTTP IP literals without DNS; the transport validates DNS names on connection. */
        fun httpConnectionUrl(url: HttpUrl): HttpUrl {
            if (url.isHttps) return url
            val host = url.host.removeSuffix(".")
            val parsed = IPAddressString(host, literals).address?.takeIf { it.isIPv4 || ':' in host }
            if (parsed == null) {
                // OkHttp can skip DNS for digit-and-dot hosts even if they are malformed literals.
                if (':' in host || host.all { it in '0'..'9' || it == '.' }) throw SyncFailure(SyncError.INVALID_DATA)
                return url
            }
            val address = InetAddress.getByAddress(parsed.bytes)
            if (!privateAddress(address)) throw SyncFailure(SyncError.HTTPS_REQUIRED)
            // Use the checked address even if the platform would interpret a legacy literal differently.
            return url.newBuilder().host(address.hostAddress).build()
        }

        /** Addresses eligible for cleartext Plasma Sync, including Tailscale/CGNAT shared space. */
        fun privateAddress(a: InetAddress): Boolean {
            // getByAddress reduces IPv4-mapped IPv6 to IPv4, including addresses supplied by a custom DNS.
            val address = InetAddress.getByAddress(a.address)
            if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
            val bytes = address.address
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            if (bytes.size == 16) return first and 0xfe == 0xfc
            return first == 10 || (first == 100 && second in 64..127) || (first == 172 && second in 16..31) ||
                (first == 192 && second == 168)
        }
        fun error(status: Int, code: String?): SyncError = when {
            status == 401 -> SyncError.AUTHORIZATION
            code == "protocol_unsupported" -> SyncError.UPDATE_REQUIRED
            code == "bootstrap_required" || status == 410 -> SyncError.BOOTSTRAP_REQUIRED
            code == "generation_conflict" -> SyncError.GENERATION_CONFLICT
            status == 412 || code == "staging_expired" -> SyncError.STALE_CHOICE
            status == 429 || status == 507 -> SyncError.QUOTA
            status == 408 || status == 504 -> SyncError.TIMEOUT
            status >= 500 -> SyncError.OFFLINE
            else -> SyncError.INVALID_DATA
        }
        internal fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        internal fun hex(bytes: ByteArray) = sha(bytes).joinToString("") { "%02x".format(it) }
        internal fun decode(bytes: ByteArray): JsonElement = try { syncJson.parseToJsonElement(bytes.decodeToString()) }
            catch (_: IllegalArgumentException) { throw SyncFailure(SyncError.INVALID_DATA) }
    }
}

// OkHttp's asynchronous callback propagates DNS failures as IOExceptions.
private class NonPrivateDnsAnswer : IOException()

// A ProtocolException is not retried by OkHttp on its own.
private class UnidentifiedConnection : ProtocolException()

private class Carrier { @Volatile var connection: Connection? = null }

internal fun obj(vararg fields: Pair<String, JsonElement>) = JsonObject(mapOf(*fields))
internal fun JsonElement.record() = this as? JsonObject ?: throw SyncFailure(SyncError.INVALID_DATA)
internal fun JsonElement.array() = this as? JsonArray ?: throw SyncFailure(SyncError.INVALID_DATA)
internal fun JsonElement.field(key: String) = record()[key] ?: throw SyncFailure(SyncError.INVALID_DATA)
internal fun JsonElement.string() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: throw SyncFailure(SyncError.INVALID_DATA)
internal fun JsonElement.text(key: String) = field(key).string()
internal fun JsonElement.nonNegativeLong() = (this as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
    ?: throw SyncFailure(SyncError.INVALID_DATA)
internal fun JsonElement.supportsProtocolV1() = field("protocols").array().map { it.nonNegativeLong() }.contains(1L)

package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient

/**
 * DEVICE secret envelope. Passwords never enter storage. The platform file must use Keystore. After the server
 * rejected the grant the file holds only a mark without secrets, so «нужен вход» survives a restart.
 */
@Serializable class PlasmaSyncGrant(val address: String, val serverId: String, val deviceId: String, val token: String)
class PlasmaSyncTokenVault(private val file: PrivateCredentialFile) {
    suspend fun load(): PlasmaSyncGrant? = file.read()?.takeUnless { it == SIGN_IN_REQUIRED }?.let {
        try { syncJson.decodeFromString<PlasmaSyncGrant>(it).also { grant ->
            PlasmaSyncClient.cleanAddress(grant.address)
            if (grant.serverId.isBlank() || grant.deviceId.isBlank() || grant.token.isBlank()) throw SyncFailure(SyncError.STORAGE)
        } } catch (_: IllegalArgumentException) { throw SyncFailure(SyncError.STORAGE) }
    }
    suspend fun save(grant: PlasmaSyncGrant) = file.write(syncJson.encodeToString(PlasmaSyncGrant.serializer(), grant))
    suspend fun signInRequired(): Boolean = file.read() == SIGN_IN_REQUIRED
    /** Replaces the grant with the mark. If the mark cannot be written, the rejected token still goes. */
    suspend fun requireSignIn() = try { file.write(SIGN_IN_REQUIRED) } catch (e: Exception) { file.clear(); throw e }
    suspend fun clear() = file.clear()

    private companion object { const val SIGN_IN_REQUIRED = "sign-in-required" }
}
enum class PlasmaSyncAuthState { DISCONNECTED, AUTHORIZED, REAUTH_REQUIRED }
data class PlasmaSyncServer(val serverId: String, val version: String, val address: String)

class PlasmaSyncProvider(private val http: OkHttpClient, private val vault: PlasmaSyncTokenVault,
    private val cursors: PacketCursorStore = MemoryPacketCursorStore(),
) {
    val id = "plasma-sync"
    @Volatile private var grant: PlasmaSyncGrant? = null
    private val credentials = Mutex()
    private val mutableState = MutableStateFlow(PlasmaSyncAuthState.DISCONNECTED)
    val state = mutableState.asStateFlow()
    suspend fun restore() = credentials.withLock {
        grant = vault.load()
        mutableState.value = when {
            grant != null -> PlasmaSyncAuthState.AUTHORIZED
            vault.signInRequired() -> PlasmaSyncAuthState.REAUTH_REQUIRED
            else -> PlasmaSyncAuthState.DISCONNECTED
        }
    }
    fun serverId(): String? = grant?.serverId
    /** Non-secret address bound to this device grant; a shared edit must never repoint its token. */
    fun authenticatedAddress(): String? = grant?.address
    suspend fun check(address: String): PlasmaSyncServer = check(address, retryRateLimit = true)

    private suspend fun check(address: String, retryRateLimit: Boolean): PlasmaSyncServer {
        val client = PlasmaSyncClient(http, address)
        val info = client.json("info", authenticated = false, retryRateLimit = retryRateLimit)
        if (info.text("server") != "plasma-sync" || !info.supportsProtocolV1())
            throw SyncFailure(SyncError.UPDATE_REQUIRED)
        return PlasmaSyncServer(info.text("serverId"), info.text("version"), client.url.toString())
    }
    /** `429` from either endpoint is returned as [PlasmaSyncRateLimitFailure] without retrying. */
    suspend fun login(address: String, password: String, deviceName: String) {
        val info = check(address, retryRateLimit = false)
        val result = PlasmaSyncClient(http, info.address).json("login", "POST",
            obj("password" to JsonPrimitive(password), "deviceName" to JsonPrimitive(deviceName)),
            authenticated = false, retryRateLimit = false)
        if (result.text("serverId") != info.serverId) throw SyncFailure(SyncError.AUTHORIZATION)
        val next = PlasmaSyncGrant(info.address, info.serverId, result.text("deviceId"), result.text("token"))
        credentials.withLock {
            vault.save(next)
            grant = next
            mutableState.value = PlasmaSyncAuthState.AUTHORIZED
        }
    }
    private suspend fun invalidated(expected: PlasmaSyncGrant?) = credentials.withLock {
        if (grant !== expected) return@withLock
        mutableState.value = PlasmaSyncAuthState.REAUTH_REQUIRED
        grant = null
        vault.requireSignIn()
    }
    private fun client(expected: String): PlasmaSyncClient {
        val current = grant?.takeIf { it.serverId == expected } ?: throw SyncFailure(SyncError.AUTHORIZATION)
        return PlasmaSyncClient(http, current.address, token = {
            grant?.takeIf { it === current }?.token ?: throw SyncFailure(SyncError.AUTHORIZATION)
        }, unauthorized = { invalidated(current) }, expectedServerId = expected)
    }
    fun destination(serverId: String): PlasmaSyncDataset {
        val current = grant
        return PlasmaSyncDataset(client(serverId), serverId, cursors) { invalidated(current) }
    }
    suspend fun devices(): JsonArray = client(serverId() ?: throw SyncFailure(SyncError.AUTHORIZATION)).json("devices").array()
    suspend fun revoke(deviceId: String) {
        if (!deviceId.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) throw SyncFailure(SyncError.INVALID_DATA)
        client(serverId() ?: throw SyncFailure(SyncError.AUTHORIZATION)).request("devices/$deviceId", "DELETE")
        if (deviceId == grant?.deviceId) signOut()
    }
    suspend fun signOut() = credentials.withLock { vault.clear(); grant = null; mutableState.value = PlasmaSyncAuthState.DISCONNECTED }
}

package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.SyncDestination
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

enum class ProviderAuthPhase { CONFIGURATION_REQUIRED, SIGNED_OUT, REQUESTING_CODE, WAITING, AUTHORIZED, REAUTH_REQUIRED, DENIED, EXPIRED, ERROR }
/** Only the user-facing challenge is exposed. No device_code or token material. */
data class ProviderAuthState(val phase: ProviderAuthPhase, val userCode: String? = null, val verificationUrl: String? = null,
    val expiresAtMs: Long? = null, val credentialId: String? = null, val error: ProviderAuthError? = null, val completeUrl: String? = null) {
    override fun toString() = "ProviderAuthState(phase=$phase, error=$error, code=<redacted>)"
}

enum class ProviderAuthError { CONFIGURATION, DENIED, EXPIRED, REAUTH_REQUIRED, NETWORK, TIMEOUT, QUOTA, INVALID_RESPONSE, STORAGE }

/** Carries a category only: never a response body, URL or token. */
class OAuthFailure(val reason: ProviderAuthError) : Exception(reason.name)

/** What a storage call reports when its credentials could not be provided. */
fun OAuthFailure.asSyncFailure() = SyncFailure(when (reason) {
    ProviderAuthError.NETWORK -> SyncError.OFFLINE
    ProviderAuthError.TIMEOUT -> SyncError.TIMEOUT
    ProviderAuthError.QUOTA -> SyncError.QUOTA
    ProviderAuthError.STORAGE -> SyncError.STORAGE
    ProviderAuthError.INVALID_RESPONSE -> SyncError.INVALID_DATA
    else -> SyncError.AUTHORIZATION
})

/** OAuth 2.0 device authorization grant (RFC 8628) of one service. */
interface DeviceOAuthApi {
    val configured: Boolean get() = true
    suspend fun start(): DeviceCode
    suspend fun poll(code: DeviceCode): Poll
    suspend fun refresh(refreshToken: String): Tokens
    /** Revokes at the service. A service without a revocation endpoint keeps the default. */
    suspend fun revoke(token: String) {}
}

class DeviceCode(val deviceCode: String, val userCode: String, val verificationUrl: String, val expiresIn: Long, val interval: Long, val completeUrl: String? = null) {
    override fun toString() = "DeviceCode(<redacted>)"
}
class Tokens(val accessToken: String, val refreshToken: String?, val expiresIn: Long) {
    override fun toString() = "Tokens(<redacted>)"
}
sealed interface Poll {
    class Granted(val tokens: Tokens) : Poll
    data object Pending : Poll
    data object SlowDown : Poll
    data object Denied : Poll
    data object Expired : Poll
}

/** Secret material is only persisted by TokenVault, never published as UI state or synced. */
@Serializable class OAuthGrant(val clientId: String, val credentialId: String, val accessToken: String,
    val refreshToken: String, val expiresAtMs: Long, val reauthRequired: Boolean = false) {
    override fun toString() = "OAuthGrant(<redacted>)"
}
interface TokenVault {
    suspend fun load(): OAuthGrant?
    suspend fun save(grant: OAuthGrant)
    suspend fun clear()
}

/** Credentials are owned by the app's secure OAuth store; never included in packets or errors. */
fun interface AccessToken {
    suspend fun current(): String
    suspend fun rejected(token: String, terminal: Boolean = false): Boolean = false
}

/** A cloud storage the app signs into with a code shown on the TV. */
interface CloudProvider {
    /** Factory type registered in the application. */
    val type: String
    /** Persistent route id. */
    val id: String
    /** False when the build has no client registration: the provider is shown as unavailable. */
    val configured: Boolean
    val state: StateFlow<ProviderAuthState>
    suspend fun restore()
    suspend fun authorize()
    suspend fun credentialId(): String?
    /** Forgets this device's grant only, so other TVs of the same account keep working. */
    suspend fun signOut()
    fun destination(credentialId: String): SyncDestination
}

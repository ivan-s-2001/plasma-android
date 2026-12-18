package app.plasmatv.providers.sync.objectstore

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DeviceAuthSession(
    private val api: DeviceOAuthApi, private val vault: TokenVault, private val clientId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val grants = Mutex(); private val login = Mutex()
    private var cached: OAuthGrant? = null; private var loaded = false
    private val mutableState = MutableStateFlow(ProviderAuthState(if (api.configured) ProviderAuthPhase.SIGNED_OUT else ProviderAuthPhase.CONFIGURATION_REQUIRED))
    val state = mutableState.asStateFlow()
    suspend fun restore() = grants.withLock {
        try { publish(load()) } catch (e: OAuthFailure) { mutableState.value = ProviderAuthState(ProviderAuthPhase.ERROR, error = e.reason) }
    }
    suspend fun authorize() = login.withLock {
        if (!api.configured) { mutableState.value = ProviderAuthState(ProviderAuthPhase.CONFIGURATION_REQUIRED, error = ProviderAuthError.CONFIGURATION); return@withLock }
        mutableState.value = ProviderAuthState(ProviderAuthPhase.REQUESTING_CODE)
        try {
            val code = api.start(); val deadline = elapsed() + code.expiresIn * 1000
            var interval = code.interval * 1000
            val waiting = ProviderAuthState(ProviderAuthPhase.WAITING, code.userCode, code.verificationUrl, clock() + code.expiresIn * 1000, completeUrl = code.completeUrl)
            mutableState.value = waiting
            while (true) {
                val left = deadline - elapsed()
                if (left <= 0) { expired(); return@withLock }
                sleep(minOf(interval, left))
                if (elapsed() >= deadline) { expired(); return@withLock }
                val response = try { api.poll(code) } catch (e: OAuthFailure) {
                    if (e.reason !in setOf(ProviderAuthError.NETWORK, ProviderAuthError.TIMEOUT, ProviderAuthError.QUOTA)) throw e
                    interval = maxOf(code.interval * 1000, minOf(60_000, interval * 2))
                    mutableState.value = waiting.copy(error = e.reason); continue
                }
                when (response) {
                    Poll.Pending -> mutableState.value = waiting
                    Poll.SlowDown -> { interval = minOf(3_600_000, interval + 5000); mutableState.value = waiting }
                    Poll.Denied -> { mutableState.value = ProviderAuthState(ProviderAuthPhase.DENIED, error = ProviderAuthError.DENIED); return@withLock }
                    Poll.Expired -> { expired(); return@withLock }
                    is Poll.Granted -> {
                        currentCoroutineContext().ensureActive()
                        grants.withLock {
                            val refresh = response.tokens.refreshToken?.takeIf { it.isNotBlank() } ?: throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
                            val grant = OAuthGrant(clientId, UUID.randomUUID().toString(), response.tokens.accessToken, refresh, clock() + response.tokens.expiresIn * 1000)
                            save(grant); publish(grant)
                        }
                        return@withLock
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { grants.withLock { runCatching { publish(load()) } } }; throw e
        } catch (e: OAuthFailure) {
            mutableState.value = ProviderAuthState(when(e.reason) {
                ProviderAuthError.CONFIGURATION -> ProviderAuthPhase.CONFIGURATION_REQUIRED
                ProviderAuthError.REAUTH_REQUIRED -> ProviderAuthPhase.REAUTH_REQUIRED
                ProviderAuthError.DENIED -> ProviderAuthPhase.DENIED
                ProviderAuthError.EXPIRED -> ProviderAuthPhase.EXPIRED
                else -> ProviderAuthPhase.ERROR
            }, error = e.reason)
        }
    }
    /** A capability for a previous account can never read the new account's access token. */
    fun tokenFor(credentialId: String): AccessToken = object : AccessToken {
        override suspend fun current(): String = grants.withLock {
            val grant = requireGrant(credentialId)
            if (grant.expiresAtMs <= clock() + 60_000) refresh(grant).accessToken else grant.accessToken
        }
        override suspend fun rejected(token: String, terminal: Boolean): Boolean = grants.withLock {
            val grant = requireGrant(credentialId)
            if (grant.accessToken != token) return@withLock true
            if (terminal) { requireLogin(grant); return@withLock false }
            refresh(grant); true
        }
    }
    /** Null while the build lacks the registration: no route may resume. The stored grant stays for a later build. */
    suspend fun credentialId(): String? = grants.withLock {
        if (!api.configured) null else load()?.takeIf { it.clientId == clientId && !it.reauthRequired }?.credentialId
    }
    private suspend fun requireGrant(id: String): OAuthGrant {
        // A still valid access token must not leave an unconfigured build either.
        if (!api.configured) throw OAuthFailure(ProviderAuthError.CONFIGURATION)
        val grant = load() ?: throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
        if (grant.clientId != clientId || grant.credentialId != id || grant.reauthRequired) throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
        return grant
    }
    private suspend fun refresh(grant: OAuthGrant): OAuthGrant {
        try {
            val token = api.refresh(grant.refreshToken)
            val next = OAuthGrant(grant.clientId, grant.credentialId, token.accessToken, token.refreshToken ?: grant.refreshToken, clock() + token.expiresIn * 1000)
            save(next); publish(next); return next
        } catch (e: OAuthFailure) {
            if (e.reason in setOf(ProviderAuthError.REAUTH_REQUIRED, ProviderAuthError.DENIED)) requireLogin(grant)
            if (e.reason == ProviderAuthError.CONFIGURATION) mutableState.value = ProviderAuthState(ProviderAuthPhase.CONFIGURATION_REQUIRED, error = e.reason)
            throw e
        }
    }
    private suspend fun requireLogin(grant: OAuthGrant) {
        save(OAuthGrant(grant.clientId, grant.credentialId, grant.accessToken, grant.refreshToken, grant.expiresAtMs, reauthRequired = true))
        mutableState.value = ProviderAuthState(ProviderAuthPhase.REAUTH_REQUIRED, error = ProviderAuthError.REAUTH_REQUIRED)
    }
    /** Revokes the service's grant; a network failure retains the encrypted credentials for an explicit retry. */
    suspend fun revoke() = login.withLock { grants.withLock grantLock@{
        val grant = load() ?: return@grantLock
        requireLogin(grant); api.revoke(grant.refreshToken); clear(); publish(null)
    } }
    suspend fun forgetLocalAuthorization() = login.withLock { grants.withLock { clear(); publish(null) } }
    /** For a service that binds a token to the device: asks it to revoke this device's access token, then forgets
     * the grant whether or not it answered, so signing out also works offline. */
    suspend fun revokeDeviceToken() = login.withLock { grants.withLock {
        val grant = try { load() } catch (_: OAuthFailure) { null }
        if (grant != null) withTimeoutOrNull(REVOKE_TIMEOUT_MS) {
            try { api.revoke(grant.accessToken) } catch (_: OAuthFailure) { /* the local grant is removed anyway */ }
        }
        clear(); publish(null)
    } }
    private suspend fun clear() {
        try { vault.clear() } catch (_: IOException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
        cached = null; loaded = true
    }
    private suspend fun load(): OAuthGrant? {
        if (!loaded) {
            try { cached = vault.load(); loaded = true } catch (_: IOException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
        }
        return cached
    }
    private suspend fun save(grant: OAuthGrant) {
        try { vault.save(grant) } catch (_: IOException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
        cached = grant; loaded = true
    }
    private fun expired() { mutableState.value = ProviderAuthState(ProviderAuthPhase.EXPIRED, error = ProviderAuthError.EXPIRED) }
    private fun publish(grant: OAuthGrant?) {
        mutableState.value = when {
            !api.configured -> ProviderAuthState(ProviderAuthPhase.CONFIGURATION_REQUIRED, error = ProviderAuthError.CONFIGURATION)
            grant == null -> ProviderAuthState(ProviderAuthPhase.SIGNED_OUT)
            grant.clientId != clientId || grant.reauthRequired -> ProviderAuthState(ProviderAuthPhase.REAUTH_REQUIRED, error = ProviderAuthError.REAUTH_REQUIRED)
            else -> ProviderAuthState(ProviderAuthPhase.AUTHORIZED, credentialId = grant.credentialId)
        }
    }

    private companion object { const val REVOKE_TIMEOUT_MS = 5_000L }
}

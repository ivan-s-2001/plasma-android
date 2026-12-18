package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.core.sync.*

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GoogleAuthSessionTest {
    private fun secret() = UUID.randomUUID().toString()
    private class Vault(var grant: OAuthGrant? = null) : TokenVault {
        override suspend fun load() = grant
        override suspend fun save(grant: OAuthGrant) { this.grant = grant }
        override suspend fun clear() { grant = null }
    }
    private class Api : DeviceOAuthApi {
        var polls = 0; var refreshes = 0; var revokes = 0
        var expires = 100L
        var refreshError: ProviderAuthError? = null
        var onPoll: suspend (Int) -> Poll = { Poll.Pending }
        var response = Tokens(UUID.randomUUID().toString(), null, 3600)
        override suspend fun start() = DeviceCode(UUID.randomUUID().toString(), "TEST CODE", "https://www.google.com/device", expires, 5)
        override suspend fun poll(code: DeviceCode) = onPoll(++polls)
        override suspend fun refresh(refreshToken: String): Tokens {
            refreshes++; yield(); refreshError?.let { throw OAuthFailure(it) }; return response
        }
        override suspend fun revoke(token: String) { revokes++ }
    }
    /** Shared with OneDrive and Yandex: a stored grant is unusable without the registration, but still revocable. */
    @Test fun unconfiguredBuildNeitherResumesNorHandsOutAStoredToken() = runBlocking {
        val vault = Vault(OAuthGrant("client", "credential", secret(), secret(), Long.MAX_VALUE))
        val api = Api()
        val unconfigured = object : DeviceOAuthApi by api { override val configured = false }
        val session = DeviceAuthSession(unconfigured, vault, "client")
        session.restore()
        assertNull(session.credentialId())
        val refused = try { session.tokenFor("credential").current(); null } catch (e: OAuthFailure) { e.reason }
        assertEquals(ProviderAuthError.CONFIGURATION, refused)
        assertNotNull(vault.grant)
        assertEquals(0, api.refreshes)
        session.revoke()
        assertNull(vault.grant)
    }

    @Test fun onlyTheCurrentVaultFormatIsRead() = runBlocking {
        val previous = OAuthGrant("client", "credential", secret(), secret(), Long.MAX_VALUE)
        val file = object : PrivateCredentialFile {
            var text: String? = """{"format":1,"grant":${syncJson.encodeToString(OAuthGrant.serializer(), previous)}}"""
            override suspend fun read() = text
            override suspend fun write(value: String) { text = value }
            override suspend fun clear() { text = null }
        }
        val vault = GoogleTokenVault(file)
        val refused = try { vault.load(); null } catch (e: OAuthFailure) { e.reason }
        assertEquals(ProviderAuthError.STORAGE, refused)
        vault.save(previous)
        assertFalse(vault.load()!!.reauthRequired)
    }
    @Test fun pollingIntervalSlowDownAndSuccessfulDurableGrant() = runTest {
        val vault = Vault(); val api = Api(); val times = mutableListOf<Long>()
        api.onPoll = { i -> times += testScheduler.currentTime; when(i) {
            1 -> Poll.Pending
            2 -> Poll.SlowDown
            else -> Poll.Granted(Tokens(secret(), secret(), 3600))
        } }
        val auth = DeviceAuthSession(api, vault, "client", clock = { currentTime }, elapsed = { currentTime })
        auth.authorize()
        assertEquals(listOf(5000L, 10000L, 20000L), times)
        assertEquals(ProviderAuthPhase.AUTHORIZED, auth.state.value.phase)
        assertNotNull(vault.grant); assertNull(auth.state.value.userCode)
        assertFalse(auth.state.value.toString().contains(vault.grant!!.accessToken))
    }
    @Test fun expiryDenialAndCancellationNeverDestroyExistingGrant() = runTest {
        val original = OAuthGrant("client", "credential", secret(), secret(), 1_000_000)
        val vault = Vault(original); val api = Api().apply { expires = 12 }
        val auth = DeviceAuthSession(api, vault, "client", clock = { currentTime }, elapsed = { currentTime })
        auth.authorize()
        assertEquals(ProviderAuthPhase.EXPIRED, auth.state.value.phase); assertEquals(2, api.polls)
        assertTrue(vault.grant === original)
        api.onPoll = { Poll.Denied }; auth.authorize()
        assertEquals(ProviderAuthPhase.DENIED, auth.state.value.phase); assertTrue(vault.grant === original)
        api.onPoll = { Poll.Pending }
        val job = launch { auth.authorize() }; runCurrent(); job.cancelAndJoin()
        assertEquals(ProviderAuthPhase.AUTHORIZED, auth.state.value.phase)
        assertTrue(vault.grant === original)
    }
    @Test fun parallelRefreshIsSingleFlightAndMissingRefreshTokenRetainsOldOne() = runTest {
        val original = OAuthGrant("client", "credential", secret(), secret(), 0)
        val vault = Vault(original); val api = Api()
        val auth = DeviceAuthSession(api, vault, "client", clock = { currentTime })
        val token = auth.tokenFor("credential")
        val values = (1..20).map { async { token.current() } }.awaitAll()
        assertEquals(1, api.refreshes); assertEquals(1, values.distinct().size)
        assertTrue(vault.grant!!.refreshToken == original.refreshToken)
        val rejected = original.accessToken
        (1..10).map { async { token.rejected(rejected) } }.awaitAll()
        assertEquals(1, api.refreshes)
    }
    @Test fun revokedRefreshRequiresLoginPersistentlyButNetworkFailurePreservesGrant() = runTest {
        val original = OAuthGrant("client", "credential", secret(), secret(), 0)
        val vault = Vault(original); val api = Api().apply { refreshError = ProviderAuthError.NETWORK }
        val auth = DeviceAuthSession(api, vault, "client", clock = { 1000 })
        try { auth.tokenFor("credential").current(); fail() } catch (e: OAuthFailure) { assertEquals(ProviderAuthError.NETWORK, e.reason) }
        assertTrue(vault.grant === original)
        api.refreshError = ProviderAuthError.REAUTH_REQUIRED
        try { auth.tokenFor("credential").current(); fail() } catch (e: OAuthFailure) { assertEquals(ProviderAuthError.REAUTH_REQUIRED, e.reason) }
        assertTrue(vault.grant!!.reauthRequired)
        val restarted = DeviceAuthSession(api, vault, "client"); restarted.restore()
        assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, restarted.state.value.phase)
        assertNotNull(vault.grant)
    }
    @Test fun newLoginNeverReusesAnotherAccountsRefreshAndOldCapabilityCannotUseNewGrant() = runTest {
        val old = OAuthGrant("client", "old", secret(), secret(), 9_000_000)
        val vault = Vault(old); val api = Api()
        val auth = DeviceAuthSession(api, vault, "client", clock = { currentTime }, elapsed = { currentTime })
        val oldCapability = auth.tokenFor("old")
        api.onPoll = { Poll.Granted(Tokens(secret(), null, 3600)) }
        auth.authorize()
        assertTrue(vault.grant === old); assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, auth.state.value.phase)
        api.onPoll = { Poll.Granted(Tokens(secret(), secret(), 3600)) }
        auth.authorize()
        assertFalse(vault.grant!!.credentialId == "old")
        try { oldCapability.current(); fail() } catch (e: OAuthFailure) { assertEquals(ProviderAuthError.REAUTH_REQUIRED, e.reason) }
        auth.revoke(); assertNull(vault.grant); assertEquals(1, api.revokes)
        assertEquals(ProviderAuthPhase.SIGNED_OUT, auth.state.value.phase)
    }
}

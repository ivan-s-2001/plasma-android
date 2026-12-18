package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class YandexDeviceOAuthTest {
    private val clientId = random()
    private val secret = random()
    private val device = YandexDevice(random(), "Plasma TV")
    private fun api(server: MockWebServer, io: CoroutineDispatcher = Dispatchers.IO) =
        YandexDeviceOAuth(OkHttpClient(), clientId, secret, { device }, io, server.url("/"))
    private fun challenge(url: String = "https://ya.ru/device", code: String = random()) = reply(buildJsonObject {
        put("device_code", code); put("user_code", "fictional"); put("verification_url", url)
        put("expires_in", 300); put("interval", 5)
    }.toString())
    private fun granted(access: String = random(), refresh: String? = random(), expiresIn: Long = 31_536_000, scope: String? = null) =
        reply(buildJsonObject {
            put("token_type", "bearer"); put("expires_in", expiresIn); put("access_token", access)
            refresh?.let { put("refresh_token", it) }
            scope?.let { put("scope", it) }
        }.toString())
    private suspend fun failure(block: suspend () -> Unit): ProviderAuthError = try {
        block(); throw AssertionError("expected a failure")
    } catch (e: OAuthFailure) { e.reason }
    private fun server(block: suspend CoroutineScope.(MockWebServer, YandexDeviceOAuth) -> Unit) = runBlocking {
        MockWebServer().use { server -> server.start(); block(server, api(server)) }
    }
    private val anyCode = DeviceCode("fictional-device", "fictional", "https://ya.ru/device", 300, 5)

    @Test fun requestsFollowTheDocumentedForms() = server { server, api ->
        val deviceCode = random()
        server.enqueue(challenge(code = deviceCode))
        val code = api.start()
        val start = server.next()
        assertEquals("/device/code", start.url.encodedPath)
        assertEquals("client_id=$clientId&device_id=${device.id}&device_name=Plasma+TV&scope=cloud_api%3Adisk.app_folder",
            start.body!!.utf8())
        assertFalse("the secret is not needed to ask for a code", start.body!!.utf8().contains(secret))
        assertEquals("https://ya.ru/device", code.verificationUrl)
        assertNull(code.completeUrl)

        server.enqueue(granted())
        assertTrue(api.poll(code) is Poll.Granted)
        val poll = server.next()
        assertEquals("/token", poll.url.encodedPath); assertNull(poll.url.query)
        assertEquals("grant_type=device_code&code=$deviceCode&client_id=$clientId&client_secret=$secret", poll.body!!.utf8())

        server.enqueue(granted(refresh = null))
        assertNull(api.refresh("old-refresh").refreshToken)
        assertEquals("grant_type=refresh_token&refresh_token=old-refresh&client_id=$clientId&client_secret=$secret",
            server.next().body!!.utf8())

        server.enqueue(reply("""{"status":"ok"}"""))
        api.revoke("device-access")
        val revoke = server.next()
        assertEquals("/revoke_token", revoke.url.encodedPath)
        assertEquals("access_token=device-access&client_id=$clientId&client_secret=$secret", revoke.body!!.utf8())
    }

    @Test fun everyPollAnswerHasItsOwnOutcome() = server { server, api ->
        for ((error, expected) in listOf("authorization_pending" to Poll.Pending, "slow_down" to Poll.SlowDown,
            "access_denied" to Poll.Denied, "authorization_declined" to Poll.Denied,
            "expired_token" to Poll.Expired, "invalid_grant" to Poll.Expired)) {
            server.enqueue(oauthError(error))
            assertEquals(error, expected, api.poll(anyCode))
        }
        for ((error, expected) in listOf("invalid_client" to ProviderAuthError.CONFIGURATION,
            "unauthorized_client" to ProviderAuthError.CONFIGURATION, "invalid_scope" to ProviderAuthError.CONFIGURATION,
            "bad_verification_code" to ProviderAuthError.INVALID_RESPONSE)) {
            server.enqueue(oauthError(error))
            assertEquals(error, expected, failure { api.poll(anyCode) })
        }
        for ((status, expected) in listOf(429 to ProviderAuthError.QUOTA, 503 to ProviderAuthError.NETWORK,
            302 to ProviderAuthError.INVALID_RESPONSE, 400 to ProviderAuthError.INVALID_RESPONSE)) {
            server.enqueue(reply("{}", status))
            assertEquals("$status", expected, failure { api.poll(anyCode) })
        }
        server.enqueue(reply("<html>"))
        assertEquals(ProviderAuthError.INVALID_RESPONSE, failure { api.poll(anyCode) })
        server.enqueue(oauthError("invalid_grant"))
        assertEquals("a dead refresh token asks for sign-in", ProviderAuthError.REAUTH_REQUIRED, failure { api.refresh("x") })
        server.enqueue(oauthError("invalid_client", 401))
        assertEquals(ProviderAuthError.CONFIGURATION, failure { api.start() })
    }

    @Test fun onlyYandexSignInPagesAreShownOnTheTv() = server { server, api ->
        for (url in listOf("https://ya.ru/device", "https://oauth.yandex.ru/device")) {
            server.enqueue(challenge(url))
            assertEquals(url, api.start().verificationUrl)
        }
        for (url in listOf("http://ya.ru/device", "https://ya.ru.example.org/device", "https://ya.ru@example.org/",
            "https://notya.ru/device", "https://ya.ru:8443/device")) {
            server.enqueue(challenge(url))
            assertEquals(url, ProviderAuthError.INVALID_RESPONSE, failure { api.start() })
        }
    }

    @Test fun narrowedScopeIsRefusedAndLifetimeIsCappedForAnEarlyRefresh() = server { server, api ->
        server.enqueue(granted(expiresIn = 124_234_123_534))
        assertEquals(90L * 24 * 3600, (api.poll(anyCode) as Poll.Granted).tokens.expiresIn)
        server.enqueue(granted(expiresIn = 3600, scope = "cloud_api:disk.app_folder"))
        assertEquals(3600L, (api.poll(anyCode) as Poll.Granted).tokens.expiresIn)
        server.enqueue(granted(scope = "login:info"))
        assertEquals(ProviderAuthError.REAUTH_REQUIRED, failure { api.poll(anyCode) })
    }

    @Test fun buildWithoutBothKeysSendsNothing() = server { server, _ ->
        for ((id, key) in listOf("" to "", clientId to "", "" to secret)) {
            val file = MemoryFile()
            val provider = YandexDiskProvider(OkHttpClient(), id, key, MemoryVault(), file, "Plasma TV",
                authority = server.url("/"), disk = server.url("/"))
            assertFalse(provider.configured)
            assertEquals(ProviderAuthPhase.CONFIGURATION_REQUIRED, provider.state.value.phase)
            provider.authorize()
            assertNull(file.value)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun aGrantStoredByAConfiguredBuildStaysUnusedWithoutTheSecret() = server { server, _ ->
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "still-valid", "refresh", Long.MAX_VALUE))
        val stored = vault.grant
        fun provider(key: String) = YandexDiskProvider(OkHttpClient(), clientId, key, vault, MemoryFile(), "Plasma TV",
            authority = server.url("/"), disk = server.url("/v1/disk/"))
        val updated = provider("").also { it.restore() }
        assertEquals(ProviderAuthPhase.CONFIGURATION_REQUIRED, updated.state.value.phase)
        assertNull("no route may resume", updated.credentialId())
        // Even a capability for the known id gives no token.
        val error = try { updated.destination("credential").inspect(); null } catch (e: SyncFailure) { e.reason }
        assertEquals(SyncError.AUTHORIZATION, error)
        assertEquals(0, server.requestCount)
        assertSame("the grant waits for a build with the secret", stored, vault.grant)
        assertEquals("credential", provider(secret).also { it.restore() }.credentialId())
    }

    @Test fun everyTokenRequestOfAStoredGrantAndOfANewSignInCarriesTheSecret() = server { server, _ ->
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "expired", "refresh", 0))
        val provider = YandexDiskProvider(OkHttpClient(), clientId, secret, vault, MemoryFile(), "Plasma TV",
            authority = server.url("/"), disk = server.url("/v1/disk/"))
        provider.restore()
        val sent = mutableListOf<String>()
        fun record() = server.next().let { if (it.url.encodedPath == "/token") sent += it.body!!.utf8() }
        // Refresh of the restored grant, then the refresh that follows a 401 from the Disk.
        server.enqueue(granted("second"))
        server.enqueue(reply(code = 401))
        server.enqueue(granted("third"))
        server.enqueue(reply("""{"_embedded":{"total":0,"items":[]}}"""))
        provider.destination("credential").inspect()
        repeat(4) { record() }
        // Sign out, then sign in again.
        server.enqueue(reply("""{"status":"ok"}"""))
        provider.signOut()
        server.enqueue(reply(buildJsonObject {
            put("device_code", "device"); put("user_code", "fictional"); put("verification_url", "https://ya.ru/device")
            put("expires_in", 60); put("interval", 1)
        }.toString()))
        server.enqueue(granted())
        provider.authorize()
        // The revocation, the code request and the exchange of the code.
        repeat(3) { record() }
        assertEquals(listOf("refresh_token", "refresh_token", "device_code"),
            sent.map { it.substringAfter("grant_type=").substringBefore('&') })
        assertTrue(sent.all { it.contains("client_id=$clientId") && it.contains("client_secret=$secret") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun sessionPacesPollingThenStoresTheGrantWithoutExposingIt() = runTest {
        val access = random(); val refresh = random(); val deviceCode = random()
        val sleeps = mutableListOf<Long>(); val vault = MemoryVault()
        MockWebServer().use { server ->
            server.start()
            server.enqueue(challenge(code = deviceCode))
            server.enqueue(oauthError("authorization_pending"))
            server.enqueue(oauthError("slow_down"))
            server.enqueue(granted(access, refresh))
            var now = 0L
            val session = DeviceAuthSession(api(server, Dispatchers.Unconfined), vault, clientId,
                clock = { now }, elapsed = { now }, sleep = { sleeps += it; now += it })
            session.authorize()
            assertEquals(ProviderAuthPhase.AUTHORIZED, session.state.value.phase)
        }
        assertEquals(listOf(5000L, 5000L, 10_000L), sleeps)
        val grant = checkNotNull(vault.grant)
        assertEquals(access, grant.accessToken)
        for (secretValue in listOf(access, refresh, deviceCode, secret)) assertFalse(grant.toString().contains(secretValue))
    }

    @Test fun tokenIsRefreshedAfterThreeMonthsAndARevokedAccessAsksForSignIn() = server { server, api ->
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "old-access", "old-refresh", 90L * 24 * 3600 * 1000))
        var now = 0L
        val session = DeviceAuthSession(api, vault, clientId, clock = { now })
        val token = session.tokenFor("credential")
        assertEquals("old-access", token.current())
        assertEquals(0, server.requestCount)
        now = 90L * 24 * 3600 * 1000
        server.enqueue(granted("new-access", "new-refresh"))
        assertEquals("new-access", token.current())
        assertTrue(server.next().body!!.utf8().contains("refresh_token=old-refresh"))
        assertEquals("new-refresh", vault.grant!!.refreshToken)
        server.enqueue(oauthError("invalid_grant"))
        assertEquals(ProviderAuthError.REAUTH_REQUIRED, failure { token.rejected("new-access") })
        assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, session.state.value.phase)
    }

    @Test fun signOutRevokesThisTvsTokenAndForgetsItEvenOffline() = server { server, _ ->
        val file = MemoryFile()
        fun provider(vault: MemoryVault) = YandexDiskProvider(OkHttpClient(), clientId, secret, vault, file, "Plasma TV",
            authority = server.url("/"), disk = server.url("/v1/disk/"))
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "device-access", "refresh", Long.MAX_VALUE))
        val signedIn = provider(vault).also { it.restore() }
        val destination = signedIn.destination("credential")
        server.enqueue(reply("""{"status":"ok"}"""))
        signedIn.signOut()
        assertTrue(server.next().body!!.utf8().startsWith("access_token=device-access&"))
        assertNull(vault.grant)
        assertEquals(ProviderAuthPhase.SIGNED_OUT, signedIn.state.value.phase)
        val error = try { destination.inspect(); null } catch (e: SyncFailure) { e.reason }
        assertEquals(SyncError.AUTHORIZATION, error)
        assertEquals("the old capability sends nothing", 1, server.requestCount)

        vault.grant = OAuthGrant(clientId, "credential", "device-access", "refresh", Long.MAX_VALUE)
        server.enqueue(reply("{}", 500))
        provider(vault).signOut()
        assertNull("sign-out does not depend on the network", vault.grant)
    }

    @Test fun deviceIdIsCreatedOnceAndSurvivesSignOut() = server { server, _ ->
        val file = MemoryFile()
        val vault = MemoryVault()
        val sent = mutableListOf<String>()
        repeat(2) {
            val provider = YandexDiskProvider(OkHttpClient(), clientId, secret, vault, file, "Plasma TV",
                authority = server.url("/"), disk = server.url("/v1/disk/"))
            // A refused request is enough to see what was sent.
            server.enqueue(oauthError("invalid_client"))
            provider.authorize()
            sent += server.next().body!!.utf8().substringAfter("device_id=").substringBefore('&')
            provider.signOut()
        }
        assertEquals(sent[0], sent[1])
        assertEquals(sent[0], file.value)
        assertTrue(sent[0].length in 6..50)
    }
}

package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class MicrosoftDeviceOAuthTest {
    private val clientId = random()
    private fun challenge(url: String = "https://microsoft.com/devicelogin", code: String = random()) = reply(buildJsonObject {
        put("device_code", code); put("user_code", "FICTIONAL"); put("verification_uri", url)
        put("expires_in", 900); put("interval", 5); put("message", "fictional")
    }.toString())
    private fun granted(access: String = random(), refresh: String? = random(), scope: String = "Files.ReadWrite.AppFolder User.Read") =
        reply(buildJsonObject {
            put("token_type", "Bearer"); put("scope", scope); put("expires_in", 3599); put("access_token", access)
            refresh?.let { put("refresh_token", it) }
        }.toString())
    private suspend fun failure(block: suspend () -> Unit): ProviderAuthError = try {
        block(); throw AssertionError("expected a failure")
    } catch (e: OAuthFailure) { e.reason }

    private fun server(block: suspend CoroutineScope.(MockWebServer, MicrosoftDeviceOAuth) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            block(server, MicrosoftDeviceOAuth(OkHttpClient(), clientId, api = server.url("/common/oauth2/v2.0/")))
        }
    }

    @Test fun requestsAreThePublicClientProtocolWithoutSecretOrRedirectUri() = server { server, api ->
        val device = random()
        server.enqueue(challenge(code = device))
        val code = api.start()
        val start = server.next()
        assertEquals("/common/oauth2/v2.0/devicecode", start.url.encodedPath)
        assertEquals("client_id=$clientId&scope=Files.ReadWrite.AppFolder+User.Read+offline_access", start.body!!.utf8())
        assertEquals("https://microsoft.com/devicelogin", code.verificationUrl)
        assertNull(code.completeUrl)

        server.enqueue(granted())
        assertTrue(api.poll(code) is Poll.Granted)
        val poll = server.next()
        assertEquals("/common/oauth2/v2.0/token", poll.url.encodedPath)
        assertTrue(poll.body!!.utf8().contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
        assertTrue(poll.body!!.utf8().contains("device_code=$device"))

        val refresh = random(); val rotated = random()
        server.enqueue(granted(refresh = rotated))
        assertEquals(rotated, api.refresh(refresh).refreshToken)
        val body = server.next().body!!.utf8()
        assertTrue(body.contains("grant_type=refresh_token"))
        assertTrue(body.contains("refresh_token=$refresh"))
        for (sent in listOf(start.body!!.utf8(), poll.body!!.utf8(), body)) {
            assertFalse(sent.contains("client_secret")); assertFalse(sent.contains("redirect_uri"))
        }
    }

    @Test fun everyDocumentedPollAnswerHasItsOwnOutcome() = server { server, api ->
        val code = DeviceCode(random(), "FICTIONAL", "https://microsoft.com/devicelogin", 900, 5)
        for ((error, expected) in listOf("authorization_pending" to Poll.Pending, "slow_down" to Poll.SlowDown,
            "authorization_declined" to Poll.Denied, "access_denied" to Poll.Denied, "expired_token" to Poll.Expired)) {
            server.enqueue(oauthError(error))
            assertEquals(error, expected, api.poll(code))
        }
        for ((error, expected) in listOf("invalid_client" to ProviderAuthError.CONFIGURATION,
            "unauthorized_client" to ProviderAuthError.CONFIGURATION, "bad_verification_code" to ProviderAuthError.INVALID_RESPONSE,
            "invalid_grant" to ProviderAuthError.REAUTH_REQUIRED, "temporarily_unavailable" to ProviderAuthError.NETWORK)) {
            server.enqueue(oauthError(error, if (error == "invalid_client") 401 else 400))
            assertEquals(error, expected, failure { api.poll(code) })
        }
        for ((status, expected) in listOf(429 to ProviderAuthError.QUOTA, 503 to ProviderAuthError.NETWORK,
            408 to ProviderAuthError.TIMEOUT, 302 to ProviderAuthError.INVALID_RESPONSE, 400 to ProviderAuthError.INVALID_RESPONSE)) {
            // OkHttp itself repeats a 408 once.
            repeat(if (status == 408) 2 else 1) { server.enqueue(reply("{}", status)) }
            assertEquals("$status", expected, failure { api.poll(code) })
        }
        server.enqueue(reply("<html>"))
        assertEquals(ProviderAuthError.INVALID_RESPONSE, failure { api.poll(code) })
        server.enqueue(oauthError("invalid_client", 401))
        assertEquals(ProviderAuthError.CONFIGURATION, failure { api.start() })
    }

    @Test fun onlyMicrosoftSignInPagesAreShownOnTheTv() = server { server, api ->
        for (url in listOf("https://microsoft.com/devicelogin", "https://www.microsoft.com/link",
            "https://login.microsoftonline.com/common/oauth2/deviceauth")) {
            server.enqueue(challenge(url))
            assertEquals(url, api.start().verificationUrl)
        }
        for (url in listOf("http://microsoft.com/devicelogin", "https://microsoft.com.example.org/device",
            "https://microsoft.com@example.org/", "https://evilmicrosoft.com/", "https://microsoft.com:8443/")) {
            server.enqueue(challenge(url))
            assertEquals(url, ProviderAuthError.INVALID_RESPONSE, failure { api.start() })
        }
    }

    @Test fun grantedScopeMustStillAllowTheAppFolder() = server { server, api ->
        val code = DeviceCode(random(), "FICTIONAL", "https://microsoft.com/devicelogin", 900, 5)
        server.enqueue(granted(scope = "https://graph.microsoft.com/files.readwrite.appfolder profile"))
        assertTrue(api.poll(code) is Poll.Granted)
        server.enqueue(granted(scope = "User.Read profile openid"))
        assertEquals(ProviderAuthError.REAUTH_REQUIRED, failure { api.poll(code) })
    }

    @Test fun unconfiguredBuildSendsNothing() = server { server, _ ->
        val api = MicrosoftDeviceOAuth(OkHttpClient(), "", api = server.url("/"))
        assertEquals(ProviderAuthError.CONFIGURATION, failure { api.start() })
        val provider = OneDriveProvider(OkHttpClient(), "", MemoryVault(), authority = server.url("/"), graph = server.url("/"))
        assertFalse(provider.configured)
        assertEquals(ProviderAuthPhase.CONFIGURATION_REQUIRED, provider.state.value.phase)
        provider.authorize()
        assertEquals(0, server.requestCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun sessionPacesPollingThenStoresTheGrantWithoutExposingIt() = runTest {
        val access = random(); val refresh = random(); val device = random()
        val sleeps = mutableListOf<Long>(); val vault = MemoryVault()
        MockWebServer().use { server ->
            server.start()
            server.enqueue(challenge(code = device))
            server.enqueue(oauthError("authorization_pending"))
            server.enqueue(oauthError("slow_down"))
            server.enqueue(granted(access, refresh))
            val api = MicrosoftDeviceOAuth(OkHttpClient(), clientId, io = Dispatchers.Unconfined, api = server.url("/"))
            var now = 0L
            val session = DeviceAuthSession(api, vault, clientId, clock = { now }, elapsed = { now }, sleep = { sleeps += it; now += it })
            session.authorize()
            assertEquals(ProviderAuthPhase.AUTHORIZED, session.state.value.phase)
        }
        assertEquals(listOf(5000L, 5000L, 10_000L), sleeps)
        val grant = checkNotNull(vault.grant)
        assertEquals(access, grant.accessToken); assertEquals(refresh, grant.refreshToken)
        for (text in listOf(grant.toString(), Tokens(access, refresh, 1).toString(),
            DeviceCode(device, "FICTIONAL", "u", 1, 1).toString(), ProviderAuthState(ProviderAuthPhase.WAITING, "FICTIONAL").toString())) {
            for (secret in listOf(access, refresh, device, "FICTIONAL")) assertFalse(text, text.contains(secret))
        }
    }

    @Test fun refreshRotatesTheStoredTokenAndARevokedConsentAsksForSignIn() = server { server, api ->
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "old-access", "old-refresh", 0))
        val session = DeviceAuthSession(api, vault, clientId, clock = { 1_000 })
        val token = session.tokenFor("credential")
        val access = random(); val refresh = random()
        server.enqueue(granted(access, refresh))
        assertEquals(access, token.current())
        assertTrue(server.next().body!!.utf8().contains("refresh_token=old-refresh"))
        assertEquals(refresh, vault.grant!!.refreshToken)
        // The user removed the app from the Microsoft account.
        server.enqueue(oauthError("invalid_grant"))
        assertEquals(ProviderAuthError.REAUTH_REQUIRED, failure { token.rejected(access) })
        assertTrue(vault.grant!!.reauthRequired)
        assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, session.state.value.phase)
        assertNull(session.credentialId())
    }

    @Test fun signOutForgetsThisTvOnlyAndKillsTheOldCapability() = server { server, _ ->
        val vault = MemoryVault(OAuthGrant(clientId, "credential", "access", "refresh", Long.MAX_VALUE))
        val provider = OneDriveProvider(OkHttpClient(), clientId, vault, authority = server.url("/"), graph = server.url("/v1.0/"))
        provider.restore()
        assertEquals("credential", provider.credentialId())
        val destination = provider.destination("credential")
        provider.signOut()
        assertNull(vault.grant)
        assertEquals(ProviderAuthPhase.SIGNED_OUT, provider.state.value.phase)
        val error = try { destination.inspect(); null } catch (e: SyncFailure) { e.reason }
        assertEquals(SyncError.AUTHORIZATION, error)
        assertEquals("no revocation request and no Graph call", 0, server.requestCount)
    }

    @Test fun vaultRoundTripsAndNeverTreatsDamageAsSignedOut() = runBlocking {
        val file = MemoryFile()
        val vault = OneDriveTokenVault(file)
        assertNull(vault.load())
        vault.save(OAuthGrant(clientId, "credential", "access", "refresh", 5))
        assertEquals("refresh", vault.load()!!.refreshToken)
        for (damaged in listOf("{", file.value!!.replace("\"format\":1", "\"format\":2"), file.value!!.replace("refresh\"", "\""))) {
            file.value = damaged
            assertEquals(damaged.take(1), ProviderAuthError.STORAGE, failure { vault.load() })
        }
        vault.clear()
        assertNull(file.value)
    }
}

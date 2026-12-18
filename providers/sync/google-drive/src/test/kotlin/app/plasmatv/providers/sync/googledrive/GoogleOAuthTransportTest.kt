package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.core.sync.*

import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import mockwebserver3.MockWebServer
import mockwebserver3.MockResponse
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class GoogleOAuthTransportTest {
    private fun random() = UUID.randomUUID().toString()
    /** Google does not accept a pre-filled code (checked on a phone 2026-11-23): only Google's own complete URL is used. */
    @Test fun qrUsesOnlyCompleteVerificationUrlsFromGoogle() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleDeviceOAuth(OkHttpClient(), random(), random(), api = server.url("/"))
            val plain = "https://www.google.com/device"
            val complete = "https://accounts.google.com/device?user_code=TEST"
            for (candidate in listOf(null, complete, "https://example.com/device", "https://google.com@example.com/")) {
                server.enqueue(MockResponse.Builder().body(buildJsonObject {
                    put("device_code", random()); put("user_code", "TEST"); put("verification_url", plain); put("expires_in", 60)
                    candidate?.let { put("verification_uri_complete", it) }
                }.toString()).build())
                val code = api.start()
                assertEquals(plain, code.verificationUrl)
                assertEquals(candidate?.takeIf { it == complete }, code.completeUrl)
            }
        }
    }
    @Test fun deviceFlowHttpStatusesFormsAndRefreshAreOfficialProtocol() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val id = random(); val privateClientValue = random(); val code = random(); val access = random(); val refresh = random()
            val api = GoogleDeviceOAuth(OkHttpClient(), id, privateClientValue, api = server.url("/"))
            server.enqueue(MockResponse.Builder().body(buildJsonObject { put("device_code", code); put("user_code", "TEST CODE");
                put("verification_url", "https://www.google.com/device"); put("expires_in", 1800); put("interval", 5) }.toString()).build())
            val challenge = api.start(); val start = server.takeRequest()
            assertEquals("/device/code", start.url.encodedPath); assertNull(start.url.query)
            assertTrue(start.body!!.utf8().contains("scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fdrive.file"))
            for ((status, error, expected) in listOf(Triple(428, "authorization_pending", Poll.Pending),
                Triple(403, "slow_down", Poll.SlowDown), Triple(403, "access_denied", Poll.Denied),
                Triple(400, "expired_token", Poll.Expired))) {
                server.enqueue(MockResponse.Builder().code(status).body(buildJsonObject { put("error", error) }.toString()).build())
                assertEquals(expected, api.poll(challenge))
                val request = server.takeRequest(); assertNull(request.url.query)
                assertTrue(request.body!!.utf8().contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
            }
            server.enqueue(MockResponse.Builder().body(buildJsonObject { put("access_token", access); put("refresh_token", refresh); put("expires_in", 3600); put("token_type", "Bearer") }.toString()).build())
            val granted = api.poll(challenge) as Poll.Granted
            assertTrue(granted.tokens.accessToken == access); server.takeRequest()
            server.enqueue(MockResponse.Builder().body(buildJsonObject { put("access_token", random()); put("expires_in", 3600) }.toString()).build())
            assertNull(api.refresh(refresh).refreshToken)
            assertTrue(server.takeRequest().body!!.utf8().contains("grant_type=refresh_token"))
            server.enqueue(MockResponse.Builder().code(200).build()); api.revoke(refresh)
            assertEquals("/revoke", server.takeRequest().url.encodedPath)
        }
    }
    @Test fun invalidConfigurationQuotaMalformedAndRedirectsAreTypedWithoutSecrets() = runBlocking {
        MockWebServer().use { server ->
            server.start(); val secret = random(); val api = GoogleDeviceOAuth(OkHttpClient(), random(), secret, api = server.url("/"))
            for ((status, body, expected) in listOf(Triple(401, "{\"error\":\"invalid_client\"}", ProviderAuthError.CONFIGURATION),
                Triple(403, "{\"error_code\":\"rate_limit_exceeded\"}", ProviderAuthError.QUOTA), Triple(200, "invalid-json", ProviderAuthError.INVALID_RESPONSE),
                Triple(503, "", ProviderAuthError.NETWORK))) {
                server.enqueue(MockResponse.Builder().code(status).body(body).build())
                try { api.start(); fail() } catch (e: OAuthFailure) { assertEquals(expected, e.reason); assertFalse(e.toString().contains(secret)) }
                server.takeRequest()
            }
            server.enqueue(MockResponse.Builder().code(307).addHeader("Location", server.url("/must-not-follow")).build())
            try { api.start(); fail() } catch (e: OAuthFailure) { assertEquals(ProviderAuthError.INVALID_RESPONSE, e.reason) }
            server.takeRequest(); assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
            val absent = GoogleDeviceOAuth(OkHttpClient(), "", "", api = server.url("/"))
            try { absent.start(); fail() } catch (e: OAuthFailure) { assertEquals(ProviderAuthError.CONFIGURATION, e.reason) }
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }
    @Test fun refreshRejectionsRequireLoginButTransientFailuresKeepTheirCategory() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleDeviceOAuth(OkHttpClient(), random(), random(), api = server.url("/"))
            val refresh = random()
            for ((status, body, expected) in listOf(
                Triple(400, """{"error":"invalid_grant"}""", ProviderAuthError.REAUTH_REQUIRED),
                Triple(401, """{"error":"invalid_client"}""", ProviderAuthError.REAUTH_REQUIRED),
                Triple(400, "", ProviderAuthError.REAUTH_REQUIRED),
                Triple(403, """{"error":"rate_limit_exceeded"}""", ProviderAuthError.QUOTA),
                Triple(429, "", ProviderAuthError.QUOTA),
                Triple(503, "", ProviderAuthError.NETWORK),
                Triple(200, "invalid-json", ProviderAuthError.INVALID_RESPONSE),
            )) {
                server.enqueue(MockResponse.Builder().code(status).body(body).build())
                val failure = runCatching { api.refresh(refresh) }.exceptionOrNull() as? OAuthFailure
                assertEquals("refresh HTTP $status", expected, failure?.reason)
            }
        }
    }

    @Test fun cancellationClosesHttpWhileResponseBodyIsStalled() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("{").bodyDelay(30, TimeUnit.SECONDS).build())
            val api = GoogleDeviceOAuth(OkHttpClient(), random(), random(), api = server.url("/"))
            val job = launch { api.start() }
            withContext(Dispatchers.IO) { server.takeRequest() }
            delay(100)
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        }
    }
    @Test fun revokeRemainsPossibleAfterBuildClientConfigurationWasRemoved() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = GoogleDeviceOAuth(OkHttpClient(), "", "", api = server.url("/"))
            server.enqueue(MockResponse.Builder().code(200).build())
            api.revoke(random())
            val request = server.takeRequest()
            assertEquals("/revoke", request.url.encodedPath)
            assertFalse(request.body!!.utf8().contains("client_secret="))
        }
    }

}

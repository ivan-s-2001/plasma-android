package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.core.sync.*

import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.RecordedRequest
import mockwebserver3.MockWebServer
import mockwebserver3.MockResponse
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class GoogleRefreshIntegrationTest {
    @Test fun drive401UsesRealOAuthRefreshAndPersistsBeforeRetry() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val old = UUID.randomUUID().toString(); val fresh = UUID.randomUUID().toString(); val refresh = UUID.randomUUID().toString()
            var stored = OAuthGrant("client", "credential", old, refresh, Long.MAX_VALUE)
            val refreshes = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when(request.url.encodedPath) {
                    "/token" -> {
                        refreshes.incrementAndGet()
                        MockResponse.Builder().body(buildJsonObject { put("access_token", fresh); put("expires_in", 3600); put("token_type", "Bearer") }.toString()).build()
                    }
                    "/drive/v3/files/item" -> if (request.headers["Authorization"] == "Bearer $fresh") {
                        check(stored.accessToken == fresh)
                        MockResponse.Builder().body("encrypted bytes").build()
                    } else MockResponse.Builder().code(401).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
            val vault = object : TokenVault {
                override suspend fun load() = stored
                override suspend fun save(grant: OAuthGrant) { stored = grant }
                override suspend fun clear() = error("not expected")
            }
            val client = OkHttpClient()
            val session = DeviceAuthSession(GoogleDeviceOAuth(client, "client", UUID.randomUUID().toString(), api = server.url("/")), vault, "client")
            val drive = GoogleDriveStorage(client, session.tokenFor("credential"), api = server.url("/")).objects("group")
            assertEquals("encrypted bytes", drive.get("item").toString(Charsets.UTF_8))
            assertEquals(1, refreshes.get()); assertTrue(stored.refreshToken == refresh)
        }
    }
}

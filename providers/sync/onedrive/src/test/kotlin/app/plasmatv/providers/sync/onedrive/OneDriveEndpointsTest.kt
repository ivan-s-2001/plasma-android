package app.plasmatv.providers.sync.onedrive

import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/** The provider as the application builds it, with no address replaced. The interceptor answers: no network. */
class OneDriveEndpointsTest {
    private val sent = mutableListOf<String>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        sent += "${chain.request().method} ${url.scheme}://${url.host}${url.encodedPath}"
        val (code, body) = when {
            url.encodedPath.endsWith("/devicecode") -> 400 to """{"error":"invalid_client"}"""
            url.encodedPath.endsWith("/token") -> 200 to """{"token_type":"Bearer","expires_in":3600,"access_token":"fictional"}"""
            else -> 200 to """{"value":[]}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fictional")
            .body(body.toResponseBody()).build()
    }.build()

    @Test fun productionSignInUsesTheCommonAuthorityAndDataUsesGraph() = runBlocking {
        val vault = MemoryVault(OAuthGrant("client", "credential", "old", "refresh", 0))
        val provider = OneDriveProvider(client, "client", vault)
        provider.restore()
        provider.destination("credential").inspect()
        provider.signOut()
        provider.authorize()
        assertEquals(listOf(
            // `/common`: personal and work accounts alike; the expired grant is refreshed first.
            "POST https://login.microsoftonline.com/common/oauth2/v2.0/token",
            "GET https://graph.microsoft.com/v1.0/me/drive/special/approot:/b2-heads:/children",
            "POST https://login.microsoftonline.com/common/oauth2/v2.0/devicecode",
        ), sent)
    }
}

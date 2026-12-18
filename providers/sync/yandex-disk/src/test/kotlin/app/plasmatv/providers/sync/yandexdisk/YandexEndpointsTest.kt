package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/** The provider as the application builds it, with no address replaced. The interceptor answers: no network. */
class YandexEndpointsTest {
    private val sent = mutableListOf<String>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        sent += "${chain.request().method} ${url.scheme}://${url.host}${url.encodedPath}"
        val (code, body) = when (url.encodedPath) {
            "/device/code" -> 400 to """{"error":"invalid_client"}"""
            "/token" -> 200 to """{"token_type":"bearer","expires_in":3600,"access_token":"fictional"}"""
            "/revoke_token" -> 200 to """{"status":"ok"}"""
            else -> 200 to """{"_embedded":{"total":0,"items":[]}}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fictional")
            .body(body.toResponseBody()).build()
    }.build()

    @Test fun productionAddressesAreYandexOAuthAndDisk() = runBlocking {
        val vault = MemoryVault(OAuthGrant("client", "credential", "old", "refresh", 0))
        val provider = YandexDiskProvider(client, "client", "secret", vault, MemoryFile(), "Plasma TV")
        provider.restore()
        provider.destination("credential").inspect()
        provider.signOut()
        provider.authorize()
        assertEquals(listOf(
            "POST https://oauth.yandex.ru/token",
            "GET https://cloud-api.yandex.net/v1/disk/resources",
            "POST https://oauth.yandex.ru/revoke_token",
            "POST https://oauth.yandex.ru/device/code",
        ), sent)
    }
}

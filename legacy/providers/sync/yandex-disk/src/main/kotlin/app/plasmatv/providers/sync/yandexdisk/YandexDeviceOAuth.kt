package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import app.plasmatv.core.sync.syncJson
import app.plasmatv.providers.sync.objectstore.*
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Shown to the user in the Yandex account; the id stays the same for one installation. */
class YandexDevice(val id: String, val name: String)

/**
 * Yandex OAuth "code on the Yandex page" flow. https://yandex.ru/dev/id/doc/ru/codes/screen-code-oauth
 * The token endpoint refuses this application without its secret (checked live 2026-12-07). The token is bound
 * to a device id, which makes it revocable for this TV alone.
 * Redirects are disabled so credential form bodies cannot follow them.
 */
class YandexDeviceOAuth(
    client: OkHttpClient,
    private val clientId: String,
    private val clientSecret: String,
    private val device: suspend () -> YandexDevice,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = AUTHORITY.toHttpUrl(),
) : DeviceOAuthApi {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    override val configured get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    init {
        require((api.isHttps && api.host == "oauth.yandex.ru") ||
            (api.scheme == "http" && api.host in setOf("localhost", "127.0.0.1", "::1")))
        require(api.username.isEmpty() && api.password.isEmpty() && api.query == null)
    }

    private suspend fun post(path: String, fields: Map<String, String>): JsonObject {
        if (!configured) throw OAuthFailure(ProviderAuthError.CONFIGURATION)
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        try {
            return client.execute(Request.Builder().url(api.resolve(path)!!).post(body).build(), io) { r ->
                if (r.code == 429) throw OAuthFailure(ProviderAuthError.QUOTA)
                if (r.code in 500..599) throw OAuthFailure(ProviderAuthError.NETWORK)
                if (r.code == 408) throw OAuthFailure(ProviderAuthError.TIMEOUT)
                if (r.code in 300..399) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
                val json = syncJson.parseToJsonElement(r.readUtf8Limited(32_768)).jsonObject
                if (!r.isSuccessful && "error" !in json) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
                json
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SocketTimeoutException) { throw OAuthFailure(ProviderAuthError.TIMEOUT) }
        catch (_: IOException) { throw OAuthFailure(ProviderAuthError.NETWORK) }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
    }

    private val credentials get() = mapOf("client_id" to clientId, "client_secret" to clientSecret)

    override suspend fun start(): DeviceCode = parsed {
        if (!configured) throw OAuthFailure(ProviderAuthError.CONFIGURATION)
        val tv = device()
        val r = post("device/code", mapOf("client_id" to clientId, "device_id" to tv.id,
            "device_name" to tv.name.take(100), "scope" to SCOPE))
        error(r)?.let { fail(it) }
        val rawUrl = required(r, "verification_url")
        val url = rawUrl.toHttpUrl()
        // The documentation names oauth.yandex.ru/device; the live answer is ya.ru/device.
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            SIGN_IN_DOMAINS.none { url.host == it || url.host.endsWith(".$it") })
            throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        val interval = r["interval"]?.jsonPrimitive?.long ?: 5
        if (expiry !in 1..86_400 || interval !in 1..3600) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        DeviceCode(required(r, "device_code"), required(r, "user_code"), rawUrl, expiry, interval)
    }

    override suspend fun poll(code: DeviceCode): Poll = parsed {
        val r = post("token", mapOf("grant_type" to "device_code", "code" to code.deviceCode) + credentials)
        when (val error = error(r)) {
            null -> Poll.Granted(tokens(r))
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown
            "access_denied", "authorization_declined" -> Poll.Denied
            // Yandex reports a wrong or expired confirmation code as invalid_grant.
            "expired_token", "invalid_grant" -> Poll.Expired
            else -> fail(error)
        }
    }

    override suspend fun refresh(refreshToken: String): Tokens = parsed {
        val r = post("token", mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken) + credentials)
        error(r)?.let { fail(it) }
        tokens(r)
    }

    /** Works only for a token issued with a device id. An already invalid token is also a success. */
    override suspend fun revoke(token: String) = parsed {
        val r = post("revoke_token", mapOf("access_token" to token) + credentials)
        error(r)?.let { fail(it) }
        Unit
    }

    private fun error(r: JsonObject) = r["error"]?.jsonPrimitive?.content
    private fun fail(error: String): Nothing = throw OAuthFailure(when (error) {
        "invalid_client", "unauthorized_client", "invalid_scope", "unsupported_grant_type" -> ProviderAuthError.CONFIGURATION
        "invalid_grant" -> ProviderAuthError.REAUTH_REQUIRED
        "access_denied", "authorization_declined" -> ProviderAuthError.DENIED
        "expired_token" -> ProviderAuthError.EXPIRED
        else -> ProviderAuthError.INVALID_RESPONSE
    })
    private fun required(r: JsonObject, key: String) = r.getValue(key).jsonPrimitive.content.also {
        if (it.isBlank() || it.length > 16_384) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
    }
    private fun tokens(r: JsonObject): Tokens {
        if (r["token_type"]?.jsonPrimitive?.content?.equals("bearer", ignoreCase = true) == false) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        // scope is present only when fewer rights were granted than requested.
        if (r["scope"]?.jsonPrimitive?.content?.split(' ')?.contains(SCOPE) == false) throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        if (expiry < 1) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        // The refresh token dies together with the access token, so waiting for expiry would be too late:
        // refresh every three months, as Yandex recommends.
        return Tokens(required(r, "access_token"), r["refresh_token"]?.let { required(r, "refresh_token") },
            minOf(expiry, REFRESH_AFTER_S))
    }
    private suspend fun <T> parsed(block: suspend () -> T): T = try { block() }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
        catch (_: NoSuchElementException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }

    companion object {
        const val AUTHORITY = "https://oauth.yandex.ru/"
        const val SCOPE = "cloud_api:disk.app_folder"
        const val REFRESH_AFTER_S = 90L * 24 * 3600
        private val SIGN_IN_DOMAINS = listOf("ya.ru", "yandex.ru", "yandex.com")
    }
}

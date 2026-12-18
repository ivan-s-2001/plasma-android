package app.plasmatv.providers.sync.onedrive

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

/**
 * Microsoft identity platform v2 device authorization grant for a public client: no secret, no redirect URI.
 * https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code
 * Redirects are disabled so credential form bodies cannot follow them.
 */
class MicrosoftDeviceOAuth(
    client: OkHttpClient,
    private val clientId: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = AUTHORITY.toHttpUrl(),
) : DeviceOAuthApi {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    override val configured get() = clientId.isNotBlank()
    init {
        require((api.isHttps && api.host == "login.microsoftonline.com") ||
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
                val json = syncJson.parseToJsonElement(r.readUtf8Limited(65_536)).jsonObject
                if (!r.isSuccessful && "error" !in json) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
                json
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SocketTimeoutException) { throw OAuthFailure(ProviderAuthError.TIMEOUT) }
        catch (_: IOException) { throw OAuthFailure(ProviderAuthError.NETWORK) }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
    }

    override suspend fun start(): DeviceCode = parsed {
        val r = post("devicecode", mapOf("client_id" to clientId, "scope" to SCOPE))
        error(r)?.let { fail(it) }
        val rawUrl = required(r, "verification_uri")
        val url = rawUrl.toHttpUrl()
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            SIGN_IN_DOMAINS.none { url.host == it || url.host.endsWith(".$it") })
            throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        val interval = r["interval"]?.jsonPrimitive?.long ?: 5
        if (expiry !in 1..86_400 || interval !in 1..3600) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        // Microsoft does not support verification_uri_complete: the code is always typed on the phone.
        DeviceCode(required(r, "device_code"), required(r, "user_code"), rawUrl, expiry, interval)
    }

    override suspend fun poll(code: DeviceCode): Poll = parsed {
        val r = post("token", mapOf("client_id" to clientId, "device_code" to code.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
        when (val error = error(r)) {
            null -> Poll.Granted(tokens(r))
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown
            // Microsoft documents authorization_declined; access_denied is the RFC 8628 name.
            "authorization_declined", "access_denied" -> Poll.Denied
            "expired_token", "code_expired" -> Poll.Expired
            else -> fail(error)
        }
    }

    override suspend fun refresh(refreshToken: String): Tokens = parsed {
        val r = post("token", mapOf("client_id" to clientId, "refresh_token" to refreshToken,
            "grant_type" to "refresh_token", "scope" to SCOPE))
        error(r)?.let { fail(it) }
        tokens(r)
    }

    /** Only the error category is read: error_description carries request identifiers. */
    private fun error(r: JsonObject) = r["error"]?.jsonPrimitive?.content
    private fun fail(error: String): Nothing = throw OAuthFailure(when (error) {
        "invalid_client", "unauthorized_client", "invalid_scope", "unsupported_grant_type" -> ProviderAuthError.CONFIGURATION
        "invalid_grant", "interaction_required", "consent_required", "login_required" -> ProviderAuthError.REAUTH_REQUIRED
        "temporarily_unavailable", "server_error" -> ProviderAuthError.NETWORK
        "authorization_declined", "access_denied" -> ProviderAuthError.DENIED
        "expired_token" -> ProviderAuthError.EXPIRED
        else -> ProviderAuthError.INVALID_RESPONSE
    })
    private fun required(r: JsonObject, key: String) = r.getValue(key).jsonPrimitive.content.also {
        if (it.isBlank() || it.length > 16_384) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
    }
    private fun tokens(r: JsonObject): Tokens {
        if (r["token_type"]?.jsonPrimitive?.content?.equals("Bearer", ignoreCase = true) == false) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        // Scopes may come back with the Graph prefix and in any case; offline_access is not listed.
        val granted = r["scope"]?.jsonPrimitive?.content?.split(' ')
        if (granted != null && granted.none { it.substringAfterLast('/').equals(FILES_SCOPE, ignoreCase = true) })
            throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        if (expiry !in 1..86_400) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        return Tokens(required(r, "access_token"), r["refresh_token"]?.let { required(r, "refresh_token") }, expiry)
    }
    private suspend fun <T> parsed(block: suspend () -> T): T = try { block() }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
        catch (_: NoSuchElementException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }

    companion object {
        /** `/common`: work, school and personal Microsoft accounts. */
        const val AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0/"
        private const val FILES_SCOPE = "Files.ReadWrite.AppFolder"
        const val SCOPE = "$FILES_SCOPE User.Read offline_access"
        private val SIGN_IN_DOMAINS = listOf("microsoft.com", "microsoftonline.com", "live.com")
    }
}

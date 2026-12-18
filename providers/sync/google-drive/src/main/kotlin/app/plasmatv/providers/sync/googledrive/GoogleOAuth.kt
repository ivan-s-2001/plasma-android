package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*

import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Real Google TV/device REST flow. Redirects disabled so credential form bodies cannot follow redirects. */
class GoogleDeviceOAuth(
    client: OkHttpClient,
    private val clientId: String,
    private val clientSecret: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = "https://oauth2.googleapis.com/".toHttpUrl(),
) : DeviceOAuthApi {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    override val configured get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    init {
        require((api.isHttps && api.host == "oauth2.googleapis.com") ||
            (api.scheme == "http" && api.host in setOf("localhost", "127.0.0.1", "::1")))
        require(api.username.isEmpty() && api.password.isEmpty() && api.query == null)
    }
    private suspend fun post(path: String, fields: Map<String, String>, emptyAllowed: Boolean = false): JsonObject {
        if (!configured && path != "revoke") throw OAuthFailure(ProviderAuthError.CONFIGURATION)
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        try {
            return client.execute(Request.Builder().url(api.resolve(path)!!).post(body).build(), io) { r ->
                if (r.code == 429) throw OAuthFailure(ProviderAuthError.QUOTA)
                if (r.code in 500..599) throw OAuthFailure(ProviderAuthError.NETWORK)
                if (r.code == 408) throw OAuthFailure(ProviderAuthError.TIMEOUT)
                if (r.code in 300..399) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
                val raw = r.readUtf8Limited(32_768)
                if (fields["grant_type"] == "refresh_token" && r.code in 400..499) {
                    val reported = runCatching { error(syncJson.parseToJsonElement(raw).jsonObject) }.getOrNull()
                    throw OAuthFailure(if (reported == "rate_limit_exceeded") ProviderAuthError.QUOTA else ProviderAuthError.REAUTH_REQUIRED)
                }
                val json = if (raw.isBlank() && emptyAllowed && r.isSuccessful) buildJsonObject {} else syncJson.parseToJsonElement(raw).jsonObject
                if (!r.isSuccessful && "error" !in json && "error_code" !in json) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
                json
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SocketTimeoutException) { throw OAuthFailure(ProviderAuthError.TIMEOUT) }
        catch (_: IOException) { throw OAuthFailure(ProviderAuthError.NETWORK) }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
    }
    override suspend fun start(): DeviceCode = parsed {
        val r = post("device/code", mapOf("client_id" to clientId, "scope" to SCOPE))
        error(r)?.let { fail(it) }
        val rawUrl = required(r, "verification_url")
        val url = rawUrl.toHttpUrl()
        if (!url.isHttps || !(url.host == "google.com" || url.host.endsWith(".google.com")) || url.username.isNotEmpty() || url.password.isNotEmpty())
            throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        val interval = r["interval"]?.jsonPrimitive?.long ?: 5
        if (expiry !in 1..86_400 || interval !in 1..3600) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        val complete = (r["verification_uri_complete"] ?: r["verification_url_complete"])?.jsonPrimitive?.contentOrNull
        val trusted = complete?.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.port == 443 && (it.host == "google.com" || it.host.endsWith(".google.com")) &&
                it.username.isEmpty() && it.password.isEmpty()
        }
        val userCode = required(r, "user_code")
        // A user_code query parameter is shown pre-filled by Google, but checked on a real phone 2026-11-23: after
        // "Continue" (also when the account was chosen first) Google asks for the code again with an empty field.
        // Google requires typing the code, so the QR opens the address unchanged unless Google returns a complete URL.
        val prefilled = trusted?.toString()
        DeviceCode(required(r, "device_code"), userCode, rawUrl, expiry, interval, prefilled)
    }
    override suspend fun poll(code: DeviceCode): Poll = parsed {
        val r = post("token", mapOf("client_id" to clientId, "client_secret" to clientSecret,
            "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
        when (val error = error(r)) {
            null -> Poll.Granted(tokens(r))
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown
            "access_denied" -> Poll.Denied
            "expired_token" -> Poll.Expired
            else -> fail(error)
        }
    }
    override suspend fun refresh(refreshToken: String): Tokens = parsed {
        val r = post("token", mapOf("client_id" to clientId, "client_secret" to clientSecret,
            "refresh_token" to refreshToken, "grant_type" to "refresh_token"))
        error(r)?.let { fail(it) }
        tokens(r)
    }
    override suspend fun revoke(token: String) = parsed {
        val r = post("revoke", mapOf("token" to token), emptyAllowed = true)
        // A grant already revoked at Google is also disconnected successfully.
        error(r)?.let { if (it !in setOf("invalid_token", "invalid_grant")) fail(it) }
        Unit
    }
    private fun error(r: JsonObject) = (r["error"] ?: r["error_code"])?.jsonPrimitive?.content
    private fun fail(error: String): Nothing = throw OAuthFailure(when (error) {
        "invalid_client", "unauthorized_client", "invalid_scope", "unsupported_grant_type", "org_internal", "admin_policy_enforced" -> ProviderAuthError.CONFIGURATION
        "invalid_grant", "invalid_token" -> ProviderAuthError.REAUTH_REQUIRED
        "rate_limit_exceeded" -> ProviderAuthError.QUOTA
        "access_denied" -> ProviderAuthError.DENIED
        "expired_token" -> ProviderAuthError.EXPIRED
        else -> ProviderAuthError.INVALID_RESPONSE
    })
    private fun required(r: JsonObject, key: String) = r.getValue(key).jsonPrimitive.content.also {
        if (it.isBlank() || it.length > 16_384) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
    }
    private fun tokens(r: JsonObject): Tokens {
        if (r["token_type"]?.jsonPrimitive?.content?.equals("Bearer", ignoreCase = true) == false) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        if (r["scope"]?.jsonPrimitive?.content?.split(' ')?.contains(SCOPE) == false) throw OAuthFailure(ProviderAuthError.REAUTH_REQUIRED)
        val expiry = r.getValue("expires_in").jsonPrimitive.long
        if (expiry !in 1..86_400) throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE)
        return Tokens(required(r, "access_token"), r["refresh_token"]?.let { required(r, "refresh_token") }, expiry)
    }
    private suspend fun <T> parsed(block: suspend () -> T): T = try { block() }
        catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
        catch (_: NoSuchElementException) { throw OAuthFailure(ProviderAuthError.INVALID_RESPONSE) }
    companion object { const val SCOPE = "https://www.googleapis.com/auth/drive.file" }
}

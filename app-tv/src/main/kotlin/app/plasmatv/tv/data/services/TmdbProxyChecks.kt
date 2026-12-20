package app.plasmatv.tv.data.services

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.tv.data.permitsTmdbProbe
import app.plasmatv.tv.data.TmdbKind
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.FailoverTiming
import app.plasmatv.core.network.readUtf8Limited
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import app.plasmatv.providers.catalog.tmdb.tmdbApiClient
import app.plasmatv.providers.catalog.tmdb.tmdbAuthorization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * One light probe of one TMDB API host for «Настройки → Источники TMDB»: the same status vocabulary as
 * the JacRed screen ([ServerStatus]). The credential is attached only to the API host being probed,
 * never to an image host.
 */
object TmdbProxyChecks {
    suspend fun probe(client: OkHttpClient, base: HttpUrl, credential: String): ServerStatus {
        val url = base.newBuilder()
        if (base.pathSegments.lastOrNull() == "") url.removePathSegment(base.pathSegments.size - 1)
        url.addPathSegments("configuration")
        if (credential.isNotBlank() && !credential.startsWith("eyJ")) url.addQueryParameter("api_key", credential)
        val start = System.nanoTime()
        return try {
            val request = Request.Builder().url(url.build()).apply { tmdbAuthorization(credential) }.build()
            tmdbApiClient(client).execute(request, Dispatchers.IO) { response ->
                val ms = (System.nanoTime() - start) / 1_000_000
                when (response.code) {
                    200 -> {
                        val root = runCatching { Json.parseToJsonElement(response.readUtf8Limited(64 * 1024)) }.getOrNull() as? JsonObject
                        val images = root?.get("images") as? JsonObject
                        val imageBase = images?.get("base_url") as? JsonPrimitive
                        when {
                            imageBase?.content?.toHttpUrlOrNull() == null -> ServerStatus.Down
                            ms > 3_000 -> ServerStatus.Slow(ms)
                            else -> ServerStatus.Ok(ms)
                        }
                    }
                    401 -> ServerStatus.WrongKey
                    429 -> ServerStatus.RateLimited(FailoverTiming.pauseUntil(System.currentTimeMillis(),
                        response.header("Retry-After")?.toLongOrNull()))
                    else -> ServerStatus.Down
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Any failure of the probe (not only I/O) must end the check, never leave it hanging (206).
            ServerStatus.Down
        }
    }

    suspend fun probeImage(client: OkHttpClient, base: HttpUrl): ServerStatus {
        val url = (base.toString().trimEnd('/') + "/w342/pB8BM7pdSp6B6Ih7QZ4DrQ3PmJK.jpg").toHttpUrlOrNull()
            ?: return ServerStatus.Down
        val imageClient = tmdbApiClient(client)
        return try {
            imageClient.execute(Request.Builder().url(url).head().build(), Dispatchers.IO) { response ->
                if (response.isSuccessful && response.header("Content-Type")?.startsWith("image/") == true)
                    ServerStatus.Ok(response.receivedResponseAtMillis - response.sentRequestAtMillis)
                else ServerStatus.Down
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Any failure of the probe must end the check, never leave it hanging (206).
            ServerStatus.Down
        }
    }
}

/** A probe is a single request to the address in the form, with no fallback to an existing route. */
internal suspend fun AppContainer.checkTmdbSource(
    kind: TmdbKind,
    base: HttpUrl,
): ServerStatus {
    val settings = settings.current()
    if (!settings.permitsTmdbProbe(kind, base)) return ServerStatus.Down
    if (kind == TmdbKind.DATA) {
        val credential = tmdbCredentials.effective(settings.tmdbKey)
        if (credential.isBlank()) return ServerStatus.WrongKey
        return TmdbProxyChecks.probe(httpClient, base, credential)
    }
    return TmdbProxyChecks.probeImage(httpClient, base)
}

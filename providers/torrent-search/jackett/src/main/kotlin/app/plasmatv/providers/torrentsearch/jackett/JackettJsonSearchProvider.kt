package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.torrentsearch.*
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchProbeDetails
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.network.BodyTooLargeException
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchProvider
import app.plasmatv.core.model.source.TorrentSearchQuery
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * [TorrentSearchProvider] for the Jackett-style JSON API served by JacRed and Jackett.
 *
 * Timeouts come from the injected [OkHttpClient]; the caller owns the client. Cancelling the
 * calling coroutine cancels the HTTP call, including while the body is being read.
 */
class JackettJsonSearchProvider(
    private val config: SearchEndpointConfig,
    private val client: OkHttpClient,
    private val dialect: JackettDialect,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Instant = Instant::now,
) : SearchServerAdapter {

    override val id: ProviderId get() = config.id

    private val normalizer = JackettResultNormalizer(config.id, dialect)

    override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> {
        val response = get(searchUrl(query), JackettResponse.serializer())
        return withContext(ioDispatcher) { normalizer.normalize(response, clock()) }
    }

    /** A search response with an explicit Results array proves connectivity, even when empty. */
    override suspend fun probe(): SearchProbeResult {
        val started = System.nanoTime()
        val response = try {
            get(searchUrl(PROBE_QUERY), JackettResponse.serializer())
        } catch (e: TorrentSearchException) {
            return when (val error = e.error) {
                is TorrentSearchError.Unauthorized -> SearchProbeResult.WrongKey
                is TorrentSearchError.RateLimited -> SearchProbeResult.RateLimited(error.retryAfterSeconds)
                is TorrentSearchError.HttpError -> SearchProbeResult.HttpError(error.httpCode)
                is TorrentSearchError.InvalidResponse -> SearchProbeResult.BadFormat
                TorrentSearchError.Timeout -> SearchProbeResult.Timeout
                TorrentSearchError.Unreachable -> SearchProbeResult.NetworkError
                TorrentSearchError.NotConfigured -> throw e
            }
        }
        val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        val details = if (dialect.reportsServerDetails) {
            SearchProbeDetails(jackettVersion(), (response.indexers as? JsonArray)?.size)
        } else {
            SearchProbeDetails()
        }
        return SearchProbeResult.Ok(ms, details)
    }

    private suspend fun jackettVersion(): String? = withTimeoutOrNull(1_500L) {
        try {
            get(config.baseUrl.resolveApi("api/v2.0/server/config").build(), JackettServerInfo.serializer())
                .version?.takeIf(String::isNotBlank)
        } catch (_: TorrentSearchException) {
            // Some Jackett servers restrict the dashboard API even when search is available.
            null
        }
    }

    internal fun searchUrl(query: TorrentSearchQuery): HttpUrl {
        val url = config.baseUrl.resolveApi("api/v2.0/indexers/all/results")
        config.apiKey?.takeIf { it.isNotEmpty() }?.let { url.addQueryParameter("apikey", it) }
        url.addQueryParameter("Query", query.imdbId?.takeIf { it.startsWith("tt") } ?: query.title)
        dialect.addSearchParameters(url, query)
        return url.build()
    }

    private suspend fun <T> get(url: HttpUrl, strategy: DeserializationStrategy<T>): T {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        return try {
            client.execute(request, ioDispatcher) { decode(it, strategy) }
        } catch (e: BodyTooLargeException) {
            throw TorrentSearchException(TorrentSearchError.InvalidResponse("response too large"), e)
        } catch (e: IOException) {
            val error = if (e is InterruptedIOException) TorrentSearchError.Timeout else TorrentSearchError.Unreachable
            throw TorrentSearchException(error, e)
        }
    }

    private fun <T> decode(response: Response, strategy: DeserializationStrategy<T>): T {
        when (val code = response.code) {
            in 200..299 -> Unit
            401, 403 -> throw TorrentSearchException(TorrentSearchError.Unauthorized(code))
            429 -> throw TorrentSearchException(
                TorrentSearchError.RateLimited(retryAfterSeconds(response.header("Retry-After"))),
            )
            else -> throw TorrentSearchException(TorrentSearchError.HttpError(code))
        }
        val contentType = response.body.contentType()
        if (contentType != null && contentType.subtype != "json") {
            throw TorrentSearchException(TorrentSearchError.InvalidResponse("content type ${contentType.type}/${contentType.subtype}"))
        }
        val text = response.readUtf8Limited(MAX_BODY_BYTES)
        return try {
            json.decodeFromString(strategy, text)
        } catch (e: SerializationException) {
            throw TorrentSearchException(TorrentSearchError.InvalidResponse("malformed JSON"), e)
        } catch (e: IllegalArgumentException) {
            throw TorrentSearchException(TorrentSearchError.InvalidResponse("malformed JSON"), e)
        }
    }

    private fun retryAfterSeconds(header: String?): Long? {
        val value = header?.trim() ?: return null
        value.toLongOrNull()?.let { return it.takeIf { seconds -> seconds >= 0 } }
        return try {
            val retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            val delay = java.time.Duration.between(clock(), retryAt)
            if (delay.isNegative) 0L else delay.seconds + if (delay.nano > 0) 1 else 0
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private companion object {
        const val MAX_BODY_BYTES = 16L * 1024 * 1024
        val PROBE_QUERY = TorrentSearchQuery(title = "Plasma TV")

        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }
    }
}

/** Resolves an API path against the base URL while keeping any path prefix (`/jackett/`). */
internal fun HttpUrl.resolveApi(path: String): HttpUrl.Builder {
    val builder = newBuilder().query(null).fragment(null)
    // Drop a trailing empty segment so "https://host/prefix/" + "api/..." keeps "prefix".
    if (pathSegments.lastOrNull() == "") builder.removePathSegment(pathSegments.size - 1)
    return builder.addPathSegments(path)
}

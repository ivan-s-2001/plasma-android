package app.plasmatv.tv.data.services

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.core.network.FailoverTiming
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import coil3.intercept.Interceptor as CoilInterceptor
import coil3.request.CachePolicy
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Interceptor
import okhttp3.Response

/** Ordered image endpoints and bases recognized by this settings snapshot. */
internal data class TmdbImageRouting(
    val candidates: List<HttpUrl>,
    val known: List<HttpUrl>,
    val failover: Boolean,
    val sources: app.plasmatv.tv.data.TmdbSources? = null,
    val generation: Long = 0,
) {
    fun baseOf(url: HttpUrl): HttpUrl? =
        (candidates + (if (failover) emptyList() else known) + TmdbConfig.DEFAULT_IMAGE).firstOrNull {
            url.scheme == it.scheme && url.host == it.host && url.port == it.port &&
                url.encodedPath.startsWith(it.imagePrefix)
        } ?: if (!failover && "/t/p/" in url.encodedPath) {
            // A legacy URL can come from a previous manifest unavailable in this process.
            url.newBuilder().encodedPath(url.encodedPath.substringBeforeLast("/t/p/") + "/t/p/")
                .query(null).fragment(null).build()
        } else null

    fun bypassCache(url: HttpUrl): Boolean = !failover && baseOf(url) != null
}

/**
 * The card's image route: the last requested host, kept only while it belongs to the current
 * routing configuration. Comparison is by value, not by reference (206): the routing state is
 * recreated on every settings emission (a new generation for the same configuration) and a
 * reference check would discard the observation and leave the card stuck on «Проверяем…».
 */
internal fun tmdbImageRouteFrom(
    observation: Pair<TmdbImageRouting, HttpUrl>?,
    routing: TmdbImageRouting?,
    config: app.plasmatv.tv.data.TmdbSources,
): HttpUrl? = observation?.takeIf { (route, _) ->
    route.sources == config && route.candidates == routing?.candidates
}?.second

/** Coil looks in its caches before creating an OkHttp call. AUTO keeps its previous cache policy. */
internal class TmdbImageCachePolicy(
    private val routing: suspend () -> TmdbImageRouting,
) : CoilInterceptor {
    override suspend fun intercept(chain: CoilInterceptor.Chain): coil3.request.ImageResult {
        val data = chain.request.data
        val url = when (data) {
            is String -> data.toHttpUrlOrNull()
            is android.net.Uri -> data.toString().toHttpUrlOrNull()
            is coil3.Uri -> data.toString().toHttpUrlOrNull()
            else -> null
        }
        if (url == null || !routing().bypassCache(url)) return chain.proceed()
        val request = chain.request.newBuilder()
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
        return chain.withRequest(request).proceed()
    }
}

private val HttpUrl.imagePrefix: String get() = encodedPath.trimEnd('/') + "/"

/**
 * Routes Coil's TMDB images across the verified image bases. Other artwork uses its original URL.
 * The mode of owner 2026-12-20 decides the candidates: DIRECT and CHOSEN carry one host and never
 * fail over, AUTO keeps the JacRed-style switching. A URL of a base outside the candidates (a stale
 * mirror address) is rewritten to the mode's hosts, never fetched from its own host.
 */
internal class TmdbImageFailover(
    private val client: OkHttpClient,
    private val routing: () -> TmdbImageRouting,
) : Call.Factory {
    private val tmdbClient = client.newBuilder().followRedirects(false)
        .callTimeout(FailoverTiming.SEARCH_LIMIT_MS, TimeUnit.MILLISECONDS)
        .apply { interceptors().add(0, Interceptor(::route)) }
        .build()

    override fun newCall(request: Request): Call {
        val snapshot = routing()
        return if (snapshot.baseOf(request.url) != null) {
            tmdbClient.newCall(request)
        } else {
            client.newCall(request)
        }
    }

    private val mutableStatuses = MutableStateFlow<Map<HttpUrl, ServerStatus>>(emptyMap())
    val statuses = mutableStatuses.asStateFlow()
    private val usedRoute = MutableStateFlow<Pair<TmdbImageRouting, HttpUrl>?>(null)
    val lastRequestedRoute = usedRoute.asStateFlow()

    /** The settings screen records its active image probe here (206) so one route state serves the card and the image requests. */
    internal fun recordProbedRoute(routing: TmdbImageRouting, base: HttpUrl) {
        usedRoute.value = routing to base
    }

    private val pausedUntil = java.util.concurrent.ConcurrentHashMap<HttpUrl, Long>()

    private fun route(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val snapshot = routing()
        val bases = snapshot.candidates
        val url = request.url
        val originalBase = snapshot.baseOf(url) ?: throw IOException("TMDB image source changed")
        val path = url.encodedPath.removePrefix(originalBase.imagePrefix)
        val eligible = if (snapshot.failover) bases.filterNot { FailoverTiming.isPaused(pausedUntil[it], elapsedMs()) } else bases
        val timed = chain.withConnectTimeout(FailoverTiming.HOST_LIMIT_MS.toInt(), TimeUnit.MILLISECONDS)
            .withReadTimeout(FailoverTiming.HOST_LIMIT_MS.toInt(), TimeUnit.MILLISECONDS)
        val deadline = elapsedMs() + FailoverTiming.SEARCH_LIMIT_MS
        var last: IOException? = null
        for ((index, base) in eligible.withIndex()) {
            if (chain.call().isCanceled() || elapsedMs() >= deadline) break
            val nextUrl = base.newBuilder().encodedPath(base.imagePrefix + path).query(null).fragment(null).build()
            val started = elapsedMs()
            val nextRequest = request.newBuilder().url(nextUrl).removeHeader("Authorization").removeHeader("Cookie")
            if (base != originalBase) nextRequest.removeHeader("If-None-Match").removeHeader("If-Modified-Since")
            usedRoute.update { previous -> if (routing() === snapshot) snapshot to base else previous }
            val response = try {
                timed.proceed(nextRequest.build())
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                last = e
                failed(base, null)
                continue
            }
            if (response.isSuccessful || response.code == 304) {
                pausedUntil.remove(base)
                val duration = elapsedMs() - started
                val status = if (duration > 3_000) ServerStatus.Slow(duration) else ServerStatus.Ok(duration)
                mutableStatuses.update { it + (base to status) }
                return response
            }
            if (response.code != 404) failed(base, response)
            if (index == eligible.lastIndex) return response
            response.close()
        }
        throw last ?: IOException("TMDB image mirrors unavailable")
    }

    private fun failed(base: HttpUrl, response: Response?) {
        val rateLimited = response?.code == 429
        val retry = response?.header("Retry-After")?.toLongOrNull()
        pausedUntil[base] = FailoverTiming.pauseUntil(elapsedMs(), retry)
        val status = if (rateLimited) ServerStatus.RateLimited(FailoverTiming.pauseUntil(System.currentTimeMillis(), retry))
            else ServerStatus.Down
        mutableStatuses.update { it + (base to status) }
    }

    private fun elapsedMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}

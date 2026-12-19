package app.plasmatv.tv.data.services

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.core.network.FailoverTiming
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Interceptor
import okhttp3.Response

/** The image routing of one settings state: ordered candidates, every base ever seen, and whether failover is allowed. */
internal data class TmdbImageRouting(
    val candidates: List<HttpUrl>,
    val known: List<HttpUrl>,
    val failover: Boolean,
)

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
        .addInterceptor(::route).build()

    override fun newCall(request: Request): Call =
        (if (matches(request.url, DEFAULT_BASE) || routing().known.any { matches(request.url, it) }) tmdbClient else client)
            .newCall(request)

    private val mutableStatuses = MutableStateFlow<Map<HttpUrl, ServerStatus>>(emptyMap())
    val statuses = mutableStatuses.asStateFlow()
    private val pausedUntil = java.util.concurrent.ConcurrentHashMap<HttpUrl, Long>()

    private fun route(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val bases = routing().candidates
        val url = request.url
        val originalBase = bases.firstOrNull { matches(url, it) }
            ?: routing().known.firstOrNull { matches(url, it) }
            ?: DEFAULT_BASE.takeIf { matches(url, it) }
            ?: throw IOException("TMDB image source changed")
        val path = url.encodedPath.removePrefix(prefix(originalBase))
        val eligible = if (routing().failover) bases.filterNot { FailoverTiming.isPaused(pausedUntil[it], elapsedMs()) } else bases
        val timed = chain.withConnectTimeout(FailoverTiming.HOST_LIMIT_MS.toInt(), TimeUnit.MILLISECONDS)
            .withReadTimeout(FailoverTiming.HOST_LIMIT_MS.toInt(), TimeUnit.MILLISECONDS)
        val deadline = elapsedMs() + FailoverTiming.SEARCH_LIMIT_MS
        var last: IOException? = null
        for ((index, base) in eligible.withIndex()) {
            if (chain.call().isCanceled() || elapsedMs() >= deadline) break
            val nextUrl = base.newBuilder().encodedPath(prefix(base) + path).build()
            val started = elapsedMs()
            val nextRequest = request.newBuilder().url(nextUrl).removeHeader("Authorization").removeHeader("Cookie")
            if (base != originalBase) nextRequest.removeHeader("If-None-Match").removeHeader("If-Modified-Since")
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
    private fun prefix(base: HttpUrl) = base.encodedPath.trimEnd('/') + "/"

    private fun matches(url: HttpUrl, base: HttpUrl): Boolean =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
            url.encodedPath.startsWith(prefix(base))

    private companion object {
        val DEFAULT_BASE = app.plasmatv.providers.catalog.tmdb.TmdbConfig.DEFAULT_IMAGE
    }
}

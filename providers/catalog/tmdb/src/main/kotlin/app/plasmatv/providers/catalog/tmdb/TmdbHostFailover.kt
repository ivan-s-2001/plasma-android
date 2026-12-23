package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.network.FailoverTiming
import okhttp3.HttpUrl
import java.time.Clock

/**
 * Sequential host failover for TMDB mirrors, mirroring the JacRed switching rules via the shared
 * [FailoverTiming] (docs/32-search-plan.md): a failing host is paused for [FailoverTiming.PAUSE_MS],
 * a 429 may extend the pause by its Retry-After, and a legitimate per-item answer (404, 401) is not
 * failed over. The credential is only ever attached to the API host being tried, never an image host.
 */
class TmdbHostFailover(private val clock: Clock) {
    private val pausedUntil = java.util.concurrent.ConcurrentHashMap<HttpUrl, Long>()

    fun isPaused(host: HttpUrl): Boolean = FailoverTiming.isPaused(pausedUntil[host], clock.millis())

    fun recordSuccess(host: HttpUrl) {
        pausedUntil.remove(host)
    }

    fun recordFailure(host: HttpUrl, error: CatalogError) {
        pausedUntil[host] = FailoverTiming.pauseUntil(clock.millis(), (error as? CatalogError.RateLimited)?.retryAfterSeconds)
    }

    /** True when trying another host could help; a 404/401 is a legitimate answer, not a host failure. */
    fun shouldFailover(error: CatalogError): Boolean = when (error) {
        CatalogError.NotFound, CatalogError.Unauthorized, is CatalogError.SourceUnauthorized -> false
        else -> true
    }
}

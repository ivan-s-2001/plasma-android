package app.plasmatv.tv.data.services

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.core.network.FailoverTiming
import app.plasmatv.core.network.raceHosts
import app.plasmatv.tv.data.TmdbKind
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * Active determination of the current TMDB route for the settings card (206): the screen makes no
 * catalog requests, so a passive observation never fills the card. AUTO walks the candidates with
 * the same [raceHosts] the app's own requests use; DIRECT and CHOSEN probe their single host once.
 * The credential reaches only the API host being probed; image probes carry none.
 */
object TmdbRouteResolver {
    /**
     * The first responding host, or null when none answers within [timeoutMs] (the JacRed probe
     * budget). Cancellation propagates: leaving the screen must not keep probing.
     */
    suspend fun resolve(
        client: OkHttpClient,
        kind: TmdbKind,
        candidates: List<HttpUrl>,
        failover: Boolean,
        credential: String,
        timeoutMs: Long = FailoverTiming.HOST_LIMIT_MS,
    ): HttpUrl? {
        if (candidates.isEmpty()) return null
        val attempt: suspend (HttpUrl) -> ServerStatus = { base ->
            withTimeoutOrNull(timeoutMs) { probe(client, kind, base, credential) } ?: ServerStatus.Down
        }
        if (!failover) {
            val base = candidates.first()
            return base.takeIf { attempt(base).responds() }
        }
        val elapsed = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
        val winner = raceHosts(candidates, elapsed() + timeoutMs, elapsed,
            attempt = { base -> attempt(base) },
            accept = { _, status -> status.responds() })
        return winner?.first
    }

    private suspend fun probe(client: OkHttpClient, kind: TmdbKind, base: HttpUrl, credential: String): ServerStatus =
        if (kind == TmdbKind.DATA) TmdbProxyChecks.probe(client, base, credential)
        else TmdbProxyChecks.probeImage(client, base)

    private fun ServerStatus.responds(): Boolean = this is ServerStatus.Ok || this is ServerStatus.Slow
}

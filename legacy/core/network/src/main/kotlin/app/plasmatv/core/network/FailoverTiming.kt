package app.plasmatv.core.network

/**
 * Host-switching rules shared by every host failover, so the parameters live in one place and cannot
 * diverge (docs/32-search-plan.md «Правила переключения», research tmdb-proxies §6). Used by the JacRed
 * search coordinator and the TMDB mirror failover.
 */
object FailoverTiming {
    /** Start the next host in parallel after this delay (hedge). */
    const val HEDGE_DELAY_MS = 4_000L
    /** Per-host attempt limit. */
    const val HOST_LIMIT_MS = 10_000L
    /** Overall attempt limit across hosts. */
    const val SEARCH_LIMIT_MS = 20_000L
    /** Pause a failing host for this long; a 429 may extend it via Retry-After. */
    const val PAUSE_MS = 5 * 60_000L

    fun pauseUntil(nowMs: Long, retryAfterSeconds: Long? = null): Long {
        val available = Long.MAX_VALUE - nowMs.coerceAtLeast(0L)
        val retryMs = (retryAfterSeconds ?: 0).coerceIn(0L, available / 1_000L) * 1_000L
        return nowMs + maxOf(PAUSE_MS, retryMs).coerceAtMost(available)
    }

    fun isPaused(untilMs: Long?, nowMs: Long): Boolean = untilMs != null && untilMs > nowMs
}

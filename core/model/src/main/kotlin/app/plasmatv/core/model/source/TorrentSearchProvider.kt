package app.plasmatv.core.model.source

/** What to look for. Text fields are already localized by the caller; year narrows remakes. */
data class TorrentSearchQuery(
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val kind: Kind? = null,
    /** IMDb ID (`tt…`) when known; only some endpoints use it. */
    val imdbId: String? = null,
) {
    enum class Kind { MOVIE, SERIES }

    init {
        require(title.isNotBlank()) { "title must not be blank" }
    }
}

/**
 * Searches one configured endpoint.
 *
 * Contract:
 * - [search] is main-safe and cancellable: cancelling the coroutine cancels the HTTP call.
 * - An empty list means "the endpoint answered and found nothing". Every failure is a
 *   [TorrentSearchException]; network errors are never reported as an empty result.
 * - Results are de-duplicated by info-hash within one response.
 */
interface TorrentSearchProvider {
    val id: ProviderId

    suspend fun search(query: TorrentSearchQuery): List<SourceCandidate>
}

sealed interface TorrentSearchError {
    data object NotConfigured : TorrentSearchError

    /** 401/403: missing or wrong API key, or the endpoint requires login. */
    data class Unauthorized(val httpCode: Int) : TorrentSearchError

    /** 429; [retryAfterSeconds] from `Retry-After` when present. */
    data class RateLimited(val retryAfterSeconds: Long?) : TorrentSearchError

    /** Endpoint answered with an unexpected HTTP status (including 5xx and 404 for a wrong base URL). */
    data class HttpError(val httpCode: Int) : TorrentSearchError

    /** DNS, connection refused, TLS failure, connection reset. */
    data object Unreachable : TorrentSearchError

    data object Timeout : TorrentSearchError

    /** Body is not the expected API format (wrong URL, HTML error page, truncated JSON, too large). */
    data class InvalidResponse(val reason: String) : TorrentSearchError
}

/** Message never contains the request URL, so API keys cannot leak through it. */
class TorrentSearchException(val error: TorrentSearchError, cause: Throwable? = null) :
    Exception(error.toString(), cause)

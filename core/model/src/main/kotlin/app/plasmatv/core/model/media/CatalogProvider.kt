package app.plasmatv.core.model.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A row on the home screen / a browsable list, e.g. "Популярные фильмы". [genreId]: the row is made of this
 * provider genre ([Genre.id]); the app may order such rows by the user's taste (docs/18, 8.1).
 */
data class CatalogSection(val id: String, val title: String, val type: MediaType?, val genreId: String? = null)

/** Provider genre; [id] is opaque (TMDB numeric id as text). */
data class Genre(val id: String, val name: String)

/**
 * Provider subgenre of a genre: a curated collection inside [genreId] (ADR 006). [id] is opaque to
 * the app and valid within its [genreId]; the TMDB provider resolves it to its keyword id set.
 */
data class Subgenre(val id: String, val genreId: String, val name: String)

/** [FOR_YOU]: personal order built on the device (docs/29-recommendations.md); a provider treats it as [POPULAR]. */
enum class CatalogSort { FOR_YOU, POPULAR, RATING, NEWEST }

/**
 * Browse filter. Years are inclusive; [country] is ISO 3166-1 alpha-2 of the production/origin
 * country, or FOREIGN for the Lampa international selection. [minRating]: provider rating from this value (TMDB 0–10). [runtimeFrom]/[runtimeTo]:
 * minutes, inclusive; for series the episode runtime. [subgenreId] comes from [Subgenre.id] of the
 * same [genreId]; a provider that does not know it answers a contract error, never an empty page.
 */
data class CatalogFilter(
    val type: MediaType,
    val genreId: String? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val country: String? = null,
    val sort: CatalogSort = CatalogSort.POPULAR,
    val minRating: Double? = null,
    val runtimeFrom: Int? = null,
    val runtimeTo: Int? = null,
    val subgenreId: String? = null,
)

/**
 * [totalResults]: how many items the provider reports for the whole query; null when it does not say.
 * [refreshError]: an expired cached page and the transient error that prevented its refresh.
 * Callers can keep the items visible with a stale-data notice and retry this page.
 */
data class Page<T>(
    val items: List<T>,
    val page: Int,
    val totalPages: Int,
    val totalResults: Int? = null,
    val refreshError: CatalogError? = null,
    /** Some sources failed; the successful page remains a committed result, but with short freshness. */
    val partialError: CatalogError? = null,
) {
    val hasMore: Boolean get() = page < totalPages
}

/**
 * Observable state of a cached catalog entry.
 *
 * - [value]: last known successful answer, or null before the first load succeeds.
 * - [updatedAtMs]: cache clock timestamp when [value] was stored, or null when absent.
 * - [refreshing]: a load or background refresh for this key is currently running.
 * - [refreshError]: error of the latest failed attempt, kept separate from [value] so stale data stays visible.
 */
data class CatalogEntryState<out T>(
    val value: T? = null,
    val updatedAtMs: Long? = null,
    val refreshing: Boolean = false,
    val refreshError: CatalogError? = null,
)

/** Optional operations; details and search are always supported. */
enum class CatalogCapability { DISCOVER, GENRES, EPISODES, SUBGENRES, RUNTIME_FILTER }

/**
 * Metadata catalog (TMDB in R1). Main-safe, cancellable; failures are [CatalogException].
 * An empty page is a real empty result, never a masked error.
 */
interface CatalogProvider {
    /** Declared, cheap, no network. Operations outside the set may throw [CatalogError.Unsupported]. */
    val capabilities: Set<CatalogCapability> get() = emptySet()

    /** Home rows in display order. Cheap: no network. */
    fun homeSections(): List<CatalogSection> = emptyList()

    /** Optional late-bound rows (e.g. current popular actors) must not delay normal shelves. */
    suspend fun extraHomeSections(): List<CatalogSection> = emptyList()

    /**
     * Home section id whose pages serve [searchSuggestions] (e.g. `"trending"` for TMDB), or null
     * when [searchSuggestions] uses a separate endpoint. Caches share one key with [section].
     */
    val searchSuggestionsSectionId: String? get() = null

    suspend fun searchSuggestions(page: Int): Page<MediaSummary> = Page(emptyList(), page, 0)

    suspend fun section(sectionId: String, page: Int = 1): Page<MediaSummary> =
        throw CatalogException(CatalogError.Unsupported)

    suspend fun details(id: MediaId): MediaDetails

    /** Collection (franchise) details with its parts; throws [CatalogError.Unsupported] when unavailable. */
    suspend fun collection(collectionId: Long): MediaCollection =
        throw CatalogException(CatalogError.Unsupported)

    /** IMDb id (`tt…`) of [id], for ratings of other sources; null when the provider does not know it. Cheaper than [details]. */
    suspend fun imdbId(id: MediaId): String? = null

    suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> =
        throw CatalogException(CatalogError.Unsupported)

    /** Genres for a type, in provider order. */
    suspend fun genres(type: MediaType): List<Genre> = emptyList()

    /** Subgenres of a genre ([CatalogCapability.SUBGENRES]), in provider order; empty when the genre has none. */
    suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()

    /** Full catalog browse with filters; paged. */
    suspend fun discover(filter: CatalogFilter, page: Int = 1): Page<MediaSummary> =
        throw CatalogException(CatalogError.Unsupported)

    /** Movies and series by title; people and other results are dropped. Blank query → empty page. */
    suspend fun search(query: String, page: Int = 1): Page<MediaSummary>

    fun observeSection(sectionId: String, page: Int = 1): Flow<CatalogEntryState<Page<MediaSummary>>> =
        oneShotEntry { section(sectionId, page) }

    fun observeDiscover(filter: CatalogFilter, page: Int = 1): Flow<CatalogEntryState<Page<MediaSummary>>> =
        oneShotEntry { discover(filter, page) }

    fun observeSearch(query: String, page: Int = 1): Flow<CatalogEntryState<Page<MediaSummary>>> =
        oneShotEntry { search(query, page) }

    fun observeSearchSuggestions(page: Int = 1): Flow<CatalogEntryState<Page<MediaSummary>>> =
        oneShotEntry { searchSuggestions(page) }

    fun observeDetails(id: MediaId): Flow<CatalogEntryState<MediaDetails>> =
        oneShotEntry { details(id) }

    fun observeEpisodes(series: MediaId, season: Int): Flow<CatalogEntryState<List<EpisodeSummary>>> =
        oneShotEntry { episodes(series, season) }

    fun invalidateSection(sectionId: String, page: Int = 1) {}
    fun invalidateDiscover(filter: CatalogFilter, page: Int = 1) {}
    fun invalidateSearch(query: String, page: Int = 1) {}
    fun invalidateSearchSuggestions(page: Int = 1) {}
    fun invalidateDetails(id: MediaId) {}
    fun invalidateEpisodes(series: MediaId, season: Int) {}
}

private fun <T> oneShotEntry(load: suspend () -> T): Flow<CatalogEntryState<T>> = flow {
    emit(CatalogEntryState(refreshing = true))
    try {
        emit(CatalogEntryState(value = load(), refreshing = false))
    } catch (e: CancellationException) {
        throw e
    } catch (e: CatalogException) {
        emit(CatalogEntryState(refreshing = false, refreshError = e.error))
    }
}

/**
 * Optional [CatalogProvider] extension: [detailsWithoutCollection] returns the card with
 * [MediaDetails.collection] carrying its id and name (empty [MediaCollection.parts]), so a
 * caching wrapper can resolve [CatalogProvider.collection] under a single shared cache key.
 */
interface DeferredCollectionCatalog : CatalogProvider {
    suspend fun detailsWithoutCollection(id: MediaId): MediaDetails
}

sealed interface CatalogError {
    data object NotConfigured : CatalogError
    data object Unsupported : CatalogError
    data object Unauthorized : CatalogError
    /** Provider namespace only, never the credential or request URL. */
    data class SourceUnauthorized(val namespace: String) : CatalogError
    data object NotFound : CatalogError
    data class RateLimited(val retryAfterSeconds: Long?) : CatalogError
    data class HttpError(val httpCode: Int) : CatalogError
    data object Unreachable : CatalogError
    data object Timeout : CatalogError
    data class InvalidResponse(val reason: String) : CatalogError
}

/** Transient connectivity failures where keeping stale cached data visible is preferred over replacing it with an error screen. */
val CatalogError.isTransient: Boolean
    get() = this is CatalogError.Unreachable || this is CatalogError.Timeout

class CatalogException(val error: CatalogError, cause: Throwable? = null) : Exception(error.toString(), cause)

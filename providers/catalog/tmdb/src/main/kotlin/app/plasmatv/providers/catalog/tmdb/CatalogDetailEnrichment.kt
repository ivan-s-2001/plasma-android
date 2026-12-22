package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Optional metadata for an already opened card. No calls from home, search,
 * history, or airing refresh. The card's real provider remains its identity. */
class CatalogDetailEnrichment(
    private val tmdb: TmdbCatalogProvider?,
    private val kinopoisk: KinopoiskHomeProvider?,
) {
    data class Result(val details: MediaDetails, val verifiedCounterpart: MediaSummary? = null)

    suspend fun enrich(base: MediaDetails): Result = coroutineScope {
        val imdb = verifiedImdbId(base.imdbId ?: base.summary.externalImdbId)
        if (base.id.namespace == MediaId.KINOPOISK) {
            val people = async { optional { kinopoisk?.staff(base.id) }.orEmpty() }
            val other = async { optional { imdb?.let { tmdb?.detailsByImdb(base.id.type, it) } } }
            val tmdbDetails = other.await()
            // The documented KP similar response omits media type. Accept only
            // explicitly typed items; otherwise use verified TMDB recommendations.
            val nativeRelated = if (tmdbDetails?.recommendations.isNullOrEmpty())
                optional { kinopoisk?.similar(base.id) }.orEmpty() else emptyList()
            val merged = tmdbDetails?.let { merge(base, it) } ?: base
            Result(merged.copy(
                people = base.people.ifEmpty { people.await().ifEmpty { merged.people } },
                recommendations = merged.recommendations.ifEmpty { nativeRelated },
            ), tmdbDetails?.summary)
        } else if (base.id.namespace == MediaId.TMDB && imdb != null) {
            val kpTitle = optional { kinopoisk?.summaryByImdb(base.id.type, imdb) }
            Result(kpTitle?.let { base.copy(summary = mergeSummary(base.summary, it)) } ?: base, kpTitle)
        } else Result(base)
    }

    /** All optional failures are local. Parent cancellation still propagates. */
    private suspend fun <T> optional(block: suspend () -> T): T? = withTimeoutOrNull(4_000L) {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    companion object {
        /** Keep the original namespace, primary rating and all episode/season data.
         * TMDB recommendation cards retain their own real IDs. */
        internal fun merge(base: MediaDetails, other: MediaDetails): MediaDetails = base.copy(
            summary = mergeSummary(base.summary, other.summary),
            releaseDate = base.releaseDate ?: other.releaseDate,
            runtimeMinutes = base.runtimeMinutes ?: other.runtimeMinutes,
            tagline = base.tagline?.takeIf { it.isNotBlank() } ?: other.tagline,
            countries = base.countries.ifEmpty { other.countries },
            people = base.people.ifEmpty { other.people },
            recommendations = base.recommendations.ifEmpty { other.recommendations },
            studios = base.studios.ifEmpty { other.studios },
            ageRating = base.ageRating?.takeIf { it.isNotBlank() } ?: other.ageRating,
            originalLanguage = base.originalLanguage ?: other.originalLanguage,
            titleLogoUrl = base.titleLogoUrl ?: other.titleLogoUrl,
        )

        private fun mergeSummary(base: MediaSummary, other: MediaSummary): MediaSummary {
            val ratings = (base.additionalRatings + listOfNotNull(other.rating) + other.additionalRatings)
                .filterNot { it.source == base.rating?.source }.distinctBy { it.source }
            return base.copy(
                originalTitle = base.originalTitle ?: other.originalTitle,
                year = base.year ?: other.year,
                overview = base.overview?.takeIf { it.isNotBlank() } ?: other.overview,
                genres = base.genres.ifEmpty { other.genres },
                artwork = Artwork(base.artwork.posterUrl ?: other.artwork.posterUrl,
                    base.artwork.backdropUrl ?: other.artwork.backdropUrl),
                additionalRatings = ratings,
                releaseDate = base.releaseDate ?: other.releaseDate,
            )
        }
    }
}

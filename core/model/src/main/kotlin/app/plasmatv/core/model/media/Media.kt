package app.plasmatv.core.model.media

import java.time.LocalDate

/** Rating always carries its source; a TMDB score is never shown as IMDb. */
data class Rating(val source: String, val value: Double, val votes: Int?)

/** Image URLs already resolved to a size suitable for the TV layout; null when absent. */
data class Artwork(
    val posterUrl: String?,
    val backdropUrl: String?,
)

/** What a row/grid card needs. Localized fields come in the catalog language with original fallback. */
data class MediaSummary(
    val id: MediaId,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val overview: String?,
    val genres: List<String>,
    val rating: Rating?,
    val artwork: Artwork,
    val additionalRatings: List<Rating> = emptyList(),
    val externalImdbId: String? = null,
    val releaseDate: LocalDate? = null,
    /** Search-page aliases only; never used as persistent identity or to rewrite history. */
    val searchAliases: Set<MediaId> = emptySet(),
) {
    fun ratingFrom(source: String): Rating? =
        (listOfNotNull(rating) + additionalRatings).firstOrNull { it.source == source }
}

data class SeasonSummary(
    val number: Int,
    val name: String,
    val episodeCount: Int,
    val airDate: LocalDate?,
    val posterUrl: String?,
)

data class EpisodeSummary(
    val ref: EpisodeRef,
    val name: String,
    val overview: String?,
    val airDate: LocalDate?,
    val runtimeMinutes: Int?,
    val stillUrl: String?,
)

data class MediaPerson(val name: String, val role: String, val photoUrl: String?)
data class MediaCollection(val id: Long, val name: String, val parts: List<MediaSummary>)

data class MediaDetails(
    val summary: MediaSummary,
    val releaseDate: LocalDate?,
    /** Movie runtime or typical episode runtime. */
    val runtimeMinutes: Int?,
    val tagline: String?,
    val imdbId: String?,
    val countries: List<String>,
    /** Series only; empty for movies. Season 0 holds specials. */
    val seasons: List<SeasonSummary>,
    val people: List<MediaPerson> = emptyList(),
    val recommendations: List<MediaSummary> = emptyList(),
    val collection: MediaCollection? = null,
    /** Series only: the latest episode that has already aired (TMDB `last_episode_to_air`); null when unknown. */
    val lastAiredEpisode: EpisodeSummary? = null,
    val studios: List<String> = emptyList(),
    /** Certification for the catalog region, using the provider's label. */
    val ageRating: String? = null,
    /** Catalog language of the original audio, independent of the metadata localization. */
    val originalLanguage: String? = null,
    /** Transparent logo of the localized title (TMDB `images.logos`); null when the language has none, and the text title stands in (ДС 8.2, 8.7). */
    val titleLogoUrl: String? = null,
) {
    val id: MediaId get() = summary.id
}

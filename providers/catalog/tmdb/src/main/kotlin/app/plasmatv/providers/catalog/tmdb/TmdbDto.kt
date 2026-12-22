package app.plasmatv.providers.catalog.tmdb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class TmdbPage(
    val page: Int = 1,
    @SerialName("total_pages") val totalPages: Int = 1,
    @SerialName("total_results") val totalResults: Int? = null,
    val results: List<TmdbListItem> = emptyList(),
)

/** Item of movie, tv, trending or search lists; movies use title/release_date, tv name/first_air_date. */
@Serializable
internal data class TmdbListItem(
    val id: Long,
    val adult: Boolean = false,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val overview: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
)

@Serializable
internal data class TmdbFind(
    @SerialName("movie_results") val movies: List<TmdbListItem> = emptyList(),
    @SerialName("tv_results") val tv: List<TmdbListItem> = emptyList(),
)

@Serializable
internal data class TmdbGenre(val id: Int, val name: String)

@Serializable
internal data class TmdbGenreList(val genres: List<TmdbGenre> = emptyList())

@Serializable
internal data class TmdbExternalIds(@SerialName("imdb_id") val imdbId: String? = null)

@Serializable
internal data class TmdbCountry(@SerialName("iso_3166_1") val iso: String? = null, val name: String? = null)

@Serializable
internal data class TmdbSeason(
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    @SerialName("episode_count") val episodeCount: Int = 0,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
)

/** `/movie/{id}` and `/tv/{id}` with `append_to_response=external_ids`. */
@Serializable
internal data class TmdbDetails(
    val id: Long,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val overview: String? = null,
    val tagline: String? = null,
    val genres: List<TmdbGenre> = emptyList(),
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val credits: TmdbCredits? = null,
    val recommendations: TmdbPage? = null,
    @SerialName("belongs_to_collection") val collection: TmdbCollection? = null,
    val runtime: Int? = null,
    @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
    @SerialName("production_countries") val productionCountries: List<TmdbCountry> = emptyList(),
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
    @SerialName("production_companies") val productionCompanies: List<TmdbCompany> = emptyList(),
    @SerialName("release_dates") val releaseDates: TmdbReleaseDates? = null,
    @SerialName("content_ratings") val contentRatings: TmdbContentRatings? = null,
    val seasons: List<TmdbSeason> = emptyList(),
    @SerialName("last_episode_to_air") val lastEpisodeToAir: TmdbEpisode? = null,
    @SerialName("external_ids") val externalIds: TmdbExternalIds? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    val images: TmdbImages? = null,
)

/** `append_to_response=images`: transparent PNGs of the title name, one per language (ДС 8.2, 8.7). */
@Serializable
internal data class TmdbImages(@SerialName("logos") val logos: List<TmdbLogo> = emptyList())

@Serializable
internal data class TmdbLogo(
    @SerialName("file_path") val filePath: String? = null,
    @SerialName("iso_639_1") val language: String? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
)

@Serializable
internal data class TmdbEpisode(
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val runtime: Int? = null,
    @SerialName("still_path") val stillPath: String? = null,
)

@Serializable
internal data class TmdbSeasonDetails(val episodes: List<TmdbEpisode> = emptyList())

@Serializable
internal data class TmdbPerson(val name: String = "", val character: String? = null, val job: String? = null,
    @SerialName("profile_path") val profilePath: String? = null)
@Serializable
internal data class TmdbCredits(val cast: List<TmdbPerson> = emptyList(), val crew: List<TmdbPerson> = emptyList())
@Serializable
internal data class TmdbCollection(val id: Long, val name: String = "", val parts: List<TmdbListItem> = emptyList())


@Serializable
internal data class TmdbCompany(val name: String = "")

@Serializable
internal data class TmdbReleaseDates(val results: List<TmdbRegionalReleases> = emptyList())

@Serializable
internal data class TmdbRegionalReleases(
    @SerialName("iso_3166_1") val region: String = "",
    @SerialName("release_dates") val releases: List<TmdbCertification> = emptyList(),
)

@Serializable
internal data class TmdbCertification(val certification: String = "", val type: Int = 0)

@Serializable
internal data class TmdbContentRatings(val results: List<TmdbRegionalRating> = emptyList())

@Serializable
internal data class TmdbRegionalRating(
    @SerialName("iso_3166_1") val region: String = "",
    val rating: String = "",
)

/** Genre names as kept by [TmdbGenreStore]: id → name for movies and for series. */
@kotlinx.serialization.Serializable
internal data class StoredGenres(val movie: Map<Int, String> = emptyMap(), val tv: Map<Int, String> = emptyMap()) {
    fun toNames() = mapOf(app.plasmatv.core.model.media.MediaType.MOVIE to movie, app.plasmatv.core.model.media.MediaType.SERIES to tv)
    companion object {
        fun of(names: Map<app.plasmatv.core.model.media.MediaType, Map<Int, String>>) = StoredGenres(
            names[app.plasmatv.core.model.media.MediaType.MOVIE].orEmpty(), names[app.plasmatv.core.model.media.MediaType.SERIES].orEmpty())
    }
}


@Serializable
internal data class TmdbPopularPeople(val results: List<TmdbPopularPerson> = emptyList())

@Serializable
internal data class TmdbPopularPerson(val id: Long, val name: String = "", val adult: Boolean = false,
    val popularity: Double? = null, @SerialName("known_for_department") val knownForDepartment: String? = null,
    @SerialName("known_for") val knownFor: List<TmdbListItem> = emptyList())

@Serializable
internal data class TmdbCombinedCredits(val cast: List<TmdbListItem> = emptyList())

package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.MediaType
import java.time.LocalDate

/**
 * Compact native Home curation. The reference SURS v3 recipes are discover by TV network,
 * origin, animation studio and ranked genre/period, plus movie franchises.
 * See https://github.com/aviamovie/aviamovie.github.io/blob/main/v3/surs.js.
 *
 * LampaBox (https://github.com/notix3333/lampabox) imports public Letterboxd lists through
 * its worker. We borrow the idea of curated lists, but use TMDB metadata through the
 * configured catalog provider alone: no Letterboxd scraping, account or proxy.
 * The native classic-film and ranked animation shelves are inspired by LampaBox's
 * classic-beginners and animated-250 presets, not copies of those users' lists.
 * These rows describe production/network metadata, never regional streaming availability.
 * Fixed identities ensure a row's title, request and disk cache always refer to the same selection.
 */
internal object TmdbCuratedHome {
    /** Select a bounded cyclic slice daily. Stable IDs and original source order are retained. */
    fun <T> dailySelection(items: List<T>, count: Int, date: LocalDate): Set<T> {
        val n = items.size
        if (n <= count) return items.toSet()
        val offset = Math.floorMod(date.toEpochDay() * count, n.toLong()).toInt()
        return (0 until count).mapTo(linkedSetOf()) { items[(offset + it) % n] }
    }

    data class Discover(
        val id: String,
        val titleRu: String,
        val titleEn: String,
        val type: MediaType,
        val origin: String? = null,
        val params: Map<String, String>,
        val fiveYears: Boolean = false,
    )

    data class Franchise(val tmdbId: Long, val titleRu: String, val titleEn: String) {
        val sectionId = "franchise_$tmdbId"
        fun section(language: String) = CatalogSection(sectionId,
            if (language.startsWith("en")) titleEn else titleRu, MediaType.MOVIE)
    }

    private fun network(id: Int, ru: String, en: String) = Discover(
        "network_$id", ru, en, MediaType.SERIES,
        params = mapOf("with_networks" to id.toString(), "sort_by" to "popularity.desc"),
    )

    private fun country(id: String, ru: String, en: String) = Discover(
        "series_origin_$id", ru, en, MediaType.SERIES, origin = id,
        params = mapOf("sort_by" to "popularity.desc"),
    )

    private fun studio(id: Int, ru: String, en: String) = Discover(
        "animation_studio_$id", ru, en, MediaType.MOVIE,
        params = mapOf("with_companies" to id.toString(), "with_genres" to "16", "sort_by" to "popularity.desc"),
    )

    private fun ranked(id: String, ru: String, en: String, type: MediaType, genre: Int) = Discover(
        id, ru, en, type,
        params = mapOf("with_genres" to genre.toString(), "sort_by" to "vote_average.desc",
            "vote_count.gte" to "500"),
        fiveYears = true,
    )

    val discover = listOf(
        network(3827, "Сериалы Кинопоиска", "Kinopoisk series"),
        network(213, "Сериалы Netflix", "Netflix series"),
        network(2493, "Сериалы START", "START series"),
        network(49, "Сериалы HBO", "HBO series"),
        country("KR", "Южнокорейские сериалы", "South Korean series"),
        country("TR", "Турецкие сериалы", "Turkish series"),
        studio(3, "Мультфильмы Pixar", "Pixar animated films"),
        studio(10342, "Мультфильмы Studio Ghibli", "Studio Ghibli animated films"),
        ranked("ranked_thriller_5y", "Лучшие триллеры за 5 лет", "Top thrillers in the past five years", MediaType.MOVIE, 53),
        ranked("ranked_crime_tv_5y", "Лучшие криминальные сериалы за 5 лет", "Top crime series in the past five years", MediaType.SERIES, 80),
        Discover("curated_classics", "Киноклассика до 1980 года", "Film classics before 1980", MediaType.MOVIE,
            params = mapOf("primary_release_date.lte" to "1979-12-31", "sort_by" to "vote_average.desc",
                "vote_count.gte" to "500")),
        Discover("curated_feature_animation", "Лучшая полнометражная анимация", "Top feature-length animation", MediaType.MOVIE,
            params = mapOf("with_genres" to "16", "with_runtime.gte" to "60", "sort_by" to "vote_average.desc",
                "vote_count.gte" to "500")),
    )

    // TMDB collection IDs, not movie IDs; one collection request, not one title search per film.
    val franchises = listOf(
        Franchise(1241, "Гарри Поттер — все фильмы", "Harry Potter films"),
        Franchise(119, "Властелин колец — все фильмы", "The Lord of the Rings films"),
    )
}

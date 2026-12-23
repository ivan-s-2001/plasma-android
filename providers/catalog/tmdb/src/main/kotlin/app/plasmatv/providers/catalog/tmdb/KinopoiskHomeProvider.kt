package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import app.plasmatv.core.network.BodyTooLargeException
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Lampa kp_ru's Kinopoisk shelves, using the documented API and the owner's own key.
 * IDs stay in their own namespace: a Kinopoisk number is not a TMDB number.
 * No external plugin, shared key, proxy, or per-card network request on the storefront.
 */
class KinopoiskHomeProvider(
    private val credential: String,
    client: OkHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val english: Boolean = false,
    private val base: HttpUrl = "https://kinopoiskapiunofficial.tech/".toHttpUrl(),
) : CatalogProvider {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS).build()
    private val permits = Semaphore(2)
    private val cooldown = ProviderCooldown(clock)
    private val filterLock = Mutex()
    private var filters: Filters? = null
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    override val capabilities = setOf(CatalogCapability.DISCOVER, CatalogCapability.GENRES, CatalogCapability.EPISODES)
    override val searchSuggestionsSectionId = "kp_popular_movies"
    override suspend fun searchSuggestions(page: Int) = section(searchSuggestionsSectionId, page)
    override fun homeSections() = namedHomeSections(english)

    private fun title(vararg names: String?) = names.firstOrNull { !it.isNullOrBlank() }?.trim()
    private fun date(value: String?) = value?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
    private fun image(value: String?) = value?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString()
    private fun Film.summary(default: MediaType? = null): MediaSummary? {
        val id = kinopoiskId ?: filmId ?: return null
        if (id <= 0 || genres.any { it.genre.equals("для взрослых", true) }) return null
        val tv = type in setOf("TV_SERIES", "MINI_SERIES", "TV_SHOW")
        val mediaType = if (type.isNullOrBlank()) default ?: return null else if (tv) MediaType.SERIES else if (type == "FILM") MediaType.MOVIE else return null
        val name = if (english) title(nameEn, nameOriginal, nameRu) else title(nameRu, nameOriginal, nameEn)
        name ?: return null
        return MediaSummary(MediaId(NAMESPACE, mediaType, id.toString()), name,
            title(nameOriginal, nameEn)?.takeUnless { it == name }, year, title(description, shortDescription),
            genres.mapNotNull { it.genre }, ratingKinopoisk?.takeIf { it in 0.1..10.0 }?.let { Rating("Кинопоиск", it, ratingKinopoiskVoteCount) },
            Artwork(image(posterUrlPreview) ?: image(posterUrl), image(coverUrl)),
            additionalRatings = listOfNotNull(ratingImdb?.takeIf { it in 0.1..10.0 }?.let { Rating("IMDb", it, ratingImdbVoteCount) }),
            externalImdbId = verifiedImdbId(imdbId), releaseDate = date(premiereRu))
    }

    private suspend fun getFilters(): Filters = filterLock.withLock {
        filters ?: request<Filters>("api/v2.2/films/filters").also { filters = it }
    }

    private suspend fun countryIds(names: List<String>): List<Int> {
        val known = getFilters().countries
        return names.mapNotNull { name -> known.firstOrNull { it.country.equals(name, true) }?.id }.distinct()
    }

    private suspend fun films(page: Int, type: String? = null, country: Int? = null, fresh: Boolean = false,
                              minRating: Int? = null, keyword: String? = null, browse: CatalogFilter? = null, genre: Int? = null): Page<MediaSummary> {
        if (page > 20) return Page(emptyList(), page, 20)
        val thisYear = LocalDate.now(clock).year
        if (browse?.sort == CatalogSort.NEWEST && (browse.yearFrom ?: Int.MIN_VALUE) > thisYear) return Page(emptyList(), page, page)
        val data = request<Films>("api/v2.2/films") {
            addQueryParameter("page", page.coerceAtLeast(1).toString())
            addQueryParameter("order", when (browse?.sort) { CatalogSort.RATING -> "RATING"; CatalogSort.NEWEST -> "YEAR"; else -> "NUM_VOTE" })
            type?.let { addQueryParameter("type", it) }
            country?.let { addQueryParameter("countries", it.toString()) }
            if (fresh) {
                val year = LocalDate.now(clock).year
                addQueryParameter("yearFrom", (year - 1).toString())
                addQueryParameter("yearTo", year.toString())
            }
            minRating?.let { addQueryParameter("ratingFrom", it.toString()) }
            browse?.yearFrom?.let { addQueryParameter("yearFrom", it.toString()) }
            val yearTo = if (browse?.sort == CatalogSort.NEWEST) minOf(browse.yearTo ?: thisYear, thisYear) else browse?.yearTo
            yearTo?.let { addQueryParameter("yearTo", it.toString()) }
            browse?.minRating?.let { addQueryParameter("ratingFrom", it.toString()) }
            genre?.let { addQueryParameter("genres", it.toString()) }
            keyword?.let { addQueryParameter("keyword", it) }
        }
        val result = data.page(page, 20)
        return if (fresh || browse?.sort == CatalogSort.NEWEST) result.copy(items = result.items.filterNot {
            it.releaseStatus(LocalDate.now(clock)) == ReleaseStatus.UPCOMING
        }) else result
    }

    private fun Films.page(page: Int, cap: Int, default: MediaType? = null) =
        Page(items.mapNotNull { it.summary(default) }.distinctBy { it.id }, page,
            (totalPages ?: 1).coerceIn(1, cap), total?.takeIf { it >= 0 })

    /** Four source-country lists, interleaved by source position exactly as in kp_ru. */
    private suspend fun foreign(page: Int, type: String, browse: CatalogFilter? = null, genre: Int? = null): Page<MediaSummary> = supervisorScope {
        val ids = countryIds(listOf("США", "Великобритания", "Корея Южная", "Франция"))
        if (ids.isEmpty()) return@supervisorScope Page(emptyList(), page, page)
        val results = ids.map { id -> async {
            try { Result.success(films(page, type, id, fresh = browse == null, browse = browse, genre = genre)) }
            catch (e: CatalogException) { Result.failure(e) }
        } }.awaitAll()
        val ok = results.mapNotNull { it.getOrNull() }
        if (ok.isEmpty()) throw results.first().exceptionOrNull() ?: CatalogException(CatalogError.Unreachable)
        val cards = (0 until 20).flatMap { row -> ok.mapNotNull { it.items.getOrNull(row) } }.distinctBy { it.id }
        val error = results.firstNotNullOfOrNull { (it.exceptionOrNull() as? CatalogException)?.error }
        Page(cards, page, ok.maxOf { it.totalPages }, partialError = error)
    }

    override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
        val today = LocalDate.now(clock)
        return when (sectionId) {
            "kp_ru_movies", "kp_ru_series", "kp_ru_mini" -> {
                val ru = countryIds(listOf("Россия")).firstOrNull()
                    ?: return Page(emptyList(), page, page)
                val type = when (sectionId) { "kp_ru_movies" -> "FILM"; "kp_ru_series" -> "TV_SERIES"; else -> "MINI_SERIES" }
                films(page, type, ru, true)
            }
            "kp_foreign_movies" -> foreign(page, "FILM")
            "kp_foreign_series" -> foreign(page, "TV_SERIES")
            "kp_premieres" -> {
                if (page > 1) return Page(emptyList(), page, page)
                request<Films>("api/v2.2/films/premieres") {
                    addQueryParameter("year", today.year.toString())
                    addQueryParameter("month", today.month.name)
                }.page(1, 1, MediaType.MOVIE)
            }
            "kp_popular_movies" -> collectionPage("TOP_POPULAR_MOVIES", page, MediaType.MOVIE)
            "kp_popular_series" -> collectionPage("POPULAR_SERIES", page, MediaType.SERIES)
            "kp_year_best" -> films(page, fresh = true, minRating = 7)
            "kp_top_movies" -> collectionPage("TOP_250_MOVIES", page, MediaType.MOVIE)
            "kp_top_series" -> collectionPage("TOP_250_TV_SHOWS", page, MediaType.SERIES)
            else -> throw CatalogException(CatalogError.NotFound)
        }
    }

    private suspend fun collectionPage(type: String, page: Int, media: MediaType): Page<MediaSummary> {
        if (page > 50) return Page(emptyList(), page, 50)
        return request<Films>("api/v2.2/films/collections") {
            addQueryParameter("page", page.coerceAtLeast(1).toString()); addQueryParameter("type", type)
        }.page(page, 50, media)
    }

    private fun requireId(id: MediaId): String = id.value.takeIf { id.namespace == NAMESPACE && it.toLongOrNull()?.let { n -> n > 0 } == true }
        ?: throw CatalogException(CatalogError.NotFound)

    private suspend fun seasons(id: MediaId) = request<Seasons>("api/v2.2/films/${requireId(id)}/seasons").items
    private fun Season.episodes(id: MediaId): List<EpisodeSummary> =
        episodes.mapNotNull { e ->
            if (number < 0 || e.episodeNumber < 1) null else EpisodeSummary(EpisodeRef(id, number, e.episodeNumber),
                (if (english) title(e.nameEn, e.nameRu) else title(e.nameRu, e.nameEn)) ?: (if (english) "Episode " else "Серия ") + e.episodeNumber,
                e.synopsis, date(e.releaseDate), null, null)
        }.distinctBy { it.ref }.sortedBy { it.ref.episode }

    override suspend fun details(id: MediaId): MediaDetails = coroutineScope {
        val number = requireId(id)
        val film = request<Film>("api/v2.2/films/$number")
        val summary = film.summary(id.type)?.takeIf { it.id == id } ?: throw CatalogException(CatalogError.NotFound)
        val series = if (id.type == MediaType.SERIES) seasons(id) else emptyList()
        val today = LocalDate.now(clock)
        val all = series.flatMap { it.episodes(id) }
        MediaDetails(summary, date(film.premiereRu), film.filmLength?.takeIf { it > 0 }, film.slogan,
            verifiedImdbId(film.imdbId), film.countries.mapNotNull { it.country },
            series.filter { it.number >= 0 }.map { season ->
                val ep = season.episodes(id)
                SeasonSummary(season.number, if (english) "Season ${season.number}" else "Сезон ${season.number}", ep.size,
                    ep.mapNotNull { it.airDate }.minOrNull(), null)
            }, lastAiredEpisode = all.filter { it.airDate?.let { day -> day <= today } == true }.maxByOrNull { it.airDate!! },
            ageRating = film.ratingAgeLimits, titleLogoUrl = image(film.logoUrl))
    }

    override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> =
        seasons(series).firstOrNull { it.number == season }?.episodes(series).orEmpty()

    override suspend fun genres(type: MediaType): List<Genre> =
        getFilters().genres.mapNotNull { item ->
            val id = item.id ?: return@mapNotNull null
            val name = item.genre?.takeIf { it.isNotBlank() && it != "для взрослых" } ?: return@mapNotNull null
            Genre("kp:$id", name.replaceFirstChar { it.uppercase() })
        }.distinctBy { it.id }

    override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> =
        browseOrNull(filter, page, allowWorld = true) ?: throw CatalogException(CatalogError.Unsupported)

    /** In combined mode prefer KP for regional queries. Standalone KP also browses the entire world.
     * Native genre IDs are namespaced; translated TMDB IDs are only accepted when a mapping exists. */
    suspend fun browseOrNull(filter: CatalogFilter, page: Int, allowWorld: Boolean = false): Page<MediaSummary>? {
        if ((!allowWorld && filter.country == null) || filter.runtimeFrom != null || filter.runtimeTo != null || filter.subgenreId != null) return null
        val country = COUNTRY_NAMES[filter.country]
        if (country == null && filter.country != null && filter.country != "FOREIGN") return null
        val genre = filter.genreId?.let { id ->
            if (id.startsWith("kp:")) {
                val native = id.removePrefix("kp:").toIntOrNull() ?: return null
                getFilters().genres.firstOrNull { it.id == native && it.genre != "для взрослых" }?.id ?: return null
            } else {
                val names = GENRE_NAMES[id] ?: return null
                getFilters().genres.firstOrNull { it.genre in names }?.id ?: return null
            }
        }
        val type = if (filter.type == MediaType.MOVIE) "FILM" else "TV_SERIES"
        return when {
            filter.country == "FOREIGN" -> foreign(page, type, filter, genre)
            country == null -> films(page, type, browse = filter, genre = genre)
            else -> {
                val id = countryIds(listOf(country)).firstOrNull() ?: return null
                films(page, type, id, browse = filter, genre = genre)
            }
        }
    }

    override suspend fun imdbId(id: MediaId) = request<Film>("api/v2.2/films/${requireId(id)}").imdbId

    /** Exact IMDb lookup; never use title/year as an identity. */
    internal suspend fun summaryByImdb(type: MediaType, imdb: String): MediaSummary? {
        val known = verifiedImdbId(imdb) ?: return null
        val data = request<Films>("api/v2.2/films") { addQueryParameter("imdbId", known) }
        return data.items.mapNotNull { it.summary() }.filter {
            it.id.type == type && it.externalImdbId == known
        }.distinctBy { it.id }.singleOrNull()
    }

    /** Native staff request: only on opening a card. API documentation:
     * https://kinopoiskapiunofficial.tech/documentation/api/ */
    internal suspend fun staff(id: MediaId): List<MediaPerson> {
        val staff = request<List<Staff>>("api/v1/staff") { addQueryParameter("filmId", requireId(id)) }
        val order = listOf("DIRECTOR", "ACTOR", "WRITER", "COMPOSER", "OPERATOR")
        return staff.asSequence().filter { it.professionKey in order }
            .sortedBy { order.indexOf(it.professionKey) }.distinctBy { it.staffId }
            .mapNotNull { person ->
                val name = if (english) title(person.nameEn, person.nameRu) else title(person.nameRu, person.nameEn)
                name?.let {
                    val role = when (person.professionKey) {
                        "ACTOR" -> title(person.description) ?: if (english) "Actor" else "Актёр"
                        "DIRECTOR" -> if (english) "Director" else "Режиссёр"
                        "WRITER" -> if (english) "Writer" else "Сценарий"
                        "COMPOSER" -> if (english) "Composer" else "Композитор"
                        "OPERATOR" -> if (english) "Cinematographer" else "Оператор"
                        else -> ""
                    }
                    MediaPerson(it, role, image(person.posterUrl))
                }
            }.take(20).toList()
    }

    /** Similar-film entries don't reliably carry a media type. Skip unknown types
     * rather than guessing film/series and making an unsafe playback ID. */
    internal suspend fun similar(id: MediaId): List<MediaSummary> =
        request<SimilarFilms>("api/v2.2/films/${requireId(id)}/similars").items.asSequence()
            .mapNotNull { film -> film.summary() }.filter { it.id != id }
            .distinctBy { it.id }.take(20).toList()

    override suspend fun search(query: String, page: Int): Page<MediaSummary> =
        if (query.isBlank()) Page(emptyList(), page, page) else films(page, keyword = query.trim().take(100))

    private suspend inline fun <reified T> request(path: String, crossinline params: HttpUrl.Builder.() -> Unit = {}): T {
        if (credential.isBlank()) throw CatalogException(CatalogError.NotConfigured)
        if (credential.any { it !in ' '..'~' }) throw CatalogException(CatalogError.SourceUnauthorized(NAMESPACE))
        val url = base.newBuilder().addPathSegments(path).apply { params() }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").header("X-API-KEY", credential).build()
        return permits.withPermit { cooldown.run {
            try {
                http.execute(request, io) { response ->
                    when (val code = response.code) {
                        in 200..299 -> Unit
                        401, 403 -> throw CatalogException(CatalogError.SourceUnauthorized(NAMESPACE))
                        404 -> throw CatalogException(CatalogError.NotFound)
                        429 -> throw CatalogException(CatalogError.RateLimited(response.header("Retry-After")?.toLongOrNull()))
                        else -> throw CatalogException(CatalogError.HttpError(code))
                    }
                    json.decodeFromString<T>(response.readUtf8Limited(4L * 1024 * 1024))
                }
            } catch (_: SerializationException) { throw CatalogException(CatalogError.InvalidResponse("malformed Kinopoisk response")) }
            catch (_: BodyTooLargeException) { throw CatalogException(CatalogError.InvalidResponse("response too large")) }
            catch (e: IOException) { throw CatalogException(if (e is InterruptedIOException) CatalogError.Timeout else CatalogError.Unreachable) }
        } }
    }

    private data class Shelf(val id: String, val ru: String, val en: String, val type: MediaType?)
    companion object {
        const val NAMESPACE = MediaId.KINOPOISK
        private val COUNTRY_NAMES = mapOf("RU" to "Россия", "US" to "США", "GB" to "Великобритания", "FR" to "Франция",
            "KR" to "Корея Южная", "JP" to "Япония", "DE" to "Германия", "ES" to "Испания", "IT" to "Италия",
            "TR" to "Турция", "IN" to "Индия")
        private val GENRE_NAMES = mapOf(
            "28" to setOf("боевик"), "12" to setOf("приключения"), "16" to setOf("мультфильм"), "35" to setOf("комедия"),
            "80" to setOf("криминал"), "99" to setOf("документальный"), "18" to setOf("драма"),
            "10751" to setOf("семейный"), "14" to setOf("фэнтези"), "36" to setOf("история"),
            "27" to setOf("ужасы"), "10402" to setOf("музыка"), "9648" to setOf("детектив"),
            "10749" to setOf("мелодрама"), "878" to setOf("фантастика"), "53" to setOf("триллер"), "10752" to setOf("военный"),
            "37" to setOf("вестерн"), "10759" to setOf("боевик"), "10765" to setOf("фантастика","фэнтези"),
            "10762" to setOf("детский"), "10763" to setOf("новости"), "10767" to setOf("ток-шоу"),
        )
        internal fun namedHomeSections(english: Boolean) = SHELVES.map { (id, ru, en, type) ->
            CatalogSection(id, if (english) en else ru, type)
        }
        private val SHELVES = listOf(
            Shelf("kp_ru_movies", "Популярные российские фильмы за год", "Popular Russian movies this year", MediaType.MOVIE),
            Shelf("kp_ru_series", "Популярные российские сериалы за год", "Popular Russian series this year", MediaType.SERIES),
            Shelf("kp_ru_mini", "Популярные российские мини-сериалы за год", "Popular Russian miniseries this year", MediaType.SERIES),
            Shelf("kp_foreign_movies", "Популярные зарубежные фильмы за год", "Popular international movies this year", MediaType.MOVIE),
            Shelf("kp_foreign_series", "Популярные зарубежные сериалы за год", "Popular international series this year", MediaType.SERIES),
            Shelf("kp_premieres", "Премьеры этого месяца", "This month's premieres", MediaType.MOVIE),
            Shelf("kp_popular_movies", "Сейчас смотрят фильмы", "Popular movies now", MediaType.MOVIE),
            Shelf("kp_popular_series", "Сейчас смотрят сериалы", "Popular series now", MediaType.SERIES),
            Shelf("kp_year_best", "Лучшие за год (рейтинг 7+)", "Best this year (7+)", null),
            Shelf("kp_top_movies", "Топ фильмы", "Top movies", MediaType.MOVIE),
            Shelf("kp_top_series", "Топ сериалы", "Top series", MediaType.SERIES),
        )
    }

    @Serializable private data class Film(
        val kinopoiskId: Long? = null, val filmId: Long? = null, val type: String? = null, val nameRu: String? = null,
        val nameEn: String? = null, val nameOriginal: String? = null, val year: Int? = null,
        val posterUrl: String? = null, val posterUrlPreview: String? = null, val coverUrl: String? = null,
        val logoUrl: String? = null, val description: String? = null, val shortDescription: String? = null,
        val imdbId: String? = null, val ratingKinopoisk: Double? = null, val ratingKinopoiskVoteCount: Int? = null,
        val ratingImdb: Double? = null, val ratingImdbVoteCount: Int? = null,
        val filmLength: Int? = null, val slogan: String? = null, val ratingAgeLimits: String? = null, val premiereRu: String? = null,
        val countries: List<Country> = emptyList(), val genres: List<GenreName> = emptyList(),
    )
    @Serializable private data class Staff(val staffId: Long, val nameRu: String? = null, val nameEn: String? = null,
        val professionKey: String? = null, val description: String? = null, val posterUrl: String? = null)
    @Serializable private data class SimilarFilms(val items: List<Film> = emptyList())
    @Serializable private data class Country(val country: String? = null, val id: Int? = null)
    @Serializable private data class GenreName(val genre: String? = null, val id: Int? = null)
    @Serializable private data class Filters(val countries: List<Country> = emptyList(), val genres: List<GenreName> = emptyList())
    @Serializable private data class Films(val items: List<Film> = emptyList(), val total: Int? = null, val totalPages: Int? = null)
    @Serializable private data class Seasons(val items: List<Season> = emptyList())
    @Serializable private data class Season(val number: Int, val episodes: List<Episode> = emptyList())
    @Serializable private data class Episode(val episodeNumber: Int, val nameRu: String? = null,
        val nameEn: String? = null, val synopsis: String? = null, val releaseDate: String? = null)
}

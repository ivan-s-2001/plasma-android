package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.mergeSearchResults
import app.plasmatv.core.model.media.verifiedImdbId
import app.plasmatv.core.model.media.MediaPerson
import app.plasmatv.core.model.media.MediaCollection
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogSort
import app.plasmatv.core.model.media.Genre
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.DeferredCollectionCatalog
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.Rating
import app.plasmatv.core.model.media.ReleaseStatus
import app.plasmatv.core.model.media.releaseStatus
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.core.network.BodyTooLargeException
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.FailoverTiming
import app.plasmatv.core.network.raceHosts
import java.util.concurrent.TimeUnit
import app.plasmatv.core.network.readUtf8Limited
import java.io.IOException
import java.io.InterruptedIOException
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * How the requests of one TMDB kind (API or images) choose hosts (owner feedback 2026-12-20,
 * docs/32-search-plan.md): [AUTO] fails over across the candidates like JacRed, [DIRECT] uses only
 * the TMDB host and shows its error instead of switching to mirrors, [CHOSEN] uses exactly one host
 * with no failover.
 */
enum class TmdbSourceMode { AUTO, DIRECT, CHOSEN }

/**
 * TMDB endpoint settings. [credential] (v3 key or v4 token) is a secret, excluded from [toString].
 * API and image base URLs are separate ordered candidate lists (owner 2026-12-19), chosen per
 * [TmdbSourceMode] (owner 2026-12-20): in AUTO the user's custom API URL comes first, then the
 * manifest order (its first entry is the direct TMDB host), then the default host; images add the
 * user's custom image URL first and never take the API proxy host (research tmdb-proxies §9:
 * `apitmdb.*` does not serve `/t/p/`). DIRECT keeps only the TMDB host; CHOSEN keeps exactly the
 * chosen HTTPS endpoint while it belongs to the corresponding source list. The legacy single
 * [proxyUrl] migrates into the first API candidate. The key is only ever sent to an API host.
 */
class TmdbConfig(
    val credential: String,
    val language: String = "ru-RU",
    val region: String = DEFAULT_REGION,
    proxyUrl: String = "",
    private val apiHosts: List<HttpUrl> = emptyList(),
    private val imageHosts: List<HttpUrl> = emptyList(),
    val apiMode: TmdbSourceMode = TmdbSourceMode.AUTO,
    val imageMode: TmdbSourceMode = TmdbSourceMode.AUTO,
    imageUrl: String = "",
    val chosenApiHost: String = "",
    val chosenImageHost: String = "",
    /** Test seam: the host of DIRECT mode; production never overrides the real TMDB endpoint. */
    directApiHost: HttpUrl = DEFAULT_API,
    directImageHost: HttpUrl = DEFAULT_IMAGE,
    customDataUrls: List<String> = emptyList(),
    customImageUrls: List<String> = emptyList(),
) {
    /** Ordered API base candidates for [apiMode]. */
    val apiCandidates: List<HttpUrl>
    /** Ordered image base candidates for [imageMode]; the key never reaches them. */
    val imageCandidates: List<HttpUrl>

    val customApiBases: List<HttpUrl>
    val customImageBases: List<HttpUrl>
    val customApiBase: HttpUrl? get() = customApiBases.firstOrNull()
    val customImageBase: HttpUrl? get() = customImageBases.firstOrNull()

    init {
        val apiHostNames = apiHosts.map { it.host }.toSet() + DEFAULT_API.host
        customImageBases = (listOf(imageUrl) + customImageUrls).mapNotNull(::cleanBase)
            .filterNot { it.host in apiHostNames }.distinct()
        val imageHostNames = imageHosts.map { it.host }.toSet() + DEFAULT_IMAGE.host +
            customImageBases.map { it.host }
        customApiBases = (listOf(proxyUrl) + customDataUrls).mapNotNull(::cleanBase)
            .filterNot { it.host in imageHostNames }.map { normalizeApiBase(it) }.distinct()

        apiCandidates = when (apiMode) {
            TmdbSourceMode.DIRECT -> listOf(directApiHost)
            TmdbSourceMode.CHOSEN -> listOfNotNull(cleanBase(chosenApiHost)?.takeIf {
                it.host !in imageHostNames && (it == DEFAULT_API || it in customApiBases || it in apiHosts)
            })
            TmdbSourceMode.AUTO -> autoApi()
        }.distinct()
        imageCandidates = when (imageMode) {
            TmdbSourceMode.DIRECT -> listOf(directImageHost)
            TmdbSourceMode.CHOSEN -> listOfNotNull(cleanBase(chosenImageHost)?.takeIf {
                it.host !in apiHostNames && (it == DEFAULT_IMAGE || it in customImageBases || it in imageHosts)
            })
            TmdbSourceMode.AUTO -> autoImage()
        }.distinct()
    }

    /** The AUTO order, unchanged from before the modes (owner 2026-12-20): user proxy, manifest, default. */
    private fun autoApi(): List<HttpUrl> = buildList {
        addAll(customApiBases)
        addAll(apiHosts)
        if (isEmpty()) add(DEFAULT_API)
    }

    /** The AUTO image order: the custom image URL first, then the manifest hosts, then the default. */
    private fun autoImage(): List<HttpUrl> = buildList {
        addAll(customImageBases)
        addAll(imageHosts)
        if (isEmpty()) add(DEFAULT_IMAGE)
    }

    /** HTTPS only, no user info, query or fragment — the same cleaning for the proxy and the image URL. */
    private fun cleanBase(raw: String): HttpUrl? = raw.trim().takeIf { it.isNotEmpty() }
        ?.toHttpUrlOrNull()?.takeIf { it.isHttps }
        ?.newBuilder()?.username("")?.password("")?.query(null)?.fragment(null)?.build()

    /** The first API candidate: the host a request starts with before any failover. */
    val apiBaseUrl: HttpUrl get() = apiCandidates.first()
    val imageBaseUrl: HttpUrl get() = imageCandidates.first()

    /** v4 read access tokens are JWTs; v3 keys are 32 hex characters. */
    internal val isBearer: Boolean get() = credential.startsWith("eyJ")

    companion object {
        /** Region of the regional lists (now playing, popular, top); not a setting yet. */
        const val DEFAULT_REGION = "RU"
        val DEFAULT_API: HttpUrl = "https://api.themoviedb.org/3/".toHttpUrl()
        val DEFAULT_IMAGE: HttpUrl = "https://image.tmdb.org/t/p/".toHttpUrl()

        fun normalizeApiBase(url: HttpUrl): HttpUrl =
            if (url.pathSegments.lastOrNull { it.isNotEmpty() } == "3") {
                if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
            } else (url.toString().trimEnd('/') + "/3/").toHttpUrl()
    }

    override fun toString(): String =
        "TmdbConfig(apiMode=$apiMode, apiHosts=${apiCandidates.joinToString { it.host }}, imageMode=$imageMode, imageHosts=${imageCandidates.joinToString { it.host }}, language=$language, credential=<redacted>)"
}

/**
 * Both genre lists kept on the device: [read] gives the saved JSON and when it was saved (epoch ms), [write] replaces it.
 * Genre names change very rarely, and every row of the home screen needs them before its first card.
 */
interface TmdbGenreStore {
    suspend fun read(): Pair<String, Long>?
    suspend fun write(json: String, atMs: Long)
}

/** [CatalogProvider] over TMDB API v3. Genre names are cached per process after the first list request. */
class TmdbCatalogProvider(
    private val config: TmdbConfig,
    client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
    private val genreStore: TmdbGenreStore? = null,
    private val kinopoiskHome: KinopoiskHomeProvider? = null,
) : DeferredCollectionCatalog, RelatedTitlesSource, CollectionSource {

    override val capabilities = setOf(CatalogCapability.DISCOVER, CatalogCapability.GENRES, CatalogCapability.EPISODES, CatalogCapability.SUBGENRES, CatalogCapability.RUNTIME_FILTER)

    private val usedRoute = kotlinx.coroutines.flow.MutableStateFlow<HttpUrl?>(null)
    val lastRequestedRoute: kotlinx.coroutines.flow.StateFlow<HttpUrl?> = usedRoute

    /**
     * The settings screen records its active route probe here (206) so the card and the catalog share
     * one route state; a later catalog request overwrites it as usual.
     */
    fun recordProbedRoute(url: HttpUrl) {
        usedRoute.value = url
    }

    private val client = tmdbApiClient(client)
    private val genreLock = Mutex()
    private val failover = TmdbHostFailover(clock)
    private val cooldown = ProviderCooldown(clock)
    private val rankedBrowse = MixedBrowseWindows(clock)
    @Volatile private var genres: Map<MediaType, Map<Int, String>>? = null
    @Volatile private var optionalGenreRetryAtMs = 0L

    override fun homeSections(): List<CatalogSection> {
        // The small rotating slots keep every original Lampa recipe discoverable,
        // without assigning a new identity to an existing cached shelf.
        val today = LocalDate.now(clock)
        val genreIds = TmdbCuratedHome.dailySelection(GENRE_ROWS.map { "genre_${it.first}" }, 8, today)
        val keywordIds = TmdbCuratedHome.dailySelection(KEYWORD_ROWS.map { "keyword_${it.first}" }, 3, today)
        val sections = SECTIONS.filter { def ->
            val id = def.section.id
            id !in LEGACY_APPROXIMATIONS &&
                (!id.startsWith("genre_") || id in genreIds) &&
                (!id.startsWith("keyword_") || id in keywordIds)
        }
        fun local(definition: SectionDef): CatalogSection {
            val section = definition.section
            return if (!config.language.startsWith("en")) section
            else section.copy(title = ENGLISH_SECTION_TITLES[section.id] ?: section.title)
        }
        // Keep the regional rows and original Lampa charts. A compact, stable set
        // of SURS-style shelves replaces redundant keyword/genre shelves on Home;
        // the existing section definitions remain addressable and browse still has all genres.
        return sections.filter { it.section.id in FRESH_IDS }.map(::local) +
            (kinopoiskHome?.homeSections()?.filterNot { it.id in MATCHED_SHELVES.values }
                ?: KinopoiskHomeProvider.namedHomeSections(config.language.startsWith("en")).filter { it.id in KP_YEAR_FALLBACKS }) +
            sections.filterNot { it.section.id in FRESH_IDS }.map(::local) +
            TmdbCuratedHome.franchises.map { it.section(config.language) }
    }

    override suspend fun extraHomeSections(): List<CatalogSection> {
        val people = getWithFailover("person/popular", TmdbPopularPeople.serializer())
        return people.results.sortedBy { it.popularity ?: 0.0 }
            .filter { !it.adult && it.knownForDepartment.equals("Acting", true) && it.knownFor.isNotEmpty() && it.id > 0 && it.name.isNotBlank() }
            .take(10).map { CatalogSection("actor_${it.id}", it.name, MediaType.MOVIE) }
    }

    private suspend fun actorSection(id: Long, page: Int): Page<MediaSummary> {
        if (page > 1) return Page(emptyList(), page, page)
        val credits = getWithFailover("person/$id/combined_credits", TmdbCombinedCredits.serializer())
        val names = genreNames()[MediaType.MOVIE].orEmpty()
        val cards = credits.cast.filter { it.mediaType == "movie" && !it.adult && !it.backdropPath.isNullOrBlank() && (it.voteCount ?: 0) > 20 }
            .distinctBy { it.id }.sortedByDescending { parseDate(it.releaseDate) ?: LocalDate.MIN }
            .take(20).map { it.toSummary(MediaType.MOVIE, names) }
        return Page(cards.takeIf { it.size > 5 }.orEmpty(), 1, 1)
    }

    override val searchSuggestionsSectionId: String? get() = if (kinopoiskHome == null) "trending" else null

    override suspend fun searchSuggestions(page: Int) =
        try { section("trending", page) }
        catch (e: CatalogException) { kinopoiskHome?.searchSuggestions(page)?.copy(partialError = e.error) ?: throw e }

    override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
        val kp = kinopoiskHome
        val matching = MATCHED_SHELVES[sectionId]
        if (kp != null && matching != null)
            return combinedPage(page, { sectionTmdb(sectionId, page) }, { kp.section(matching, page) })
        // Preserve the exact KP ranking when it succeeds. When the source is unavailable,
        // the equivalent TMDB seasonal recipe keeps the same shelf usable.
        val fallback = KP_YEAR_FALLBACKS[sectionId]
        if (fallback != null) {
            if (kp == null) return sectionTmdb(fallback, page)
            try {
                return kp.section(sectionId, page)
            } catch (e: CatalogException) {
                return sectionTmdb(fallback, page).copy(partialError = e.error)
            }
        }
        return sectionTmdb(sectionId, page)
    }

    private suspend fun sectionTmdb(sectionId: String, page: Int): Page<MediaSummary> {
        TmdbCuratedHome.franchises.firstOrNull { it.sectionId == sectionId }?.let { franchise ->
            if (page > 1) return Page(emptyList(), page, 1)
            val collection = getWithFailover("collection/${franchise.tmdbId}", TmdbCollection.serializer())
            val items = collection.parts.asSequence()
                .filter { !it.adult && it.id > 0 && parseDate(it.releaseDate)?.let { date -> date <= LocalDate.now(clock) } == true }
                .distinctBy { it.id }.sortedBy { it.releaseDate }
                .map { it.toSummary(MediaType.MOVIE, emptyMap()) }.toList()
            return Page(items, 1, 1)
        }
        if (sectionId.startsWith("actor_")) return actorSection(sectionId.removePrefix("actor_").toLongOrNull()?.takeIf { it > 0 } ?: throw CatalogException(CatalogError.NotFound), page)
        if (sectionId.startsWith("kp_")) return kinopoiskHome?.section(sectionId, page)
            ?: throw CatalogException(CatalogError.NotConfigured)
        val def = SECTIONS.firstOrNull { it.section.id == sectionId }
            ?: throw CatalogException(CatalogError.NotFound)
        val (dto, names) = pageWithGenres(def.path) {
            addQueryParameter("page", page.coerceIn(1, MAX_TMDB_PAGES).toString())
            if (def.regional) addQueryParameter("region", config.region)
            def.params(this, LocalDate.now(clock), clock.zone.id)
            if (kinopoiskHome != null && def.section.id in FRESH_IDS) {
                val today = LocalDate.now(clock)
                if (def.section.type == MediaType.MOVIE) {
                    removeAllQueryParameters("primary_release_date.gte")
                    removeAllQueryParameters("primary_release_date.lte")
                    dateWindow("release_date", today.minusDays(if (def.section.id == "movie_ru_new") 90 else 60), today)
                } else setQueryParameter("air_date.gte", today.minusDays(14).toString())
            }
        }
        val items = dto.results.mapNotNull { item ->
            if (item.adult) return@mapNotNull null
            if (sectionId in FRESH_IDS && kinopoiskHome != null && item.posterPath.isNullOrBlank()) return@mapNotNull null
            val type = def.section.type ?: when (item.mediaType) {
                "movie" -> MediaType.MOVIE
                "tv" -> MediaType.SERIES
                else -> null // people in trending/all
            } ?: return@mapNotNull null
            item.toSummary(type, names[type].orEmpty()).takeUnless {
                sectionId in FRESH_IDS && it.releaseStatus(LocalDate.now(clock)) == ReleaseStatus.UPCOMING
            }
        }
        return Page(items, dto.page, dto.totalPages.coerceAtMost(if (kinopoiskHome != null && sectionId in FRESH_IDS) 20 else MAX_TMDB_PAGES))
    }

    /**
     * Light request for the recommendations of one title: page 1 of `/recommendations` (up to 20, most
     * relevant first), `/similar` when that is empty. No card data is requested (docs/29-recommendations.md).
     */
    override suspend fun related(id: MediaId): List<MediaSummary> {
        val tmdbId = requireTmdb(id)
        val names = genreNames()[id.type].orEmpty()
        suspend fun page(kind: String) = getWithFailover("${id.type.key}/$tmdbId/$kind", TmdbPage.serializer()) { addQueryParameter("page", "1") }
            .results.map { it.toSummary(id.type, names) }
        return page("recommendations").ifEmpty { page("similar") }
    }

    /** Collection of a movie: `belongs_to_collection` of the plain movie request, one request; series have none. */
    override suspend fun collectionIdOf(id: MediaId): Long? {
        if (id.type != MediaType.MOVIE) return null
        return getWithFailover("movie/${requireTmdb(id)}", TmdbDetails.serializer()).collection?.id
    }

    /** All films of a collection, one request. */
    override suspend fun collection(collectionId: Long): MediaCollection {
        val data = getWithFailover("collection/$collectionId", TmdbCollection.serializer())
        return MediaCollection(
            data.id,
            data.name,
            data.parts.map { it.toSummary(MediaType.MOVIE, emptyMap()) }.sortedBy { it.year ?: Int.MAX_VALUE },
        )
    }

    /** All films of a collection, one request. */
    override suspend fun partsOf(collectionId: Long): List<MediaId> =
        collection(collectionId).parts.map { it.id }

    override suspend fun imdbId(id: MediaId): String? {
        val tmdbId = requireTmdb(id)
        return getWithFailover("${id.type.key}/$tmdbId/external_ids", TmdbExternalIds.serializer()).imdbId?.takeIf { IMDB_ID.matches(it) }
    }

    /** TMDB's external-id lookup, followed by a typed detail response that must
     * independently identify the same IMDb title (no title/year heuristics). */
    internal suspend fun detailsByImdb(type: MediaType, imdb: String): MediaDetails? {
        val known = verifiedImdbId(imdb) ?: return null
        val match = getWithFailover("find/$known", TmdbFind.serializer()) {
            addQueryParameter("external_source", "imdb_id")
        }
        val candidates = if (type == MediaType.MOVIE) match.movies else match.tv
        val item = candidates.filter { it.id > 0 && !it.adult }.distinctBy { it.id }.singleOrNull()
            ?: return null
        val details = detailsInternal(MediaId.tmdb(type, item.id), resolveCollection = false)
        return details.takeIf { verifiedImdbId(it.imdbId) == known }
    }

    override suspend fun details(id: MediaId): MediaDetails = detailsInternal(id, resolveCollection = true)

    override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails = detailsInternal(id, resolveCollection = false)

    private suspend fun detailsInternal(id: MediaId, resolveCollection: Boolean): MediaDetails {
        val tmdbId = requireTmdb(id)
        val isSeries = id.type == MediaType.SERIES
        val ratings = if (isSeries) "content_ratings" else "release_dates"
        val d = getWithFailover("${id.type.key}/$tmdbId", TmdbDetails.serializer()) { addQueryParameter("append_to_response", "external_ids,credits,recommendations,$ratings,images") }
        if (d.id.toString() != tmdbId) throw CatalogException(CatalogError.InvalidResponse("mismatched detail id"))
        val knownImdbId = verifiedImdbId(d.externalIds?.imdbId ?: d.imdbId)
        val title = (if (isSeries) d.name else d.title).orEmpty()
        val original = if (isSeries) d.originalName else d.originalTitle
        val date = parseDate(if (isSeries) d.firstAirDate else d.releaseDate)
        val collection = d.collection?.let { reference ->
            if (!resolveCollection) MediaCollection(reference.id, reference.name, emptyList())
            else try {
                collection(reference.id)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: CatalogException) { MediaCollection(reference.id, reference.name, emptyList()) }
        }
        return MediaDetails(
            summary = MediaSummary(
                id = id,
                title = title.ifBlank { original.orEmpty() },
                originalTitle = original?.takeIf { it != title && it.isNotBlank() },
                year = date?.year,
                overview = d.overview?.takeIf { it.isNotBlank() },
                genres = d.genres.map { it.name.capitalized() },
                rating = rating(d.voteAverage, d.voteCount),
                artwork = Artwork(image(d.posterPath, POSTER), image(d.backdropPath, BACKDROP)),
                externalImdbId = knownImdbId,
                releaseDate = date,
            ),
            studios = d.productionCompanies.map { it.name.trim() }.filter(String::isNotEmpty).distinct(),
            ageRating = if (isSeries) {
                d.contentRatings?.results?.firstOrNull { it.region == config.region && it.rating.isNotBlank() }?.rating?.trim()
            } else {
                d.releaseDates?.results?.firstOrNull { it.region == config.region }?.releases
                    ?.filter { it.certification.isNotBlank() }
                    ?.minByOrNull { if (it.type == 3) 0 else 1 }?.certification?.trim()
            },
            releaseDate = date,
            originalLanguage = d.originalLanguage?.takeIf(String::isNotBlank),
            runtimeMinutes = d.runtime?.takeIf { it > 0 } ?: d.episodeRunTime.firstOrNull { it > 0 },
            tagline = d.tagline?.takeIf { it.isNotBlank() },
            imdbId = (d.externalIds?.imdbId ?: d.imdbId)?.takeIf { IMDB_ID.matches(it) },
            countries = d.productionCountries.mapNotNull { country ->
                country.iso?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.forLanguageTag(config.language)) }
                    ?.takeIf { it.isNotBlank() } ?: country.name
            }.ifEmpty { d.originCountry },
            people = d.credits?.let { c ->
                (c.crew.filter { it.job == "Director" } + c.cast + c.crew.filter { it.job in listOf("Writer", "Screenplay", "Original Music Composer", "Director of Photography") })
                    .distinctBy { it.name }.take(20).map { person ->
                        MediaPerson(person.name, person.character?.takeIf { it.isNotBlank() } ?: when(person.job) {
                            "Director" -> "Режиссёр"; "Writer", "Screenplay" -> "Сценарий"
                            "Original Music Composer" -> "Композитор"; "Director of Photography" -> "Оператор"; else -> person.job.orEmpty()
                        }, image(person.profilePath, POSTER))
                    }
            }.orEmpty(),
            recommendations = d.recommendations?.results?.map {
                val recGenres = genres?.get(id.type).orEmpty() + d.genres.associate { g -> g.id to g.name.capitalized() }
                it.toSummary(id.type, recGenres)
            }.orEmpty(),
            collection = collection,
            seasons = d.seasons.map {
                SeasonSummary(
                    number = it.seasonNumber,
                    name = it.name ?: if (config.language.startsWith("en")) "Season ${it.seasonNumber}" else "Сезон ${it.seasonNumber}",
                    episodeCount = it.episodeCount,
                    airDate = parseDate(it.airDate),
                    posterUrl = image(it.posterPath, POSTER),
                )
            },
            lastAiredEpisode = if (isSeries) d.lastEpisodeToAir?.toSummary(id) else null,
            titleLogoUrl = titleLogo(d.images),
        )
    }

    /** The logo of the catalog language with the most votes; null when the language has none (ДС 8.2, 8.7). */
    private fun titleLogo(images: TmdbImages?): String? {
        val language = config.language.substringBefore('-')
        return image(images?.logos?.filter { it.language.equals(language, ignoreCase = true) }
            ?.maxByOrNull { it.voteCount ?: 0 }?.filePath, LOGO)
    }

    override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
        val tmdbId = requireTmdb(series)
        require(series.type == MediaType.SERIES) { "not a series" }
        val dto = getWithFailover("tv/$tmdbId/season/$season", TmdbSeasonDetails.serializer())
        return dto.episodes.mapNotNull { it.toSummary(series) }
    }

    private fun TmdbEpisode.toSummary(series: MediaId): EpisodeSummary? {
        if (episodeNumber < 1 || seasonNumber < 0) return null
        return EpisodeSummary(
            ref = EpisodeRef(series, seasonNumber, episodeNumber),
            name = name?.takeIf { n -> n.isNotBlank() } ?: if (config.language.startsWith("en")) "Episode $episodeNumber" else "Серия $episodeNumber",
            overview = overview?.takeIf { o -> o.isNotBlank() },
            airDate = parseDate(airDate),
            runtimeMinutes = runtime?.takeIf { r -> r > 0 },
            stillUrl = image(stillPath, STILL),
        )
    }

    override suspend fun genres(type: MediaType): List<Genre> =
        try { genreNames()[type].orEmpty().map { (id, name) -> Genre(id.toString(), name) } }
        catch (e: CatalogException) { kinopoiskHome?.genres(type) ?: throw e }

    /** Built-in curated rows (no network); Russian by default, English (capitalized, like genre names) for an en* catalog language. */
    override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> {
        val genre = genreId.toIntOrNull() ?: return emptyList()
        val english = config.language.startsWith("en")
        return TmdbSubgenres.rows(type, genre).map { row ->
            Subgenre(row.id.toString(), genre.toString(), if (english) row.nameEn.capitalized() else row.nameRu)
        }
    }

    override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> {
        val kp = kinopoiskHome
        if (filter.genreId?.startsWith("kp:") == true)
            return kp?.discover(filter, page) ?: throw CatalogException(CatalogError.Unsupported)
        if (kp == null || filter.runtimeFrom != null || filter.runtimeTo != null || filter.subgenreId != null)
            return discoverTmdb(filter, page)
        suspend fun load(number: Int) = combinedPage(number, { discoverTmdb(filter, number) },
            { kp.browseOrNull(filter, number, allowWorld = true) }, kpFirst = filter.country == "RU", sort = filter.sort)
        return if (filter.sort == CatalogSort.NEWEST || filter.sort == CatalogSort.RATING)
            rankedBrowse.page(filter, page, ::load) else load(page)
    }

    private suspend fun discoverTmdb(filter: CatalogFilter, page: Int): Page<MediaSummary> {
        if (page > MAX_TMDB_PAGES) return Page(emptyList(), page, MAX_TMDB_PAGES)
        val today = LocalDate.now(clock)
        if (filter.sort == CatalogSort.NEWEST && (filter.yearFrom ?: Int.MIN_VALUE) > today.year) return Page(emptyList(), page, page)
        val movie = filter.type == MediaType.MOVIE
        val dateField = if (movie) "primary_release_date" else "first_air_date"
        // The subgenre set is built in: an unknown id is a contract error before any network request or key check.
        val subgenreKeywords = filter.subgenreId?.let { subgenreId ->
            TmdbSubgenres.keywordsOf(filter.type, filter.genreId?.toIntOrNull(), subgenreId)
                ?: throw CatalogException(CatalogError.NotFound)
        }
        val (dto, names) = pageWithGenres("discover/${filter.type.key}") {
            addQueryParameter("page", page.coerceIn(1, MAX_TMDB_PAGES).toString())
            addQueryParameter("include_adult", "false")
            filter.genreId?.toIntOrNull()?.let { addQueryParameter("with_genres", it.toString()) }
            // A subgenre is the provider's curated keyword set; an unknown id was already rejected above.
            subgenreKeywords?.let { addQueryParameter("with_keywords", TmdbSubgenres.withKeywordsParameter(it)) }
            filter.yearFrom?.let { addQueryParameter("$dateField.gte", "%04d-01-01".format(it)) }
            // Never list unreleased titles under «newest»; an explicit year range still applies.
            val explicitUpper = filter.yearTo?.let { "%04d-12-31".format(it) }
            val upper = if (filter.sort == CatalogSort.NEWEST) minOf(explicitUpper ?: today.toString(), today.toString()) else explicitUpper
            upper?.let { addQueryParameter("$dateField.lte", it) }
            filter.country?.let { country ->
                if (country == "FOREIGN") addQueryParameter("with_origin_country", INTERNATIONAL_ORIGINS)
                else if (country.matches(Regex("[A-Z]{2}"))) addQueryParameter("with_origin_country", country)
            }
            filter.minRating?.takeIf { it > 0 && it <= 10 }?.let { addQueryParameter("vote_average.gte", "%.1f".format(java.util.Locale.ROOT, it)) }
            // with_runtime.* of discover/tv filters by episode runtime.
            filter.runtimeFrom?.takeIf { it > 0 }?.let { addQueryParameter("with_runtime.gte", it.toString()) }
            filter.runtimeTo?.takeIf { it > 0 }?.let { addQueryParameter("with_runtime.lte", it.toString()) }
            when (filter.sort) {
                // The personal order is built by the app; the provider only supplies the popular pool.
                CatalogSort.POPULAR, CatalogSort.FOR_YOU -> addQueryParameter("sort_by", "popularity.desc")
                CatalogSort.RATING -> addQueryParameter("sort_by", "vote_average.desc")
                CatalogSort.NEWEST -> addQueryParameter("sort_by", "$dateField.desc")
            }
            // Without a vote floor a rating top or a rating filter is full of titles with three 10/10 votes
            // (docs/11-decisions.md «Каталог и поиск»: 300 for movies, 150 for series).
            if (filter.sort == CatalogSort.RATING || filter.minRating != null) addQueryParameter("vote_count.gte", if (movie) "300" else "150")
        }
        val items = dto.results.filterNot { it.adult }.map { it.toSummary(filter.type, names[filter.type].orEmpty()) }
            .filterNot { filter.sort == CatalogSort.NEWEST && it.releaseStatus(today) == ReleaseStatus.UPCOMING }
        return Page(items, dto.page,
            dto.totalPages.coerceAtMost(MAX_TMDB_PAGES), dto.totalResults?.takeIf { it >= 0 })
    }

    override suspend fun search(query: String, page: Int): Page<MediaSummary> {
        val q = query.trim().take(100)
        if (q.isEmpty()) return Page(emptyList(), 1, 1)
        val kp = kinopoiskHome ?: return searchTmdb(q, page)
        return combinedPage(page, { searchTmdb(q, page) }, { kp.search(q, page) })
    }

    /** At most one page per source, with bounded waiting for the slower API. A source error never
     * invalidates a successful page from the other. The total is unknown after deduplication. */
    private suspend fun combinedPage(page: Int, tmdb: suspend () -> Page<MediaSummary>,
                                     kp: suspend () -> Page<MediaSummary>?, kpFirst: Boolean = false,
                                     sort: CatalogSort? = null): Page<MediaSummary> = supervisorScope {
        val primary = async {
            try { Result.success(tmdb()) } catch (e: CatalogException) { Result.failure(e) }
        }
        val secondary = async {
            try { Result.success(kp()) } catch (e: CatalogException) { Result.failure(e) }
        }
        try {
            val (left, right) = select<Pair<Result<Page<MediaSummary>>?, Result<Page<MediaSummary>?>?>> {
                primary.onAwait { result ->
                    result to if (result.getOrNull()?.items?.isNotEmpty() == true)
                        withTimeoutOrNull(1_500L) { secondary.await() } else secondary.await()
                }
                secondary.onAwait { result ->
                    (if (result.getOrNull()?.items?.isNotEmpty() == true)
                        withTimeoutOrNull(1_500L) { primary.await() } else primary.await()) to result
                }
            }
            val a = left?.getOrNull()
            val b = right?.getOrNull()
            if (a == null && b == null)
                throw (left?.exceptionOrNull() ?: right?.exceptionOrNull() ?: CatalogException(CatalogError.Timeout))
            val leftError = if (left == null) CatalogError.Timeout else (left.exceptionOrNull() as? CatalogException)?.error
            val rightError = if (right == null) CatalogError.Timeout else (right.exceptionOrNull() as? CatalogException)?.error
            if (a == null) return@supervisorScope b!!.copy(totalResults = null,
                partialError = leftError ?: b.partialError)
            // A successful null means the filter is unsupported by KP, not a failed source.
            if (b == null) return@supervisorScope if (rightError == null) a else
                a.copy(totalResults = null, partialError = rightError)

            // TMDB remains the canonical visible ID when both entries match; source rank is
            // interleaved independently of identity. Never sum provider totals (they overlap).
            val merged = mergeSearchResults(a.items.distinctBy { it.id }, b.items.distinctBy { it.id })
            val byId = merged.flatMap { item -> (item.searchAliases + item.id).map { it to item } }.toMap()
            val ordered = buildList {
                val (first, second) = if (kpFirst) b.items to a.items else a.items to b.items
                for (i in 0 until maxOf(first.size, second.size)) {
                    first.getOrNull(i)?.let { byId[it.id] }?.let(::add)
                    second.getOrNull(i)?.let { byId[it.id] }?.let(::add)
                }
            }.distinctBy { it.id }
            val sorted = sortMixed(ordered, sort)
            Page(sorted, page, maxOf(a.totalPages, b.totalPages),
                partialError = a.partialError ?: b.partialError ?: a.refreshError ?: b.refreshError)
        } finally {
            primary.cancel()
            secondary.cancel()
        }
    }

    private suspend fun searchTmdb(query: String, page: Int): Page<MediaSummary> {
        val q = query.trim().take(100)
        if (q.isEmpty()) return Page(emptyList(), 1, 1)
        val (dto, names) = pageWithGenres("search/multi") {
            addQueryParameter("query", q)
            addQueryParameter("page", page.coerceIn(1, MAX_TMDB_PAGES).toString())
            addQueryParameter("include_adult", "false")
        }
        val items = dto.results.mapNotNull { item ->
            if (item.adult) return@mapNotNull null
            val type = when (item.mediaType) { "movie" -> MediaType.MOVIE; "tv" -> MediaType.SERIES; else -> return@mapNotNull null }
            item.toSummary(type, names[type].orEmpty())
        }
        return Page(items, dto.page, dto.totalPages.coerceAtMost(MAX_TMDB_PAGES))
    }

    // Dictionaries are optional labels, not a prerequisite for returning a successful page.
    // On a slow or failing dictionary endpoint, return known labels and keep the catalog usable.
    private suspend fun pageWithGenres(path: String, params: HttpUrl.Builder.() -> Unit) = supervisorScope {
        val cachedNames = genres
        val now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        val names = if (cachedNames == null && now >= optionalGenreRetryAtMs) async {
            try { genreNames() } catch (_: CatalogException) { null }
        } else null
        try {
            val page = getWithFailover(path, TmdbPage.serializer(), params)
            val labels = cachedNames ?: genres ?: names?.let { withTimeoutOrNull(750L) { it.await() } }
            if (labels == null && names != null) optionalGenreRetryAtMs = now + 60_000L
            page to (labels ?: fallbackGenreNames(config.language))
        } finally {
            names?.cancel()
        }
    }

    private suspend fun genreNames(): Map<MediaType, Map<Int, String>> {
        genres?.let { return it }
        return genreLock.withLock {
            genres ?: loadGenres().also { genres = it }
        }
    }

    /**
     * The saved copy is used for a day without a request; after that the lists are asked for again, and the old copy
     * still serves when TMDB cannot be reached (names are labels, an old one does no harm).
     */
    private suspend fun loadGenres(): Map<MediaType, Map<Int, String>> {
        val store = genreStore
        val saved = store?.let {
            try { it.read() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        }?.let { (text, atMs) ->
            try { json.decodeFromString(StoredGenres.serializer(), text).toNames() to atMs } catch (_: SerializationException) { null } catch (_: IllegalArgumentException) { null }
        }
        val now = clock.millis()
        if (saved != null && now - saved.second in 0 until GENRES_FRESH_MS) return saved.first
        try {
            val (movie, tv) = coroutineScope {
                val movies = async { getWithFailover("genre/movie/list", TmdbGenreList.serializer()) }
                val shows = getWithFailover("genre/tv/list", TmdbGenreList.serializer())
                movies.await() to shows
            }
            val names = mapOf(
                MediaType.MOVIE to movie.genres.associate { it.id to it.name.capitalized() },
                MediaType.SERIES to tv.genres.associate { it.id to it.name.capitalized() },
            )
            store?.let {
                try { it.write(json.encodeToString(StoredGenres.serializer(), StoredGenres.of(names)), now) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
            }
            return names
        } catch (e: CatalogException) {
            return saved?.first ?: throw e
        }
    }

    private fun TmdbListItem.toSummary(type: MediaType, genreNames: Map<Int, String>): MediaSummary {
        val isSeries = type == MediaType.SERIES
        val title = (if (isSeries) name else this.title).orEmpty()
        val original = if (isSeries) originalName else originalTitle
        return MediaSummary(
            id = MediaId.tmdb(type, id),
            title = title.ifBlank { original.orEmpty() },
            originalTitle = original?.takeIf { it != title && it.isNotBlank() },
            year = parseDate(if (isSeries) firstAirDate else releaseDate)?.year,
            overview = overview?.takeIf { it.isNotBlank() },
            genres = genreIds.mapNotNull(genreNames::get),
            rating = rating(voteAverage, voteCount),
            artwork = Artwork(image(posterPath, POSTER), image(backdropPath, BACKDROP)),
            externalImdbId = verifiedImdbId(imdbId),
            releaseDate = parseDate(if (isSeries) firstAirDate else releaseDate),
        )
    }

    private fun rating(average: Double?, votes: Int?): Rating? =
        if (average != null && average > 0 && (votes ?: 0) > 0) Rating("TMDB", average, votes) else null

    internal fun image(path: String?, size: String): String? {
        val base = config.imageCandidates.firstOrNull() ?: return null
        return path?.takeIf { it.startsWith("/") }
            ?.let { base.newBuilder().addPathSegment(size).addPathSegment(it.drop(1)).build().toString() }
    }

    private fun requireTmdb(id: MediaId): String {
        if (id.namespace != MediaId.TMDB) throw CatalogException(CatalogError.NotFound)
        return id.value
    }

    /** Builds a request URL for one API [base]; the credential is attached here and only here. */
    internal fun apiUrl(base: HttpUrl, path: String, params: HttpUrl.Builder.() -> Unit): HttpUrl {
        val builder = base.newBuilder()
        if (base.pathSegments.lastOrNull() == "") builder.removePathSegment(base.pathSegments.size - 1)
        builder.addPathSegments(path).addQueryParameter("language", config.language)
        if (!config.isBearer) builder.addQueryParameter("api_key", config.credential)
        builder.params()
        return builder.build()
    }

    /**
     * Tries the API candidates with JacRed-style failover ([TmdbHostFailover]): in AUTO a paused host is
     * skipped, a legitimate 404/401 is passed through, other failures pause the host and move on.
     * DIRECT and CHOSEN carry exactly one host (owner 2026-12-20): it is always tried and its error is
     * shown, never failed over to a mirror. The credential goes only to the tried API host; image hosts
     * are never used here.
     */
    private suspend fun <T> getWithFailover(path: String, strategy: DeserializationStrategy<T>, params: HttpUrl.Builder.() -> Unit = {}): T =
        cooldown.run { getWithFailoverUnchecked(path, strategy, params) }

    private suspend fun <T> getWithFailoverUnchecked(path: String, strategy: DeserializationStrategy<T>, params: HttpUrl.Builder.() -> Unit): T {
        if (config.credential.isBlank()) throw CatalogException(CatalogError.NotConfigured)
        if (config.isBearer && config.credential.any { it !in ' '..'~' })
            throw CatalogException(CatalogError.SourceUnauthorized(MediaId.TMDB))
        val elapsed = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }
        var last: CatalogException? = null
        if (config.apiMode != TmdbSourceMode.AUTO) {
            val host = config.apiCandidates.singleOrNull() ?: throw CatalogException(CatalogError.NotConfigured)
            usedRoute.value = host
            return get(apiUrl(host, path, params), strategy)
        }
        val winner = raceHosts(config.apiCandidates.filterNot(failover::isPaused),
            elapsed() + FailoverTiming.SEARCH_LIMIT_MS, elapsed,
            attempt = { host ->
                usedRoute.value = host
                try {
                    Result.success(get(apiUrl(host, path, params), strategy))
                } catch (e: CatalogException) {
                    Result.failure(e)
                }
            },
            onTimeout = { failover.recordFailure(it, CatalogError.Timeout) },
        ) { host, result ->
            val error = result.exceptionOrNull() as? CatalogException
            when {
                error == null -> { failover.recordSuccess(host); true }
                !failover.shouldFailover(error.error) -> true
                else -> {
                    failover.recordFailure(host, error.error)
                    last = error
                    false
                }
            }
        }
        if (winner != null) {
            usedRoute.value = winner.first
            return winner.second.getOrThrow()
        }
        throw last ?: CatalogException(CatalogError.Unreachable)
    }

    private suspend fun <T> get(url: HttpUrl, strategy: DeserializationStrategy<T>): T {
        if (config.credential.isBlank()) throw CatalogException(CatalogError.NotConfigured)
        if (config.isBearer && config.credential.any { it !in ' '..'~' })
            throw CatalogException(CatalogError.SourceUnauthorized(MediaId.TMDB))
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            tmdbAuthorization(config.credential)
        }.build()
        return try {
            client.execute(request, ioDispatcher) { response ->
                when (val code = response.code) {
                    in 200..299 -> Unit
                    401 -> throw CatalogException(CatalogError.SourceUnauthorized(MediaId.TMDB))
                    // A 403 can be a regional/mirror denial: allow AUTO to try another host.
                    403 -> throw CatalogException(CatalogError.HttpError(403))
                    404 -> throw CatalogException(CatalogError.NotFound)
                    429 -> throw CatalogException(CatalogError.RateLimited(response.header("Retry-After")?.toLongOrNull()))
                    else -> throw CatalogException(CatalogError.HttpError(code))
                }
                val text = response.readUtf8Limited(MAX_BODY_BYTES)
                try {
                    json.decodeFromString(strategy, text)
                } catch (_: SerializationException) {
                    throw CatalogException(CatalogError.InvalidResponse("malformed JSON"))
                } catch (_: IllegalArgumentException) {
                    throw CatalogException(CatalogError.InvalidResponse("malformed JSON"))
                }
            }
        } catch (e: BodyTooLargeException) {
            throw CatalogException(CatalogError.InvalidResponse("response too large"), e)
        } catch (e: IOException) {
            // The message may contain the URL with api_key: do not keep it as the visible cause text.
            throw CatalogException(if (e is InterruptedIOException) CatalogError.Timeout else CatalogError.Unreachable)
        }
    }

    /** [params]: extra query of the row (discover filters, time zone); gets today's date and the zone id. */
    private class SectionDef(val section: CatalogSection, val path: String, val regional: Boolean = false,
                             val params: HttpUrl.Builder.(today: LocalDate, zone: String) -> Unit = { _, _ -> })

    private companion object {
        const val POSTER = "w342"
        const val BACKDROP = "w1280"
        const val STILL = "w300"
        /** Title logos stand for a 48 dp line of text on the card and on the splash (ДС 8.2, 8.7). */
        const val LOGO = "w500"
        const val MAX_BODY_BYTES = 4L * 1024 * 1024
        /** Genre lists change a few times a year; a day keeps them current for the cost of one request per day. */
        const val GENRES_FRESH_MS = 24L * 60 * 60 * 1000
        /** TMDB refuses pages above 500. */
        const val MAX_TMDB_PAGES = 500
        val IMDB_ID = Regex("tt\\d{5,10}")

        /** Home genre rows: TMDB movie genre id, Russian and English row title; the default order of the rows. */
        private val GENRE_ROWS = listOf(
            Triple("28", "Боевик", "Action"), Triple("12", "Приключения", "Adventure"),
            Triple("16", "Мультфильм", "Animation"), Triple("35", "Комедия", "Comedy"),
            Triple("80", "Криминал", "Crime"), Triple("99", "Документальный", "Documentary"),
            Triple("18", "Драма", "Drama"), Triple("10751", "Семейный", "Family"),
            Triple("14", "Фэнтези", "Fantasy"), Triple("36", "История", "History"),
            Triple("27", "Ужасы", "Horror"), Triple("10402", "Музыка", "Music"),
            Triple("9648", "Детектив", "Mystery"), Triple("10749", "Мелодрама", "Romance"),
            Triple("878", "Фантастика", "Science fiction"), Triple("10770", "Телевизионный фильм", "TV movie"),
            Triple("53", "Триллер", "Thriller"), Triple("10752", "Военный", "War"), Triple("37", "Вестерн", "Western"),
        )
        private val KEYWORD_ROWS = listOf(
            Triple("9663", "Сиквел", "Sequel"), Triple("9717", "По комиксам", "Based on comics"),
            Triple("9882", "Космос", "Space"), Triple("10349", "Выживание", "Survival"),
            Triple("12377", "Зомби", "Zombie"), Triple("10873", "Школа", "School"),
            Triple("9748", "Месть", "Revenge"), Triple("703", "Детектив", "Detective"),
            Triple("14544", "Роботы", "Robots"), Triple("3133", "Вампиры", "Vampires"),
            Triple("9951", "Инопланетяне", "Aliens"), Triple("6149", "Полиция", "Police"),
            Triple("5484", "Перерождение", "Reincarnation"), Triple("470", "Шпион", "Spy"),
            Triple("10617", "Катастрофа", "Disaster"),
        )
        private val ENGLISH_SECTION_TITLES = mapOf(
            "trending" to "Trending this week", "movie_now" to "Watching now",
            "movie_trend_day" to "Trending today", "movie_trend_week" to "Trending this week",
            "movie_upcoming" to "Upcoming movies",
            "movie_popular" to "Popular movies", "tv_popular" to "Popular series",
            "movie_top" to "Top rated movies", "tv_top" to "Top rated series",
            "movie_ru_new" to "New Russian movies", "tv_ru_recent" to "Russian series with new episodes",
            "movie_foreign_new" to "New international movies", "tv_foreign_recent" to "International series with new episodes",
            "movie_ru_popular" to "Popular Russian movies this year", "tv_ru_popular" to "Popular Russian series this year",
            "movie_foreign_popular" to "Popular international movies this year",
            "tv_foreign_popular" to "Popular international series this year",
            "movie_digital" to "Recent digital, disc and TV releases", "movie_year_top" to "Best movies this year",
            "tv_year_top" to "Best series this year", "movie_su_classics" to "Soviet film classics",
        ) + GENRE_ROWS.associate { (id, _, en) -> "genre_$id" to en } + KEYWORD_ROWS.associate { (id, _, en) -> "keyword_$id" to en } +
            TmdbCuratedHome.discover.associate { it.id to it.titleEn }

        // Lampa kp_ru: a deliberately curated set of origins (US, UK, South Korea, France), not
        // every country outside Russia. TMDB interprets pipe-separated country codes as OR.
        private val MATCHED_SHELVES = mapOf(
            "movie_popular" to "kp_popular_movies", "tv_popular" to "kp_popular_series",
            "movie_top" to "kp_top_movies", "tv_top" to "kp_top_series",
        )
        private val KP_YEAR_FALLBACKS = mapOf(
            "kp_ru_movies" to "movie_ru_popular", "kp_ru_series" to "tv_ru_popular",
            "kp_ru_mini" to "tv_ru_mini_popular",
            "kp_foreign_movies" to "movie_foreign_popular", "kp_foreign_series" to "tv_foreign_popular",
        )
        private val FRESH_IDS = setOf("tv_ru_recent", "movie_ru_new", "tv_foreign_recent", "movie_foreign_new")
        private val LEGACY_APPROXIMATIONS = setOf("movie_ru_popular", "tv_ru_popular", "tv_ru_mini_popular", "movie_foreign_popular", "tv_foreign_popular", "movie_year_top", "tv_year_top", "movie_su_classics", "movie_digital", "trending")
        private const val INTERNATIONAL_ORIGINS = "US|GB|KR|FR"
        private const val NON_FICTION_TV_FORMATS = "10763,10764,10767" // News, Reality, Talk.

        /**
         * A shelf is a single paged TMDB request. Country of production is independent of the
         * catalog's translation language, original dialogue language, and region of release.
         */
        private fun discoverShelf(id: String, title: String, type: MediaType, origins: String? = null,
                                  filters: HttpUrl.Builder.(LocalDate, String) -> Unit): SectionDef =
            SectionDef(CatalogSection(id, title, type), "discover/${type.key}", params = { today, zone ->
                addQueryParameter("include_adult", "false")
                origins?.let { addQueryParameter("with_origin_country", it) }
                if (type == MediaType.SERIES) addQueryParameter("without_genres", NON_FICTION_TV_FORMATS)
                filters(today, zone)
            })

        private fun HttpUrl.Builder.dateWindow(field: String, first: LocalDate, last: LocalDate) {
            addQueryParameter("$field.gte", first.toString())
            addQueryParameter("$field.lte", last.toString())
        }

        private fun recentFilms(id: String, title: String, origins: String, days: Long) =
            discoverShelf(id, title, MediaType.MOVIE, origins) { today, _ ->
                dateWindow("primary_release_date", today.minusDays(days - 1), today)
                addQueryParameter("sort_by", "popularity.desc")
            }

        private fun recentEpisodes(id: String, title: String, origins: String) =
            discoverShelf(id, title, MediaType.SERIES, origins) { today, zone ->
                // The cards are series. Match actual episode dates, including returning shows.
                dateWindow("air_date", today.minusDays(13), today)
                addQueryParameter("timezone", zone)
                addQueryParameter("sort_by", "popularity.desc")
            }

        private fun releaseField(type: MediaType) =
            if (type == MediaType.MOVIE) "primary_release_date" else "first_air_date"

        private fun popularYear(id: String, title: String, type: MediaType, origins: String) =
            discoverShelf(id, title, type, origins) { today, _ ->
                dateWindow(releaseField(type), today.minusYears(1).plusDays(1), today)
                addQueryParameter("sort_by", "popularity.desc")
            }

        private fun topYear(id: String, title: String, type: MediaType) =
            discoverShelf(id, title, type) { today, _ ->
                dateWindow(releaseField(type), today.minusYears(1).plusDays(1), today)
                addQueryParameter("vote_average.gte", "7")
                // A modest vote floor filters one-vote top lists, not fresh-release shelves.
                addQueryParameter("vote_count.gte", if (type == MediaType.MOVIE) "25" else "15")
                addQueryParameter("sort_by", "vote_average.desc")
            }

        /**
         * Unified home lineup adapted from Lampa's TMDB shelves and the readable kp_ru/ru-lampa
         * selection recipes: fresh domestic and international titles first, then current and
         * yearly popular titles, curated ratings and archive. No watch-provider restriction:
         * discover results are metadata, not a promise of availability or playback.
         */
        val SECTIONS = listOf(
            SectionDef(CatalogSection("trending", "В тренде за неделю", null), "trending/all/week"),
            recentEpisodes("tv_ru_recent", "Русские сериалы — новые серии", "RU"),
            recentFilms("movie_ru_new", "Русские фильмы — недавно вышли", "RU", 90),
            recentEpisodes("tv_foreign_recent", "Зарубежные сериалы — новые серии", INTERNATIONAL_ORIGINS),
            recentFilms("movie_foreign_new", "Зарубежные фильмы — недавно вышли", INTERNATIONAL_ORIGINS, 60),
            SectionDef(CatalogSection("movie_now", "Сейчас смотрят", MediaType.MOVIE), "movie/now_playing"),
            SectionDef(CatalogSection("movie_trend_day", "Сегодня в тренде", MediaType.MOVIE), "trending/movie/day"),
            SectionDef(CatalogSection("movie_trend_week", "В тренде за неделю", MediaType.MOVIE), "trending/movie/week"),
            SectionDef(CatalogSection("movie_upcoming", "Смотрите в кинозалах", MediaType.MOVIE), "movie/upcoming"),
            discoverShelf("movie_digital", "Недавние релизы: цифра, диск и ТВ", MediaType.MOVIE) { today, _ ->
                // Lampa-style release types: digital, physical, TV; not a streaming-provider check.
                dateWindow("release_date", today.minusDays(89), today)
                addQueryParameter("with_release_type", "4|5|6")
                addQueryParameter("sort_by", "popularity.desc")
            },
            popularYear("movie_ru_popular", "Популярные российские фильмы за год", MediaType.MOVIE, "RU"),
            popularYear("tv_ru_popular", "Популярные российские сериалы за год", MediaType.SERIES, "RU"),
            popularYear("movie_foreign_popular", "Популярные зарубежные фильмы за год", MediaType.MOVIE, INTERNATIONAL_ORIGINS),
            discoverShelf("tv_ru_mini_popular", "Популярные российские мини-сериалы за год", MediaType.SERIES, "RU") { today, _ ->
                dateWindow("first_air_date", today.minusYears(1).plusDays(1), today)
                addQueryParameter("with_type", "2")
                addQueryParameter("sort_by", "popularity.desc")
            },
            popularYear("tv_foreign_popular", "Популярные зарубежные сериалы за год", MediaType.SERIES, INTERNATIONAL_ORIGINS),
            SectionDef(CatalogSection("movie_popular", "Популярные фильмы", MediaType.MOVIE), "movie/popular"),
            SectionDef(CatalogSection("tv_popular", "Популярные сериалы", MediaType.SERIES), "trending/tv/week"),
            topYear("movie_year_top", "Лучшие фильмы за год", MediaType.MOVIE),
            topYear("tv_year_top", "Лучшие сериалы за год", MediaType.SERIES),
            discoverShelf("movie_su_classics", "Советская классика", MediaType.MOVIE, "SU") { _, _ ->
                addQueryParameter("primary_release_date.lte", "1991-12-26")
                addQueryParameter("sort_by", "popularity.desc")
            },
            SectionDef(CatalogSection("movie_top", "Топ фильмы", MediaType.MOVIE), "movie/top_rated"),
            SectionDef(CatalogSection("tv_top", "Топ сериалы", MediaType.SERIES), "tv/top_rated"),
        ) + GENRE_ROWS.map { (id, ru, _) ->
            SectionDef(CatalogSection("genre_$id", ru, MediaType.MOVIE, genreId = id), "discover/movie", params = { _, _ ->
                addQueryParameter("include_adult", "false")
                addQueryParameter("with_genres", id)
                addQueryParameter("sort_by", "popularity.desc")
            })
        } + TmdbCuratedHome.discover.map { row ->
            discoverShelf(row.id, row.titleRu, row.type, row.origin) { today, _ ->
                row.params.forEach { (key, value) -> addQueryParameter(key, value) }
                if (row.fiveYears) dateWindow(releaseField(row.type), today.minusYears(5).plusDays(1), today)
            }
        } + KEYWORD_ROWS.map { (id, ru, _) ->
            SectionDef(CatalogSection("keyword_$id", ru, MediaType.MOVIE), "discover/movie", params = { _, _ ->
                addQueryParameter("include_adult", "false")
                addQueryParameter("with_keywords", id)
                addQueryParameter("sort_by", "popularity.desc")
            })
        }

        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }

        fun parseDate(raw: String?): LocalDate? = raw?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

        fun String.capitalized(): String = replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.forLanguageTag("ru")) else it.toString() }
    }
}

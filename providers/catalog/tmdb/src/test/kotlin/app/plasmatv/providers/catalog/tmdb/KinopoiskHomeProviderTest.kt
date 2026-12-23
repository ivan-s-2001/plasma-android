package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class KinopoiskHomeProviderTest {
    private lateinit var server: MockWebServer
    private val requests = java.util.Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private val clock = Clock.fixed(Instant.parse("2026-12-22T09:00:00Z"), ZoneId.of("Europe/Moscow"))

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.url.encodedPath
                val country = request.url.queryParameter("countries")?.toIntOrNull() ?: 1
                val type = request.url.queryParameter("type") ?: "FILM"
                val body = when (path) {
                    "/3/person/popular" -> """{"results":[{"id":2,"name":"Higher","popularity":100,"known_for_department":"Acting","known_for":[{"id":50}]},{"id":1,"name":"Lower","popularity":20,"known_for_department":"Acting","known_for":[{"id":51}]},{"id":3,"name":"Not actor","known_for_department":"Directing","known_for":[{"id":1}]}]}"""
                    "/3/person/1/combined_credits" -> """{"cast":[${(1..7).joinToString(","){ "{\"id\":$it,\"title\":\"Title $it\",\"media_type\":\"movie\",\"release_date\":\"202$it-01-01\",\"vote_count\":21,\"backdrop_path\":\"/p.jpg\"}" }}]}"""
                    "/3/genre/movie/list", "/3/genre/tv/list" -> """{"genres":[]}"""
                    "/3/discover/movie" -> """{"page":1,"total_pages":100,"results":[{"id":12,"title":"Has poster","poster_path":"/p.jpg"},{"id":13,"title":"No poster"}]}"""
                    "/api/v2.2/films/filters" -> """{"countries":[{"id":34,"country":"Россия"},{"id":1,"country":"США"},{"id":2,"country":"Великобритания"},{"id":3,"country":"Корея Южная"},{"id":4,"country":"Франция"}],"genres":[{"id":7,"genre":"драма"},{"id":8,"genre":"для взрослых"}]}"""
                    "/api/v2.2/films" -> """{"total":40,"totalPages":2,"items":[{"kinopoiskId":${country * 100 + 1},"type":"$type","nameRu":"Первый","ratingKinopoisk":8.4},{"kinopoiskId":${country * 100 + 2},"type":"$type","nameRu":"Второй","ratingKinopoisk":6.2}]}"""
                    "/api/v2.2/films/collections" -> """{"totalPages":2,"items":[{"kinopoiskId":90,"nameRu":"Хит","type":"FILM","ratingKinopoisk":8.5}]}"""
                    "/api/v2.2/films/premieres" -> """{"items":[{"kinopoiskId":91,"nameRu":"Премьера","premiereRu":"2026-12-26"}]}"""
                    "/api/v2.2/films/90" -> """{"kinopoiskId":90,"type":"FILM","nameRu":"Хит","ratingKinopoisk":8.5,"ratingKinopoiskVoteCount":10000,"imdbId":"tt1234567","filmLength":110}"""
                    "/api/v2.2/films/91" -> """{"kinopoiskId":91,"type":"TV_SERIES","nameRu":"Сериал"}"""
                    "/api/v2.2/films/91/seasons" -> """{"items":[{"number":1,"episodes":[{"episodeNumber":1,"releaseDate":"2026-12-20","nameRu":"Первая"},{"episodeNumber":2,"releaseDate":"2026-12-28"}]}]}"""
                    else -> return MockResponse.Builder().code(404).build()
                }
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        server.start()
    }
    @After fun tearDown() = server.close()
    private fun kp(key: String = "test-key") = KinopoiskHomeProvider(key, OkHttpClient(), clock = clock, base = server.url("/"))

    @Test fun standaloneWorldCatalogHasItsOwnGenresAndCredentials() = runBlocking {
        val p = kp()
        assertTrue(CatalogCapability.DISCOVER in p.capabilities)
        assertTrue(CatalogCapability.GENRES in p.capabilities)
        assertFalse(CatalogCapability.RUNTIME_FILTER in p.capabilities)
        assertEquals(listOf(Genre("kp:7", "Драма")), p.genres(MediaType.MOVIE))
        val page = p.discover(CatalogFilter(MediaType.MOVIE, genreId = "kp:7",
            yearFrom = 2020, minRating = 7.0, sort = CatalogSort.RATING), 1)
        assertTrue(page.items.all { it.id.namespace == MediaId.KINOPOISK })
        val request = requests.last()
        assertEquals("7", request.url.queryParameter("genres"))
        assertNull(request.url.queryParameter("countries"))
        assertEquals("2020", request.url.queryParameter("yearFrom"))
        assertEquals("7.0", request.url.queryParameter("ratingFrom"))
        assertEquals("RATING", request.url.queryParameter("order"))
        assertEquals("test-key", request.headers["X-API-KEY"])
        assertNull(request.url.queryParameter("api_key"))
        assertTrue(p.searchSuggestions(1).items.isNotEmpty())
    }

    @Test fun aRejectedKinopoiskKeyDoesNotBreakCombinedRegionalBrowse() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (request.url.encodedPath.startsWith("/api/")) return MockResponse.Builder().code(401).build()
                val body = if (request.url.encodedPath.contains("/genre/")) "{\"genres\":[]}" else
                    """{"page":1,"total_pages":1,"results":[{"id":12,"title":"TMDB title"}]}"""
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        val p = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef",
            apiHosts = listOf(server.url("/3/"))), OkHttpClient(), kinopoiskHome = kp())
        val result = p.discover(CatalogFilter(MediaType.MOVIE, country = "RU"), 1)
        assertEquals(MediaId.TMDB, result.items.single().id.namespace)
        assertEquals(CatalogError.SourceUnauthorized(MediaId.KINOPOISK), result.partialError)
        val kpCalls = requests.count { it.url.encodedPath.startsWith("/api/") }
        repeat(3) { p.discover(CatalogFilter(MediaType.MOVIE, country = "RU"), it + 1) }
        assertEquals(kpCalls, requests.count { it.url.encodedPath.startsWith("/api/") })
        assertTrue(requests.filter { it.url.encodedPath.startsWith("/3/") }.all { it.headers["X-API-KEY"] == null })
    }

    @Test fun aRejectedTmdbKeyDoesNotBreakKinopoiskWorldBrowse() = runBlocking {
        val original = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath.startsWith("/3/")) return MockResponse.Builder().code(401).build()
                return original.dispatch(request)
            }
        }
        val p = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef",
            apiHosts = listOf(server.url("/3/"))), OkHttpClient(), kinopoiskHome = kp())
        val result = p.discover(CatalogFilter(MediaType.MOVIE), 1)
        assertTrue(result.items.isNotEmpty())
        assertTrue(result.items.all { it.id.namespace == MediaId.KINOPOISK })
        assertEquals(CatalogError.SourceUnauthorized(MediaId.TMDB), result.partialError)
        assertTrue(requests.all { it.headers["X-API-KEY"] == "test-key" })
    }

    @Test fun exactRussianShelvesUseVotesAndSeparateMiniSeries() = runBlocking {
        val p = kp()
        assertTrue(p.homeSections().none { it.id == "movie_popular" })
        assertTrue(requests.isEmpty())
        val rows = listOf("kp_ru_movies" to "FILM", "kp_ru_series" to "TV_SERIES", "kp_ru_mini" to "MINI_SERIES")
        for ((section, type) in rows) {
            val result = p.section(section, 1)
            assertEquals(KinopoiskHomeProvider.NAMESPACE, result.items.first().id.namespace)
            assertEquals("Кинопоиск", result.items.first().rating?.source)
            val url = requests.last().url
            assertEquals("34", url.queryParameter("countries"))
            assertEquals("NUM_VOTE", url.queryParameter("order"))
            assertEquals(type, url.queryParameter("type"))
            assertEquals("2025", url.queryParameter("yearFrom"))
            assertEquals("2026", url.queryParameter("yearTo"))
        }
        assertEquals(1, requests.count { it.url.encodedPath.endsWith("/filters") })
        assertTrue(requests.all { it.headers["X-API-KEY"] == "test-key" })
    }

    @Test fun mixesFourCountriesByPositionAndPreservesSourceRanking() = runBlocking {
        val cards = kp().section("kp_foreign_movies", 1).items
        assertEquals(listOf("101","201","301","401","102","202","302","402"), cards.map { it.id.value })
    }

    @Test fun popularCollectionsAndMonthlyPremieresUseRealEndpoints() = runBlocking {
        val p = kp()
        p.section("kp_popular_movies", 1)
        assertEquals("TOP_POPULAR_MOVIES", requests.last().url.queryParameter("type"))
        p.section("kp_top_series", 1)
        assertEquals("TOP_250_TV_SHOWS", requests.last().url.queryParameter("type"))
        p.section("kp_premieres", 1)
        assertEquals("DECEMBER", requests.last().url.queryParameter("month"))
        assertEquals("2026", requests.last().url.queryParameter("year"))
    }

    @Test fun realNamespaceDetailsAndEpisodesDoNotConfuseIdsOrFutureEpisodes() = runBlocking {
        val p = kp()
        val movie = MediaId(KinopoiskHomeProvider.NAMESPACE, MediaType.MOVIE, "90")
        val d = p.details(movie)
        assertEquals("tt1234567", d.imdbId)
        assertEquals(10000, d.summary.rating?.votes)
        val show = MediaId(KinopoiskHomeProvider.NAMESPACE, MediaType.SERIES, "91")
        assertEquals(1, p.details(show).lastAiredEpisode?.ref?.episode)
        assertEquals(2, p.episodes(show, 1).size)
    }

    @Test fun hybridHomeIsExactFreshTmdbThenKinopoiskRecipe() {
        val tmdb = TmdbCatalogProvider(TmdbConfig("test-key"), OkHttpClient(), clock = clock, kinopoiskHome = kp())
        assertEquals(listOf("tv_ru_recent", "movie_ru_new", "tv_foreign_recent", "movie_foreign_new",
            "kp_ru_movies", "kp_ru_series", "kp_ru_mini", "kp_foreign_movies", "kp_foreign_series",
            "kp_premieres", "kp_year_best"),
            tmdb.homeSections().take(11).map { it.id })
        assertEquals(listOf("movie_now","movie_trend_day","movie_trend_week","movie_upcoming","movie_popular","tv_popular","movie_top","tv_top"), tmdb.homeSections().drop(11).take(8).map { it.id })
        assertEquals(8, tmdb.homeSections().count { it.id.startsWith("genre_") })
        assertEquals(3, tmdb.homeSections().count { it.id.startsWith("keyword_") })
        assertEquals(44, tmdb.homeSections().size)
        assertTrue(requests.isEmpty())
    }

    @Test fun RussianAndInternationalCatalogUseTheActualQuery() = runBlocking {
        val p = kp()
        p.browseOrNull(CatalogFilter(MediaType.MOVIE, country = "RU", yearFrom = 2025, sort = CatalogSort.RATING, minRating = 7.0), 1)
        val q = requests.last().url
        assertEquals("34", q.queryParameter("countries"))
        assertEquals("RATING", q.queryParameter("order"))
        assertEquals("2025", q.queryParameter("yearFrom"))
        assertEquals("7.0", q.queryParameter("ratingFrom"))
        assertEquals(8, p.browseOrNull(CatalogFilter(MediaType.MOVIE, country = "FOREIGN"), 1)?.items?.size)
        assertNull(p.browseOrNull(CatalogFilter(MediaType.MOVIE, country = "RU", runtimeFrom = 100), 1))
    }

    @Test fun actorCollectionsUseLampaOrderAndFilterWithoutChangingFirstRows() = runBlocking {
        val tmdb = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), OkHttpClient(), clock = clock)
        assertTrue(requests.isEmpty())
        val rows = tmdb.extraHomeSections()
        assertEquals(listOf("actor_1","actor_2"), rows.map { it.id })
        assertEquals(listOf("7","6","5","4","3","2","1"), tmdb.section("actor_1").items.map { it.id.value })
    }

    @Test fun hybridFreshRowsUseExactReleaseQueryAndPosterGate() = runBlocking {
        val tmdb = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), OkHttpClient(), clock = clock, kinopoiskHome = kp())
        val page = tmdb.section("movie_ru_new")
        assertEquals(listOf("12"), page.items.map { it.id.value })
        assertEquals(20, page.totalPages)
        val q = requests.last { it.url.encodedPath == "/3/discover/movie" }.url
        assertEquals("2026-09-23", q.queryParameter("release_date.gte"))
        assertNull(q.queryParameter("primary_release_date.gte"))
        assertEquals("RU", q.queryParameter("with_origin_country"))
    }

    @Test fun noCredentialIsNotAnEmptyOrInventedCatalog() = runBlocking {
        try {
            kp("").section("kp_ru_movies", 1)
            fail("must fail without key")
        } catch (e: CatalogException) { assertEquals(CatalogError.NotConfigured, e.error) }
        assertTrue(requests.isEmpty())
    }

    @Test fun rejectedKinopoiskSeasonalShelvesFallBackToEquivalentTmdbRecipes() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (request.url.encodedPath.startsWith("/api/")) return MockResponse.Builder().code(401).build()
                val body = when (request.url.encodedPath) {
                    "/3/discover/movie" -> """{"page":1,"total_pages":1,"results":[{"id":12,"title":"TMDB title"}]}"""
                    "/3/discover/tv" -> """{"page":1,"total_pages":1,"results":[{"id":12,"name":"TMDB show"}]}"""
                    else -> """{"genres":[]}"""
                }
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        val p = TmdbCatalogProvider(TmdbConfig("test-tmdb", apiHosts = listOf(server.url("/3/"))),
            OkHttpClient(), clock = clock, kinopoiskHome = kp())
        for ((section, type, country) in listOf(
            Triple("kp_ru_movies", "movie", "RU"), Triple("kp_ru_series", "tv", "RU"),
            Triple("kp_ru_mini", "tv", "RU"), Triple("kp_foreign_movies", "movie", "US|GB|KR|FR"),
            Triple("kp_foreign_series", "tv", "US|GB|KR|FR"))) {
            val result = p.section(section, 1)
            assertEquals(MediaId.TMDB, result.items.single().id.namespace)
            assertEquals(CatalogError.SourceUnauthorized(MediaId.KINOPOISK), result.partialError)
            val request = requests.last { it.url.encodedPath == "/3/discover/$type" }
            assertEquals(country, request.url.queryParameter("with_origin_country"))
            assertEquals("2025-12-23", request.url.queryParameter(if (type == "movie") "primary_release_date.gte" else "first_air_date.gte"))
            assertEquals("2".takeIf { section == "kp_ru_mini" }, request.url.queryParameter("with_type"))
            assertNull(request.headers["X-API-KEY"])
        }
        // The rejected key's cooldown avoids re-requesting the failed KP source on every shelf.
        assertEquals(1, requests.count { it.url.encodedPath.startsWith("/api/") })
    }

    @Test fun rejectedKinopoiskKeyDoesNotTurnAValidEmptyTmdbShelfIntoAnError() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath.startsWith("/api/")) return MockResponse.Builder().code(401).build()
                val body = if (request.url.encodedPath.contains("/genre/")) """{"genres":[]}"""
                    else """{"page":1,"total_pages":1,"results":[]}"""
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        val p = TmdbCatalogProvider(TmdbConfig("test-tmdb", apiHosts = listOf(server.url("/3/"))),
            OkHttpClient(), clock = clock, kinopoiskHome = kp())
        val result = p.section("kp_ru_movies")
        assertTrue(result.items.isEmpty())
        assertEquals(CatalogError.SourceUnauthorized(MediaId.KINOPOISK), result.partialError)
    }

    @Test fun healthyKinopoiskSeasonalShelfPreservesItsExactRecipe() = runBlocking {
        val p = TmdbCatalogProvider(TmdbConfig("test-tmdb", apiHosts = listOf(server.url("/3/"))),
            OkHttpClient(), clock = clock, kinopoiskHome = kp())
        assertTrue(p.section("kp_ru_mini").items.all { it.id.namespace == MediaId.KINOPOISK })
        assertTrue(requests.none { it.url.encodedPath.startsWith("/3/") })
        assertEquals("MINI_SERIES", requests.last().url.queryParameter("type"))
    }
}

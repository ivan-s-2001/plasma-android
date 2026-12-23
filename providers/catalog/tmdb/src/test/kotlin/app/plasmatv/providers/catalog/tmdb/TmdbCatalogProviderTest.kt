package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class TmdbCatalogProviderTest {
    @Test fun `declares discover genres episodes and subgenres`() {
        assertEquals(app.plasmatv.core.model.media.CatalogCapability.entries.toSet(), provider().capabilities)
    }

    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()
    private var forced: Pair<Int, String>? = null

    private fun fixture(name: String) =
        requireNotNull(javaClass.classLoader.getResource("fixtures/tmdb/$name")).readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                forced?.let { (code, body) -> return MockResponse.Builder().code(code).body(body).build() }
                val path = request.url.encodedPath.removePrefix("/3/")
                val name = when (path) {
                    "genre/movie/list" -> "genre-movie-list.json"
                    "genre/tv/list" -> "genre-tv-list.json"
                    "movie/popular" -> "movie-popular.json"
                    "trending/all/week" -> "trending-all-week.json"
                    "movie/157336" -> "movie-157336.json"
                    "tv/1396" -> "tv-1396.json"
                    "tv/1396/season/1" -> "tv-1396-season-1.json"
                    "discover/movie", "discover/tv" -> "movie-popular.json"
                    "search/multi" -> "search-multi.json"
                    "movie/157336/external_ids" -> return MockResponse.Builder().code(200).body("""{"id":157336,"imdb_id":"tt0816692"}""").build()
                    "tv/1396/external_ids" -> return MockResponse.Builder().code(200).body("""{"id":1396,"imdb_id":"javascript:x"}""").build()
                    else -> return MockResponse.Builder().code(404).body(fixture("error-404.json")).build()
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(fixture(name)).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun provider(credential: String = "0123456789abcdef0123456789abcdef") = TmdbCatalogProvider(
        TmdbConfig(credential, apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/"))),
        OkHttpClient(),
    )

    @Test fun coldPageAndGenresOverlap() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(3)
        val original = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                gate.countDown()
                if (!gate.await(4, java.util.concurrent.TimeUnit.SECONDS)) return MockResponse.Builder().code(503).build()
                return original.dispatch(request)
            }
        }
        assertTrue(provider().section("movie_popular").items.isNotEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun successfulPageDoesNotRequireWorkingGenreEndpoints() = runBlocking {
        val original = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath.contains("/genre/")) MockResponse.Builder().code(503).build()
                else original.dispatch(request)
        }
        val first = provider().section("movie_popular").items.first()
        assertEquals(listOf("Приключения", "Триллер"), first.genres)
    }

    @Test fun apiAndArtworkUseSeparateBasePaths() = runBlocking {
        forced = 200 to fixture("movie-157336.json")
        val apiBase = server.url("/custom/3/")
        val imageBase = server.url("/t/p/").toString()
        // The user proxy routes API requests only; artwork routes through the separate image list.
        val provider = TmdbCatalogProvider(TmdbConfig("test", apiHosts = listOf(apiBase), imageHosts = listOf(server.url("/t/p/"))), OkHttpClient())
        val result = provider.details(MediaId.tmdb(MediaType.MOVIE, 157336))
        assertTrue(requests.last().url.encodedPath.startsWith("/custom/3/movie/157336"))
        assertTrue(result.summary.artwork.backdropUrl!!.startsWith(imageBase))
    }

    @Test fun `title logo is the localized one with the most votes`() = runBlocking {
        forced = 200 to """{
          "id": 42, "title": "Проверка",
          "images": {"logos": [
            {"file_path": "/en.png", "iso_639_1": "en", "vote_count": 100},
            {"file_path": "/ru-old.png", "iso_639_1": "ru", "vote_count": 3},
            {"file_path": "/ru.png", "iso_639_1": "ru", "vote_count": 9}
          ]}
        }"""
        assertEquals(server.url("/t/p/w500/ru.png").toString(),
            provider().details(MediaId.tmdb(MediaType.MOVIE, 42)).titleLogoUrl)
    }

    @Test fun `title logo is absent when the catalog language has no logo`() = runBlocking {
        forced = 200 to """{"id": 42, "title": "Проверка",
          "images": {"logos": [{"file_path": "/en.png", "iso_639_1": "en", "vote_count": 100}]}}"""
        assertNull(provider().details(MediaId.tmdb(MediaType.MOVIE, 42)).titleLogoUrl)
    }

    private suspend fun expectError(block: suspend () -> Unit): CatalogError {
        try {
            block()
        } catch (e: CatalogException) {
            return e.error
        }
        fail("expected CatalogException")
        error("unreachable")
    }

    @Test
    fun `credits prioritize director and preserve missing portraits`() = runBlocking {
        forced = 200 to """{
          "id": 42, "title": "Проверка", "production_countries": [{"iso_3166_1":"GB"}],
          "credits": {
            "cast": [{"name":"Актёр", "character":"Главная роль"}],
            "crew": [{"name":"Оператор", "job":"Director of Photography"}, {"name":"Режиссёр", "job":"Director"}]
          },
          "recommendations": {"results":[{"id":43,"title":"Похожий фильм"}]},
          "production_companies": [{"name":"Студия"}],
          "release_dates": {"results":[
            {"iso_3166_1":"US","release_dates":[{"certification":"PG-13","type":3}]},
            {"iso_3166_1":"RU","release_dates":[{"certification":"","type":1},{"certification":"12+","type":3}]}
          ]}
        }"""
        val d = provider().details(MediaId.tmdb(MediaType.MOVIE, 42))
        assertEquals(listOf("Режиссёр", "Актёр", "Оператор"), d.people.map { it.name })
        assertEquals("Главная роль", d.people[1].role)
        assertNull(d.people[0].photoUrl)
        assertEquals(listOf("Великобритания"), d.countries)
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 43), d.recommendations.single().id)
        assertNull(d.recommendations.single().rating)
        assertEquals(listOf("Студия"), d.studios)
        assertEquals("12+", d.ageRating)
        assertEquals("external_ids,credits,recommendations,release_dates,images", requests.single().url.queryParameter("append_to_response"))
    }

    @Test
    fun `collection outage preserves playable details`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath.startsWith("/3/collection/")) MockResponse.Builder().code(503).build()
                else MockResponse.Builder().body("""{"id":42,"title":"Фильм","belongs_to_collection":{"id":7,"name":"Коллекция"}}""").build()
        }
        val d = provider().details(MediaId.tmdb(MediaType.MOVIE, 42))
        assertEquals("Фильм", d.summary.title)
        assertEquals("Коллекция", d.collection?.name)
        assertTrue(d.collection!!.parts.isEmpty())
    }

    @Test
    fun `collection films are ordered by release year with distinct media ids`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().body(
                if (request.url.encodedPath.startsWith("/3/collection/"))
                    """{"id":7,"name":"Коллекция","parts":[{"id":43,"title":"Второй","release_date":"2020-01-01"},{"id":42,"title":"Первый","release_date":"2010-01-01"}]}"""
                else """{"id":42,"title":"Первый","belongs_to_collection":{"id":7,"name":"Коллекция"}}"""
            ).build()
        }
        val d = provider().details(MediaId.tmdb(MediaType.MOVIE, 42))
        assertEquals(listOf(2010, 2020), d.collection!!.parts.map { it.year })
        assertEquals(listOf("42", "43"), d.collection!!.parts.map { it.id.value })
    }

    @Test
    fun `popular movies map titles, genres, rating and images`() = runBlocking {
        val page = provider().section("movie_popular")
        assertEquals(5, page.items.size)
        assertEquals(1, page.page)
        assertTrue(page.hasMore)
        val first = page.items.first()
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 1263337), first.id)
        assertEquals("Сердце зверя", first.title)
        assertEquals("Heart of the Beast", first.originalTitle)
        assertEquals(listOf("Приключения", "Триллер"), first.genres)
        assertEquals("TMDB", first.rating?.source)
        assertTrue(first.artwork.backdropUrl!!.endsWith("/t/p/w1280/yE766yhgg98tKwTKd8CyNvAtmn6.jpg"))
        val popular = requests.single { it.url.encodedPath.endsWith("movie/popular") }.url
        assertNull(popular.queryParameter("region"))
        assertEquals("ru-RU", popular.queryParameter("language"))
    }

    @Test
    fun `trending mixes movies and series with correct types`() = runBlocking {
        val items = provider().section("trending").items
        assertEquals(6, items.size)
        assertEquals(MediaType.MOVIE, items[0].id.type)
        assertEquals("Одиссея", items[0].title)
        assertEquals(MediaType.SERIES, items[1].id.type)
        assertEquals("Властелин колец: Кольца Власти", items[1].title)
    }

    @Test
    fun `genre lists are fetched once`() = runBlocking {
        val p = provider()
        p.section("movie_popular")
        p.section("trending")
        assertEquals(1, requests.count { it.url.encodedPath.endsWith("genre/movie/list") })
    }

    @Test
    fun `movie details`() = runBlocking {
        val d = provider().details(MediaId.tmdb(MediaType.MOVIE, 157336))
        assertEquals("Интерстеллар", d.summary.title)
        assertEquals("Interstellar", d.summary.originalTitle)
        assertEquals(2014, d.summary.year)
        assertEquals(LocalDate.of(2014, 11, 4), d.releaseDate)
        assertEquals("en", d.originalLanguage)
        assertEquals(169, d.runtimeMinutes)
        assertEquals("tt0816692", d.imdbId)
        assertEquals(listOf("Приключения", "Драма", "Фантастика"), d.summary.genres)
        assertTrue(d.seasons.isEmpty())
        assertEquals(null, d.lastAiredEpisode)
    }

    @Test
    fun `series details with specials and seasons`() = runBlocking {
        val d = provider().details(MediaId.tmdb(MediaType.SERIES, 1396))
        assertEquals("Во все тяжкие", d.summary.title)
        assertEquals("tt0903747", d.imdbId)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), d.seasons.map { it.number })
        assertEquals(16, d.seasons.last().episodeCount)
        val last = d.lastAiredEpisode!!
        assertEquals(EpisodeRef(d.id, 5, 16), last.ref)
        assertEquals("Фелина", last.name)
        assertEquals(LocalDate.of(2013, 9, 29), last.airDate)
        assertEquals(null, last.stillUrl)
    }

    @Test
    fun `series content rating uses the configured region`() = runBlocking {
        forced = 200 to """{
            "id":42,"name":"Сериал",
            "content_ratings":{"results":[{"iso_3166_1":"US","rating":"TV-MA"},{"iso_3166_1":"RU","rating":"16+"}]}
        }"""
        val d = provider().details(MediaId.tmdb(MediaType.SERIES, 42))
        assertEquals("16+", d.ageRating)
        assertTrue(d.studios.isEmpty())
        assertEquals("external_ids,credits,recommendations,content_ratings,images", requests.single().url.queryParameter("append_to_response"))
    }

    @Test
    fun `fallback names of seasons and episodes follow the catalog language`() = runBlocking {
        val cyrillic = Regex("[А-Яа-яЁё]")
        for ((language, season, episode) in listOf(Triple("en-US", "Season 2", "Episode 3"), Triple("ru-RU", "Сезон 2", "Серия 3"))) {
            val en = TmdbCatalogProvider(
                TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/")), language = language),
                OkHttpClient(),
            )
            forced = 200 to """{"id":42,"name":"Show","seasons":[{"season_number":2,"episode_count":5}]}"""
            assertEquals(season, en.details(MediaId.tmdb(MediaType.SERIES, 42)).seasons.single().name)
            forced = 200 to """{"id":42,"episodes":[{"episode_number":3,"season_number":2}]}"""
            assertEquals(episode, en.episodes(MediaId.tmdb(MediaType.SERIES, 42), 2).single().name)
            if (language == "en-US") assertTrue(!cyrillic.containsMatchIn(season + episode))
        }
    }

    @Test
    fun `episodes of a season`() = runBlocking {
        val eps = provider().episodes(MediaId.tmdb(MediaType.SERIES, 1396), 1)
        assertEquals(3, eps.size)
        assertEquals(1, eps[0].ref.episode)
        assertEquals("Пилот", eps[0].name)
    }

    @Test
    fun `errors are typed`() = runBlocking {
        forced = 401 to fixture("error-401.json")
        assertEquals(CatalogError.SourceUnauthorized(MediaId.TMDB), expectError { provider().section("movie_popular") })
        forced = 429 to "{}"
        assertTrue(expectError { provider().details(MediaId.tmdb(MediaType.MOVIE, 1)) } is CatalogError.RateLimited)
        forced = null
        assertEquals(CatalogError.NotFound, expectError { provider().details(MediaId.tmdb(MediaType.MOVIE, 999999999)) })
        assertEquals(CatalogError.NotConfigured, expectError { provider(credential = "").section("trending") })
    }

    @Test
    fun `v4 token goes to header, v3 key to query`() = runBlocking {
        provider(credential = "eyJhbGciOiJIUzI1NiJ9.e30.sig").details(MediaId.tmdb(MediaType.MOVIE, 157336))
        val r = requests.last()
        assertEquals("Bearer eyJhbGciOiJIUzI1NiJ9.e30.sig", r.headers["Authorization"])
        assertNull(r.url.queryParameter("api_key"))
    }

    @Test
    fun `unreachable server error does not carry the key`() = runBlocking {
        val url = server.url("/3/")
        server.close()
        val p = TmdbCatalogProvider(TmdbConfig("SECRETKEY0123456789abcdef0123456", apiHosts = listOf(url)), OkHttpClient())
        try {
            p.section("trending")
            fail()
        } catch (e: CatalogException) {
            assertEquals(CatalogError.Unreachable, e.error)
            assertFalse(generateSequence<Throwable>(e) { it.cause }.any { it.message.orEmpty().contains("SECRETKEY") })
        }
    }

    private fun lastQuery(path: String) = synchronized(requests) { requests.last { it.url.encodedPath.endsWith(path) } }.url

    @Test
    fun `discover maps filters to tmdb parameters`() = runBlocking {
        val p = provider()
        val page = p.discover(app.plasmatv.core.model.media.CatalogFilter(MediaType.MOVIE, genreId = "878", yearFrom = 2010, yearTo = 2019,
            country = "US", sort = app.plasmatv.core.model.media.CatalogSort.RATING), page = 2)
        assertTrue(page.items.isNotEmpty())
        val url = lastQuery("discover/movie")
        assertEquals("878", url.queryParameter("with_genres"))
        assertEquals("2010-01-01", url.queryParameter("primary_release_date.gte"))
        assertEquals("2019-12-31", url.queryParameter("primary_release_date.lte"))
        assertEquals("US", url.queryParameter("with_origin_country"))
        assertEquals("vote_average.desc", url.queryParameter("sort_by"))
        assertEquals("300", url.queryParameter("vote_count.gte"))
        assertEquals("2", url.queryParameter("page"))
        assertEquals("false", url.queryParameter("include_adult"))
    }

    @Test
    fun `rating and runtime filters use discover parameters and report the total`() = runBlocking {
        val page = provider().discover(app.plasmatv.core.model.media.CatalogFilter(MediaType.SERIES, minRating = 7.0,
            runtimeFrom = 30, runtimeTo = 60))
        val url = lastQuery("discover/tv")
        assertEquals("7.0", url.queryParameter("vote_average.gte"))
        assertEquals("150", url.queryParameter("vote_count.gte"))
        assertEquals("30", url.queryParameter("with_runtime.gte"))
        assertEquals("60", url.queryParameter("with_runtime.lte"))
        assertEquals("popularity.desc", url.queryParameter("sort_by"))
        assertEquals(20001, page.totalResults)
    }

    @Test
    fun `imdb id comes from the light external ids call and is validated`() = runBlocking {
        val p = provider()
        assertEquals("tt0816692", p.imdbId(MediaId.tmdb(MediaType.MOVIE, 157336)))
        assertNull("not an IMDb id", p.imdbId(MediaId.tmdb(MediaType.SERIES, 1396)))
        assertTrue(requests.none { it.url.queryParameter("append_to_response") != null })
    }

    @Test
    fun `no rating filter means no vote floor`() = runBlocking {
        provider().discover(app.plasmatv.core.model.media.CatalogFilter(MediaType.MOVIE))
        val url = lastQuery("discover/movie")
        assertNull(url.queryParameter("vote_count.gte"))
        assertNull(url.queryParameter("vote_average.gte"))
        assertNull(url.queryParameter("with_runtime.gte"))
    }

    @Test
    fun `newest series never include unreleased and bad country is ignored`() = runBlocking {
        provider().discover(app.plasmatv.core.model.media.CatalogFilter(MediaType.SERIES, country = "us&x=1",
            sort = app.plasmatv.core.model.media.CatalogSort.NEWEST))
        val url = lastQuery("discover/tv")
        assertEquals("first_air_date.desc", url.queryParameter("sort_by"))
        assertEquals(LocalDate.now().toString(), url.queryParameter("first_air_date.lte"))
        assertNull(url.queryParameter("with_origin_country"))
    }

    @Test
    fun `genres come from the cached lists`() = runBlocking {
        val p = provider()
        val movie = p.genres(MediaType.MOVIE)
        val tv = p.genres(MediaType.SERIES)
        assertTrue(movie.isNotEmpty() && tv.isNotEmpty())
        assertTrue(movie.all { it.id.toIntOrNull() != null && it.name.first().isUpperCase() })
        assertEquals(1, synchronized(requests) { requests.count { it.url.encodedPath.endsWith("genre/movie/list") } })
    }

    @Test
    fun `search keeps movies and series only, blank query does not hit the network`() = runBlocking {
        val p = provider()
        val page = p.search("  интерстеллар ")
        assertEquals(listOf(MediaId.tmdb(MediaType.MOVIE, 157336), MediaId.tmdb(MediaType.SERIES, 1396)), page.items.map { it.id })
        assertEquals("интерстеллар", lastQuery("search/multi").queryParameter("query"))
        assertTrue(page.hasMore)
        val before = synchronized(requests) { requests.size }
        assertTrue(p.search("   ").items.isEmpty())
        assertEquals(before, synchronized(requests) { requests.size })
    }
}

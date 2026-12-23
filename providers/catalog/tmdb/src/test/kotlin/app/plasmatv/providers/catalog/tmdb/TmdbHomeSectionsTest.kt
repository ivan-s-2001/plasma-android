package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaType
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Rows of the home screen beyond the four classic lists (A58): order, titles and the request each one makes. */
class TmdbHomeSectionsTest {
    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()
    private val clock = Clock.fixed(Instant.parse("2026-12-14T09:00:00Z"), ZoneId.of("Europe/Moscow"))

    private fun fixture(name: String) = requireNotNull(javaClass.classLoader.getResource("fixtures/tmdb/$name")).readText()

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                val name = when (request.url.encodedPath.removePrefix("/3/")) {
                    "genre/movie/list" -> "genre-movie-list.json"
                    "genre/tv/list" -> "genre-tv-list.json"
                    "trending/all/week" -> "trending-all-week.json"
                    "discover/tv" -> return MockResponse.Builder().code(200).body(
                        """{"page":1,"total_pages":2,"results":[{"id":42,"name":"Сериал","first_air_date":"2020-05-01"}]}""",
                    ).build()
                    "movie/now_playing", "movie/popular", "discover/movie" -> "movie-popular.json"
                    "collection/1241" -> return MockResponse.Builder().code(200).body(
                        """{"id":1241,"name":"Harry Potter Collection","parts":[{"id":2,"title":"Second","release_date":"2002-11-15"},{"id":1,"title":"First","release_date":"2001-11-16"},{"id":1,"title":"Duplicate","release_date":"2001-11-16"},{"id":3,"title":"Not released","release_date":"2030-01-01"},{"id":4,"title":"Adult","adult":true,"release_date":"2000-01-01"},{"id":5,"title":"Undated"}]}""",
                    ).build()
                    else -> return MockResponse.Builder().code(404).body(fixture("error-404.json")).build()
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(fixture(name)).build()
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun provider(language: String = "ru-RU", at: Clock = clock) = TmdbCatalogProvider(
        TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/")), language = language),
        OkHttpClient(), clock = at)

    private fun lastRequest(path: String) = synchronized(requests) { requests.last { it.url.encodedPath == "/3/$path" } }.url

    @Test fun `fresh regional selections lead the unified storefront and genres come last`() {
        val sections = provider().homeSections()
        val editorial = listOf("tv_ru_recent", "movie_ru_new", "tv_foreign_recent", "movie_foreign_new",
            "kp_ru_movies", "kp_ru_series", "kp_ru_mini", "kp_foreign_movies", "kp_foreign_series",
            "movie_now", "movie_trend_day", "movie_trend_week", "movie_upcoming",
            "movie_popular", "tv_popular", "movie_top", "tv_top")
        assertEquals(editorial, sections.take(editorial.size).map { it.id })
        assertEquals("Русские сериалы — новые серии", sections[0].title)
        assertEquals("Зарубежные фильмы — недавно вышли", sections[3].title)
        assertEquals(listOf("18","10751","14","36","27","10402","9648","10749"), sections.drop(editorial.size).mapNotNull { it.genreId })
        assertEquals(listOf("keyword_10349", "keyword_12377", "keyword_10873"), sections.filter { it.id.startsWith("keyword_") }.map { it.id })
        assertEquals(42, sections.size)
        assertEquals(TmdbCuratedHome.discover.map { it.id } + TmdbCuratedHome.franchises.map { it.sectionId },
            sections.drop(editorial.size + 8).filterNot { it.id.startsWith("keyword_") }.map { it.id })
        assertTrue(sections.take(editorial.size).all { it.genreId == null })
        assertEquals("ids are unique", sections.size, sections.map { it.id }.toSet().size)
        assertTrue("listing the home shelves must not issue HTTP", requests.isEmpty())
    }

    @Test fun `every row has an English title for an English catalog`() {
        val sections = provider("en-US").homeSections()
        assertTrue(sections.joinToString { it.title }, sections.none { it.title.any { c -> c in 'а'..'я' || c in 'А'..'Я' } })
        assertEquals("Watching now", sections.first { it.id == "movie_now" }.title)
        assertEquals("New international movies", sections.first { it.id == "movie_foreign_new" }.title)
        assertEquals("Drama", sections.first { it.id == "genre_18" }.title)
    }

    @Test fun `fresh films use distinct origins and windows without votes or watch provider gating`() = runBlocking {
        val p = provider()
        val page = p.section("movie_ru_new", 3)
        assertTrue(page.items.isNotEmpty() && page.items.all { it.id.type == MediaType.MOVIE })
        val ru = lastRequest("discover/movie")
        assertEquals("RU", ru.queryParameter("with_origin_country"))
        assertEquals("2026-09-16", ru.queryParameter("primary_release_date.gte"))
        assertEquals("3", ru.queryParameter("page"))
        p.section("movie_foreign_new", 2)
        val foreign = lastRequest("discover/movie")
        assertEquals("US|GB|KR|FR", foreign.queryParameter("with_origin_country"))
        assertEquals("2026-10-16", foreign.queryParameter("primary_release_date.gte"))
        assertEquals("2", foreign.queryParameter("page"))
        for (url in listOf(ru, foreign)) {
            assertEquals("2026-12-14", url.queryParameter("primary_release_date.lte"))
            assertEquals("popularity.desc", url.queryParameter("sort_by"))
            assertEquals("false", url.queryParameter("include_adult"))
            listOf("region", "with_original_language", "vote_count.gte", "watch_region",
                "with_watch_monetization_types", "with_watch_providers")
                .forEach { assertNull(it, url.queryParameter(it)) }
        }
        assertEquals(2, requests.count { it.url.encodedPath == "/3/discover/movie" })
    }

    @Test fun `recent series include returning shows, distinguish origin and exclude news formats`() = runBlocking {
        val p = provider()
        val page = p.section("tv_ru_recent", 2)
        assertEquals("Сериал", page.items.single().title)
        assertEquals(2020, page.items.single().year)
        assertTrue(page.items.all { it.id.type == MediaType.SERIES })
        val ru = lastRequest("discover/tv")
        assertEquals("RU", ru.queryParameter("with_origin_country"))
        assertEquals("2", ru.queryParameter("page"))
        p.section("tv_foreign_recent")
        val foreign = lastRequest("discover/tv")
        assertEquals("US|GB|KR|FR", foreign.queryParameter("with_origin_country"))
        for (url in listOf(ru, foreign)) {
            assertEquals("2026-12-01", url.queryParameter("air_date.gte"))
            assertEquals("2026-12-14", url.queryParameter("air_date.lte"))
            assertEquals("Europe/Moscow", url.queryParameter("timezone"))
            assertEquals("10763,10764,10767", url.queryParameter("without_genres"))
            assertNull(url.queryParameter("first_air_date.gte"))
            assertNull(url.queryParameter("vote_count.gte"))
        }
        assertEquals(2, requests.count { it.url.encodedPath == "/3/discover/tv" })
    }

    @Test fun `popular domestic and foreign shelves use rolling year with separate film and series dates`() = runBlocking {
        val p = provider()
        val rows = listOf(
            Triple("movie_ru_popular", "RU", "movie"), Triple("tv_ru_popular", "RU", "tv"),
            Triple("movie_foreign_popular", "US|GB|KR|FR", "movie"), Triple("tv_foreign_popular", "US|GB|KR|FR", "tv"),
        )
        for ((id, origins, media) in rows) {
            p.section(id)
            val url = lastRequest("discover/$media")
            val field = if (media == "movie") "primary_release_date" else "first_air_date"
            assertEquals(origins, url.queryParameter("with_origin_country"))
            assertEquals("2025-12-15", url.queryParameter("$field.gte"))
            assertEquals("2026-12-14", url.queryParameter("$field.lte"))
            assertEquals("popularity.desc", url.queryParameter("sort_by"))
            assertNull(url.queryParameter("with_original_language"))
        }
    }

    @Test fun `Soviet classics use production era without equating country to language`() = runBlocking {
        provider().section("movie_su_classics")
        val url = lastRequest("discover/movie")
        assertEquals("SU", url.queryParameter("with_origin_country"))
        assertEquals("1991-12-26", url.queryParameter("primary_release_date.lte"))
        assertNull(url.queryParameter("with_original_language"))
    }

    @Test fun `now playing uses original Lampa endpoint without regional filtering`() = runBlocking {
        val page = provider().section("movie_now", 2)
        assertTrue(page.items.isNotEmpty() && page.items.all { it.id.type == MediaType.MOVIE })
        val url = lastRequest("movie/now_playing")
        assertNull(url.queryParameter("region"))
        assertEquals("2", url.queryParameter("page"))
        assertNull(url.queryParameter("with_origin_country"))
    }

    @Test fun `home release types are metadata without watch availability filters`() = runBlocking {
        provider().section("movie_digital")
        val url = lastRequest("discover/movie")
        assertEquals("4|5|6", url.queryParameter("with_release_type"))
        assertEquals("2026-09-16", url.queryParameter("release_date.gte"))
        assertEquals("2026-12-14", url.queryParameter("release_date.lte"))
        assertNull(url.queryParameter("watch_region"))
        assertNull(url.queryParameter("with_watch_providers"))
    }

    @Test fun `rating shelves reserve vote floors for ranked lists`() = runBlocking {
        val p = provider()
        p.section("movie_year_top")
        p.section("tv_year_top")
        for ((media, field, votes) in listOf(Triple("movie", "primary_release_date", "25"),
            Triple("tv", "first_air_date", "15"))) {
            val url = lastRequest("discover/$media")
            assertEquals("2025-12-15", url.queryParameter("$field.gte"))
            assertEquals("2026-12-14", url.queryParameter("$field.lte"))
            assertEquals("7", url.queryParameter("vote_average.gte"))
            assertEquals(votes, url.queryParameter("vote_count.gte"))
            assertEquals("vote_average.desc", url.queryParameter("sort_by"))
            assertNull(url.queryParameter("with_origin_country"))
        }
    }

    @Test fun `curated network and country shelves use metadata without watch availability or language filters`() = runBlocking {
        val p = provider()
        for ((id, key, value) in listOf(
            Triple("network_3827", "with_networks", "3827"),
            Triple("network_213", "with_networks", "213"),
            Triple("network_2493", "with_networks", "2493"),
            Triple("network_49", "with_networks", "49"),
            Triple("series_origin_KR", "with_origin_country", "KR"),
            Triple("series_origin_TR", "with_origin_country", "TR"),
        )) {
            assertTrue(p.section(id, 2).items.all { it.id.type == MediaType.SERIES })
            val url = lastRequest("discover/tv")
            assertEquals(value, url.queryParameter(key))
            assertEquals("2", url.queryParameter("page"))
            assertEquals("popularity.desc", url.queryParameter("sort_by"))
            assertEquals("10763,10764,10767", url.queryParameter("without_genres"))
            listOf("watch_region", "with_watch_providers", "with_original_language").forEach {
                assertNull(it, url.queryParameter(it))
            }
        }
        assertEquals(6, requests.count { it.url.encodedPath == "/3/discover/tv" })
    }

    @Test fun `studio and editorial selections use film filters and genuine rating thresholds`() = runBlocking {
        val p = provider()
        for (id in listOf("3", "10342")) {
            p.section("animation_studio_$id", 2)
            val url = lastRequest("discover/movie")
            assertEquals(id, url.queryParameter("with_companies"))
            assertEquals("16", url.queryParameter("with_genres"))
            assertEquals("2", url.queryParameter("page"))
        }
        p.section("ranked_thriller_5y")
        val film = lastRequest("discover/movie")
        assertEquals("53", film.queryParameter("with_genres"))
        assertEquals("2021-12-15", film.queryParameter("primary_release_date.gte"))
        assertEquals("2026-12-14", film.queryParameter("primary_release_date.lte"))
        p.section("ranked_crime_tv_5y")
        val series = lastRequest("discover/tv")
        assertEquals("80", series.queryParameter("with_genres"))
        assertEquals("2021-12-15", series.queryParameter("first_air_date.gte"))
        assertEquals("2026-12-14", series.queryParameter("first_air_date.lte"))
        p.section("curated_classics")
        val classics = lastRequest("discover/movie")
        assertEquals("1979-12-31", classics.queryParameter("primary_release_date.lte"))
        p.section("curated_feature_animation")
        val animation = lastRequest("discover/movie")
        assertEquals("16", animation.queryParameter("with_genres"))
        assertEquals("60", animation.queryParameter("with_runtime.gte"))
        for (url in listOf(film, series, classics, animation)) {
            assertEquals("vote_average.desc", url.queryParameter("sort_by"))
            assertEquals("500", url.queryParameter("vote_count.gte"))
            assertEquals("false", url.queryParameter("include_adult"))
        }
    }

    @Test fun `franchises load only on demand and contain unique released films in chronological order`() = runBlocking {
        val p = provider()
        assertTrue(p.homeSections().any { it.id == "franchise_1241" })
        assertTrue(requests.isEmpty())
        val page = p.section("franchise_1241")
        assertEquals(listOf("1", "2"), page.items.map { it.id.value })
        assertEquals(1, page.totalPages)
        assertTrue(page.items.all { it.id.type == MediaType.MOVIE })
        assertTrue(p.section("franchise_1241", 2).items.isEmpty())
        assertEquals(1, requests.size)
        assertEquals("/3/collection/1241", lastRequest("collection/1241").encodedPath)
    }

    @Test fun `bounded daily rotation exposes all original genres and keywords with stable IDs`() {
        val days = (0..18).map { day ->
            val at = Clock.offset(clock, java.time.Duration.ofDays(day.toLong()))
            provider(at = at).homeSections().map { it.id }.also { ids ->
                assertEquals(8, ids.count { it.startsWith("genre_") })
                assertEquals(3, ids.count { it.startsWith("keyword_") })
                assertEquals(42, ids.size)
                assertEquals(ids, provider(at = at).homeSections().map { it.id })
            }
        }
        assertEquals(19, days.flatten().filter { it.startsWith("genre_") }.toSet().size)
        assertEquals(15, days.flatten().filter { it.startsWith("keyword_") }.toSet().size)
        assertTrue(requests.isEmpty())
    }

    @Test fun `hidden Lampa genre and keyword recipes remain addressable`() = runBlocking {
        val p = provider()
        assertTrue(p.homeSections().none { it.id == "genre_12" || it.id == "keyword_9882" })
        p.section("genre_12")
        assertEquals("12", lastRequest("discover/movie").queryParameter("with_genres"))
        p.section("keyword_9882")
        assertEquals("9882", lastRequest("discover/movie").queryParameter("with_keywords"))
    }

    @Test fun `a genre row is the popular titles of that genre`() = runBlocking {
        val page = provider().section("genre_878", 1)
        assertTrue(page.items.all { it.id.type == MediaType.MOVIE })
        val url = lastRequest("discover/movie")
        assertEquals("878", url.queryParameter("with_genres"))
        assertEquals("popularity.desc", url.queryParameter("sort_by"))
        assertNull(url.queryParameter("vote_count.gte"))
    }

    @Test fun `yearly sections remain addressable without a Kinopoisk key`() = runBlocking {
        val p = provider()
        assertTrue(p.homeSections().any { it.id == "kp_ru_mini" })
        assertTrue(p.section("kp_ru_mini").items.isNotEmpty())
        val query = lastRequest("discover/tv")
        assertEquals("2", query.queryParameter("with_type"))
        assertEquals("RU", query.queryParameter("with_origin_country"))
        assertTrue(requests.none { it.url.encodedPath.startsWith("/api/") })
    }
}

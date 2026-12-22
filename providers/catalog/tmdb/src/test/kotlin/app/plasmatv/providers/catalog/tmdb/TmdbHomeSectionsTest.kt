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
                    else -> return MockResponse.Builder().code(404).body(fixture("error-404.json")).build()
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(fixture(name)).build()
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun provider(language: String = "ru-RU") = TmdbCatalogProvider(
        TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/")), language = language),
        OkHttpClient(), clock = clock)

    private fun lastRequest(path: String) = synchronized(requests) { requests.last { it.url.encodedPath == "/3/$path" } }.url

    @Test fun `fresh regional selections lead the unified storefront and genres come last`() {
        val sections = provider().homeSections()
        val editorial = listOf("tv_ru_recent", "movie_ru_new", "tv_foreign_recent", "movie_foreign_new",
            "movie_now", "movie_trend_day", "movie_trend_week", "movie_upcoming",
            "movie_popular", "tv_popular", "movie_top", "tv_top")
        assertEquals(editorial, sections.take(editorial.size).map { it.id })
        assertEquals("Русские сериалы — новые серии", sections[0].title)
        assertEquals("Зарубежные фильмы — недавно вышли", sections[3].title)
        assertEquals(listOf("28","12","16","35","80","99","18","10751","14","36","27","10402","9648","10749","878","10770","53","10752","37"), sections.drop(editorial.size).mapNotNull { it.genreId })
        assertEquals(15, sections.count { it.id.startsWith("keyword_") })
        assertTrue(sections.drop(editorial.size).all { it.type == MediaType.MOVIE })
        assertTrue(sections.take(editorial.size).all { it.genreId == null })
        assertEquals("ids are unique", sections.size, sections.map { it.id }.toSet().size)
        assertTrue("listing the home shelves must not issue HTTP", requests.isEmpty())
    }

    @Test fun `every row has an English title for an English catalog`() {
        val sections = provider("en-US").homeSections()
        assertTrue(sections.joinToString { it.title }, sections.none { it.title.any { c -> c in 'а'..'я' || c in 'А'..'Я' } })
        assertEquals("Watching now", sections.first { it.id == "movie_now" }.title)
        assertEquals("New international movies", sections.first { it.id == "movie_foreign_new" }.title)
        assertEquals("Action", sections.first { it.id == "genre_28" }.title)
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

    @Test fun `a genre row is the popular titles of that genre`() = runBlocking {
        val page = provider().section("genre_878", 1)
        assertTrue(page.items.all { it.id.type == MediaType.MOVIE })
        val url = lastRequest("discover/movie")
        assertEquals("878", url.queryParameter("with_genres"))
        assertEquals("popularity.desc", url.queryParameter("sort_by"))
        assertNull(url.queryParameter("vote_count.gte"))
    }
}

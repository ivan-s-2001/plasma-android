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
                    "movie/now_playing", "movie/popular", "discover/movie", "tv/on_the_air" -> "movie-popular.json"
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

    @Test fun `rows come in the order the owner chose, genres last`() {
        val sections = provider().homeSections()
        assertEquals(listOf("trending", "movie_now", "movie_popular", "tv_popular", "tv_on_air", "movie_new", "movie_top", "tv_top"),
            sections.take(8).map { it.id })
        assertEquals(listOf("В тренде за неделю", "Сейчас в кино", "Популярные фильмы", "Популярные сериалы", "Новые серии в эфире",
            "Новинки фильмов", "Лучшие фильмы", "Лучшие сериалы"), sections.take(8).map { it.title })
        val genres = sections.drop(8)
        assertEquals(7, genres.size)
        assertEquals(listOf("28", "35", "18", "878", "27", "16", "99"), genres.map { it.genreId })
        assertEquals(listOf("Боевики", "Комедии", "Драмы", "Фантастика", "Ужасы", "Мультфильмы", "Документальные"), genres.map { it.title })
        assertTrue(genres.all { it.type == MediaType.MOVIE })
        assertTrue(sections.take(8).all { it.genreId == null })
        assertEquals("ids are unique", sections.size, sections.map { it.id }.toSet().size)
    }

    @Test fun `every row has an English title for an English catalog`() {
        val sections = provider("en-US").homeSections()
        assertTrue(sections.joinToString { it.title }, sections.none { it.title.any { c -> c in 'а'..'я' || c in 'А'..'Я' } })
        assertEquals("Now in theaters", sections[1].title)
        assertEquals("Action", sections[8].title)
    }

    @Test fun `now playing is regional and takes the page`() = runBlocking {
        val page = provider().section("movie_now", 2)
        assertTrue(page.items.isNotEmpty() && page.items.all { it.id.type == MediaType.MOVIE })
        val url = lastRequest("movie/now_playing")
        assertEquals("RU", url.queryParameter("region"))
        assertEquals("2", url.queryParameter("page"))
    }

    @Test fun `series on the air carry the time zone of the device and no region`() = runBlocking {
        val items = provider().section("tv_on_air").items
        assertTrue(items.isNotEmpty())
        assertEquals("Europe/Moscow", lastRequest("tv/on_the_air").queryParameter("timezone"))
        assertNull(lastRequest("tv/on_the_air").queryParameter("region"))
    }

    @Test fun `new movies are the newest released ones with at least 300 votes`() = runBlocking {
        provider().section("movie_new", 3)
        val url = lastRequest("discover/movie")
        assertEquals("primary_release_date.desc", url.queryParameter("sort_by"))
        assertEquals("2026-12-14", url.queryParameter("primary_release_date.lte"))
        assertEquals("300", url.queryParameter("vote_count.gte"))
        assertEquals("false", url.queryParameter("include_adult"))
        assertEquals("3", url.queryParameter("page"))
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

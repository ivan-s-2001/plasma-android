package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.MediaType
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Subgenres: the built-in set (no network) and its use in discover (`with_keywords`). */
class TmdbSubgenresTest {
    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()

    private fun fixture(name: String) =
        requireNotNull(javaClass.classLoader.getResource("fixtures/tmdb/$name")).readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                val name = when (request.url.encodedPath.removePrefix("/3/")) {
                    "genre/movie/list" -> "genre-movie-list.json"
                    "genre/tv/list" -> "genre-tv-list.json"
                    "discover/movie", "discover/tv" -> "movie-popular.json"
                    else -> return MockResponse.Builder().code(404).body(fixture("error-404.json")).build()
                }
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(fixture(name)).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun provider(language: String = "ru-RU", credential: String = "0123456789abcdef0123456789abcdef") = TmdbCatalogProvider(
        TmdbConfig(credential, apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/")), language = language),
        OkHttpClient(),
    )

    private fun lastQuery(path: String) = synchronized(requests) { requests.last { it.url.encodedPath.endsWith(path) } }.url

    @Test
    fun `the built-in set holds the approved draft rows`() {
        val movie = TmdbSubgenres.rows(MediaType.MOVIE)
        val series = TmdbSubgenres.rows(MediaType.SERIES)
        assertEquals(73, movie.size)
        assertEquals(54, series.size)
        assertEquals(127, movie.size + series.size)
        (movie + series).forEach { row ->
            assertTrue(row.id > 0)
            assertTrue(row.keywordIds.isNotEmpty() && row.keywordIds.all { it > 0 })
            assertTrue(row.nameRu.isNotBlank() && row.nameEn.isNotBlank())
        }
    }

    @Test
    fun `every genre of the draft table has three to six rows without duplicates`() {
        val docGenres = listOf(
            MediaType.MOVIE to listOf(28, 12, 16, 35, 80, 99, 18, 10751, 14, 36, 27, 10402, 9648, 10749, 878, 10770, 53, 10752, 37),
            MediaType.SERIES to listOf(10759, 16, 35, 80, 99, 18, 10751, 10762, 9648, 10764, 10765, 10766, 10767, 10768),
        )
        for ((type, genres) in docGenres) {
            for (genre in genres) {
                val rows = TmdbSubgenres.rows(type, genre)
                assertTrue("genre $genre of $type is empty", rows.isNotEmpty())
                assertTrue("genre $genre of $type has ${rows.size} rows", rows.size in 3..6)
                assertEquals(rows.size, rows.distinctBy { it.id }.size)
            }
        }
    }

    @Test
    fun `subgenres are non-empty for doc genres and echo the genre id`() = runBlocking {
        val movieAction = provider().subgenres(MediaType.MOVIE, "28")
        assertEquals(listOf("Боевые искусства", "Супергерои", "Шпионские", "Месть"), movieAction.map { it.name })
        assertEquals(listOf("779", "9715", "470", "9748"), movieAction.map { it.id })
        assertTrue(movieAction.all { it.genreId == "28" })
        val seriesAction = provider().subgenres(MediaType.SERIES, "10759")
        assertEquals(listOf("Боевые искусства", "Супергерои", "Шпионские", "Выживание"), seriesAction.map { it.name })
        assertEquals("779", seriesAction.first().id)
        // No requests: the set is built in, unlike genre names.
        assertTrue(synchronized(requests) { requests.isEmpty() })
    }

    @Test
    fun `english catalog language capitalizes the keyword names`() = runBlocking {
        val rows = provider(language = "en-US").subgenres(MediaType.MOVIE, "28")
        assertEquals(listOf("Martial arts", "Superhero", "Spy", "Revenge"), rows.map { it.name })
    }

    @Test
    fun `genres without subgenres give an empty list`() = runBlocking {
        val p = provider()
        // «Нет» rows of the draft: series News and series Western.
        assertTrue(p.subgenres(MediaType.SERIES, "10763").isEmpty())
        assertTrue(p.subgenres(MediaType.SERIES, "37").isEmpty())
        // Movie-only genre id asked as series and genres unknown to TMDB lists.
        assertTrue(p.subgenres(MediaType.SERIES, "10402").isEmpty())
        assertTrue(p.subgenres(MediaType.MOVIE, "999999").isEmpty())
        assertTrue(p.subgenres(MediaType.MOVIE, "не-число").isEmpty())
    }

    @Test
    fun `discover sends the subgenre keywords with the genre`() = runBlocking {
        provider().discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "779"))
        val url = lastQuery("discover/movie")
        assertEquals("28", url.queryParameter("with_genres"))
        assertEquals("779", url.queryParameter("with_keywords"))
    }

    @Test
    fun `with_keywords joins several ids with a pipe`() {
        // TMDB reads `|` as OR and `,` as AND; today every row has one id, so the join is guarded directly.
        assertEquals("779|9715", TmdbSubgenres.withKeywordsParameter(listOf(779L, 9715L)))
        assertEquals("779", TmdbSubgenres.withKeywordsParameter(listOf(779L)))
    }

    @Test
    fun `discover keeps a subgenre without a genre`() = runBlocking {
        // «Дружба» (6054) exists for series; without a genre the keywords still filter the type.
        provider().discover(CatalogFilter(MediaType.SERIES, subgenreId = "6054"))
        val url = lastQuery("discover/tv")
        assertEquals("6054", url.queryParameter("with_keywords"))
        assertEquals(null, url.queryParameter("with_genres"))
        assertEquals(listOf(6054L), TmdbSubgenres.keywordsOf(MediaType.SERIES, null, "6054"))
    }

    @Test
    fun `unknown subgenre ids are contract errors before the network and the key check`() = runBlocking {
        val p = provider()
        // Unknown to the type entirely.
        assertEquals(CatalogError.NotFound, expectError { p.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "999999")) })
        // Known for the type but not inside this genre.
        assertEquals(CatalogError.NotFound, expectError { p.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "1956")) })
        // Not a number.
        assertEquals(CatalogError.NotFound, expectError { p.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "супергерои")) })
        // Movie-only subgenre asked for series.
        assertEquals(CatalogError.NotFound, expectError { p.discover(CatalogFilter(MediaType.SERIES, subgenreId = "14544")) })
        // The set is built in: nothing reached the server while the ids were being rejected.
        assertTrue(synchronized(requests) { requests.isEmpty() })
        // The contract error also wins over a missing key, which would otherwise answer NotConfigured.
        assertEquals(CatalogError.NotFound, expectError {
            provider(credential = "").discover(CatalogFilter(MediaType.MOVIE, subgenreId = "999999"))
        })
    }

    private suspend fun expectError(block: suspend () -> Unit): CatalogError {
        try {
            block()
        } catch (e: CatalogException) {
            return e.error
        }
        throw AssertionError("expected CatalogException")
    }
}

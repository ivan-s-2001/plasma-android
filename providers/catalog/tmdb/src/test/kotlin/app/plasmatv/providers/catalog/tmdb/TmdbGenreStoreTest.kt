package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.MediaType
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Genre lists are kept on the device (A58): names change rarely, and every row needs them before its first card. */
class TmdbGenreStoreTest {
    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()
    private var online = true
    private val now = Instant.parse("2026-12-14T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private class FakeStore(var saved: Pair<String, Long>? = null) : TmdbGenreStore {
        var writes = 0
        override suspend fun read() = saved
        override suspend fun write(json: String, atMs: Long) { writes++; saved = json to atMs }
    }

    private fun fixture(name: String) = requireNotNull(javaClass.classLoader.getResource("fixtures/tmdb/$name")).readText()

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                if (!online) return MockResponse.Builder().code(503).build()
                return when (request.url.encodedPath.removePrefix("/3/")) {
                    "genre/movie/list" -> MockResponse.Builder().body(fixture("genre-movie-list.json")).build()
                    "genre/tv/list" -> MockResponse.Builder().body(fixture("genre-tv-list.json")).build()
                    else -> MockResponse.Builder().code(404).body(fixture("error-404.json")).build()
                }
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun provider(store: TmdbGenreStore?) = TmdbCatalogProvider(
        TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/"))),
        OkHttpClient(), clock = clock, genreStore = store)

    private fun genreRequests() = synchronized(requests) { requests.count { it.url.encodedPath.contains("genre/") } }

    @Test fun `the first start asks TMDB and keeps both lists`() = runBlocking {
        val store = FakeStore()
        val names = provider(store).genres(MediaType.MOVIE).map { it.name }
        assertTrue(names.isNotEmpty())
        assertEquals(2, genreRequests())
        assertEquals(1, store.writes)
        assertEquals(now.toEpochMilli(), store.saved!!.second)
    }

    @Test fun `a restart within a day needs no request for the genres`() = runBlocking {
        val store = FakeStore()
        val first = provider(store).genres(MediaType.MOVIE)
        val before = genreRequests()
        val second = provider(store).genres(MediaType.MOVIE)
        assertEquals(before, genreRequests())
        assertEquals(first, second)
        assertEquals(provider(store).genres(MediaType.SERIES).map { it.id }, provider(FakeStore(store.saved)).genres(MediaType.SERIES).map { it.id })
        assertEquals(1, store.writes)
    }

    @Test fun `a list older than a day is asked for again and replaced`() = runBlocking {
        val store = FakeStore()
        provider(store).genres(MediaType.MOVIE)
        store.saved = store.saved!!.first to now.minus(Duration.ofHours(25)).toEpochMilli()
        val before = genreRequests()
        provider(store).genres(MediaType.MOVIE)
        assertEquals(before + 2, genreRequests())
        assertEquals(2, store.writes)
        assertEquals(now.toEpochMilli(), store.saved!!.second)
    }

    @Test fun `an old list serves when the network is gone, no list at all is an error`() = runBlocking {
        val store = FakeStore()
        provider(store).genres(MediaType.MOVIE)
        store.saved = store.saved!!.first to now.minus(Duration.ofDays(40)).toEpochMilli()
        online = false
        assertTrue(provider(store).genres(MediaType.MOVIE).isNotEmpty())
        try {
            provider(FakeStore()).genres(MediaType.MOVIE)
            fail("expected CatalogException")
        } catch (e: CatalogException) {
            assertEquals(CatalogError.HttpError(503), e.error)
        }
    }

    @Test fun `a damaged copy is ignored`() = runBlocking {
        val store = FakeStore("{not json" to now.toEpochMilli())
        assertTrue(provider(store).genres(MediaType.MOVIE).isNotEmpty())
        assertEquals(2, genreRequests())
        assertEquals(1, store.writes)
    }

    @Test fun `without a store nothing changes`() = runBlocking {
        provider(null).genres(MediaType.MOVIE)
        assertEquals(2, genreRequests())
    }
}

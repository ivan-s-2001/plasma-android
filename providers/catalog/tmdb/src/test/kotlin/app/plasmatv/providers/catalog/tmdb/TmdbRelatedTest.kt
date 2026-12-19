package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogSort
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `/recommendations` of one title for the personal row (docs/29-recommendations.md): light request, `/similar` as fallback. */
class TmdbRelatedTest {
    private lateinit var server: MockWebServer
    private val paths = mutableListOf<RecordedRequest>()
    private var recommendations = """{"page":1,"results":[{"id":2,"title":"Второй","genre_ids":[18],"vote_count":120,"vote_average":7.1},{"id":3,"title":"Третий"}]}"""
    private var similar = """{"page":1,"results":[{"id":9,"title":"Похожий"}]}"""

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(paths) { paths += request }
                val body = when (request.url.encodedPath.removePrefix("/3/")) {
                    "genre/movie/list" -> """{"genres":[{"id":18,"name":"драма"}]}"""
                    "genre/tv/list" -> """{"genres":[]}"""
                    "movie/1/recommendations" -> recommendations
                    "movie/1/similar" -> similar
                    "movie/1" -> """{"id":1,"title":"Часть 1","belongs_to_collection":{"id":77,"name":"Серия"}}"""
                    "movie/2" -> """{"id":2,"title":"Одиночный"}"""
                    "collection/77" -> """{"id":77,"name":"Серия","parts":[{"id":1},{"id":5},{"id":9}]}"""
                    "discover/movie" -> """{"page":1,"total_pages":1,"results":[]}"""
                    else -> return MockResponse.Builder().code(404).body("{}").build()
                }
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun provider() = TmdbCatalogProvider(
        TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/")), imageHosts = listOf(server.url("/t/p/"))), OkHttpClient())

    private val movie = MediaId.tmdb(MediaType.MOVIE, 1)

    @Test fun relatedKeepsTmdbOrderAndVotes() = runBlocking {
        val items = provider().related(movie)
        assertEquals(listOf(2L, 3L), items.map { it.id.value.toLong() })
        assertEquals(listOf("Драма"), items[0].genres)
        assertEquals(120, items[0].rating?.votes)
        // Only the light request: no card data, one page.
        val call = paths.single { it.url.encodedPath.endsWith("/recommendations") }
        assertEquals("1", call.url.queryParameter("page"))
        assertEquals(null, call.url.queryParameter("append_to_response"))
        assertFalse(paths.any { it.url.encodedPath.endsWith("/similar") })
    }

    @Test fun emptyRecommendationsFallBackToSimilar() = runBlocking {
        recommendations = """{"page":1,"results":[]}"""
        assertEquals(listOf(9L), provider().related(movie).map { it.id.value.toLong() })
    }

    @Test fun forYouSortAsksForPopularity() = runBlocking {
        provider().discover(CatalogFilter(MediaType.MOVIE, sort = CatalogSort.FOR_YOU))
        assertEquals("popularity.desc", paths.single { it.url.encodedPath.endsWith("discover/movie") }.url.queryParameter("sort_by"))
    }

    @Test fun collectionOfAMovieIsOneLightRequest() = runBlocking {
        assertEquals(77L, provider().collectionIdOf(movie))
        assertEquals(null, provider().collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 2)))
        val call = paths.first { it.url.encodedPath.endsWith("/movie/1") }
        assertEquals(null, call.url.queryParameter("append_to_response"))
        // The second request of the pair: the ids of every part, each a movie.
        assertEquals(listOf(1L, 5L, 9L), provider().partsOf(77).map { it.value.toLong() })
        assertTrue(provider().partsOf(77).all { it.type == MediaType.MOVIE })
    }

    @Test fun seriesNeverAskTmdbForACollection() = runBlocking {
        assertEquals(null, provider().collectionIdOf(MediaId.tmdb(MediaType.SERIES, 1396)))
        assertTrue(paths.isEmpty())
    }

    @Test fun tmdbDeclaresTrendingAsSearchSuggestionsSectionAndDefersCollection() = runBlocking {
        val p = provider()
        assertEquals("trending", p.searchSuggestionsSectionId)
        val details = p.detailsWithoutCollection(movie)
        assertEquals(77L, details.collection?.id)
        assertTrue(details.collection!!.parts.isEmpty())
        assertFalse(paths.any { it.url.encodedPath.contains("/collection/") })
        val col = p.collection(77L)
        assertEquals(listOf(1L, 5L, 9L), col.parts.map { it.id.value.toLong() })
        assertEquals(1, paths.count { it.url.encodedPath.endsWith("/collection/77") })
    }
}

package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class UnifiedSearchTest {
    private fun title(id: MediaId, name: String = "Название", year: Int? = 2024, original: String? = "Title", imdb: String? = null) =
        MediaSummary(id, name, original, year, null, emptyList(), null, Artwork(null, null), externalImdbId = imdb)

    @Test fun matchingTitlesDoNotRewriteIdsOrCollapseRemakesOrConflictingImdbIds() {
        val primary = title(MediaId.tmdb(MediaType.MOVIE, 1))
        val kp = title(MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "4"))
        assertEquals(listOf(primary.id), mergeSearchResults(listOf(primary), listOf(kp)).map { it.id })
        assertEquals(2, mergeSearchResults(listOf(primary), listOf(kp.copy(year = 2023))).size)
        assertEquals(2, mergeSearchResults(listOf(primary), listOf(kp.copy(originalTitle = "Another"))).size)
        assertEquals(2, mergeSearchResults(listOf(primary.copy(externalImdbId = "tt1234567")), listOf(kp.copy(externalImdbId = "tt9876543"))).size)
        assertEquals(2, mergeSearchResults(listOf(primary), listOf(kp.copy(year = null))).size)
        assertEquals(2, mergeSearchResults(listOf(primary), listOf(kp.copy(id = kp.id.copy(type = MediaType.SERIES)))).size)
        assertEquals(3, mergeSearchResults(listOf(primary), listOf(kp, kp.copy(id = kp.id.copy(value = "5")))).size)
        assertEquals(2, mergeSearchResults(mergeSearchResults(listOf(primary), listOf(kp)), listOf(kp.copy(id = kp.id.copy(value = "5")))).size)
        assertEquals(1, mergeSearchResults(listOf(primary.copy(externalImdbId = "tt1234567")), listOf(kp.copy(title = "Other translation", externalImdbId = "tt1234567"))).size)
    }

    @Test fun unifiedWorldBrowseAndPopularShelfMergeCardsAndKeepSourceRank() = runBlocking {
        MockWebServer().use { server ->
            val seen = java.util.Collections.synchronizedList(mutableListOf<RecordedRequest>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    val body = when (request.url.encodedPath) {
                        "/3/discover/movie", "/3/movie/popular" -> """{"page":1,"total_pages":2,"total_results":50,"results":[{"id":11,"title":"Название","original_title":"Title","release_date":"2024-01-03","vote_average":7.7},{"id":12,"title":"Only TMDB","release_date":"2025-01-01"}]}"""
                        "/3/genre/movie/list", "/3/genre/tv/list" -> """{"genres":[]}"""
                        "/api/v2.2/films", "/api/v2.2/films/collections" -> """{"totalPages":3,"total":60,"items":[{"kinopoiskId":41,"type":"FILM","nameRu":"Название","nameOriginal":"Title","year":2024,"ratingKinopoisk":8.4},{"kinopoiskId":42,"type":"FILM","nameRu":"Только КП","year":2025}]}"""
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().code(200).body(body).build()
                }
            }
            server.start()
            val client = OkHttpClient()
            val kp = KinopoiskHomeProvider("test-kp", client, base = server.url("/"))
            val provider = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), client, kinopoiskHome = kp)
            for (page in listOf(provider.discover(CatalogFilter(MediaType.MOVIE), 1), provider.section("movie_popular", 1))) {
                assertEquals(listOf("11", "12", "42"), page.items.map { it.id.value })
                assertEquals(3, page.totalPages)
                assertNull(page.totalResults)
                assertEquals(8.4, page.items[0].ratingFrom("Кинопоиск")!!.value, 0.01)
                assertTrue(MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "41") in page.items[0].searchAliases)
            }
            assertFalse(provider.homeSections().any { it.id == "kp_popular_movies" || it.id == "kp_top_movies" })
            assertEquals(1, seen.count { it.url.encodedPath == "/3/discover/movie" })
            assertEquals(1, seen.count { it.url.encodedPath == "/api/v2.2/films" })
            assertEquals(1, seen.count { it.url.encodedPath == "/3/movie/popular" })
            assertEquals(1, seen.count { it.url.encodedPath == "/api/v2.2/films/collections" })
        }
    }

    @Test fun existingCatalogSearchUsesBothConfiguredSourcesAndOneRequestEach() = runBlocking {
        MockWebServer().use { server ->
            val seen = java.util.Collections.synchronizedList(mutableListOf<RecordedRequest>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    val body = when (request.url.encodedPath) {
                        "/3/search/multi" -> """{"page":1,"total_pages":2,"results":[{"id":11,"media_type":"movie","title":"Название","original_title":"Title","release_date":"2024-01-03","vote_average":7.7,"vote_count":100}]}"""
                        "/3/movie/11" -> """{"id":11,"title":"Название","original_title":"Title","release_date":"2024-01-03","vote_average":7.7,"vote_count":100,"external_ids":{"imdb_id":"tt1234567"}}"""
                        "/3/genre/movie/list", "/3/genre/tv/list" -> """{"genres":[]}"""
                        "/api/v2.2/films" -> """{"totalPages":3,"items":[{"kinopoiskId":41,"type":"FILM","nameRu":"Название","nameOriginal":"Title","year":2024,"ratingKinopoisk":8.4,"ratingImdb":7.5,"imdbId":"tt1234567"},{"kinopoiskId":42,"type":"TV_SERIES","nameRu":"Только КП","year":2025}]}"""
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().code(200).body(body).build()
                }
            }
            server.start()
            val client = OkHttpClient()
            val kp = KinopoiskHomeProvider("test-kp", client, base = server.url("/"))
            val provider = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), client, kinopoiskHome = kp)
            val adapters = app.plasmatv.core.catalog.CatalogAdapters(listOf(app.plasmatv.core.catalog.CatalogRegistration<Unit>(app.plasmatv.core.model.provider.AdapterInfo(MediaId.TMDB, "TMDB"), { Unit }, { provider })), cacheScope = { this })
            val page = adapters.catalog(Unit, MediaId.TMDB).search("Название", 1)
            assertEquals(3, page.totalPages)
            assertEquals(listOf("11", "42"), page.items.map { it.id.value })
            assertEquals(7.7, page.items[0].ratingFrom("TMDB")!!.value, 0.01)
            assertEquals(8.4, page.items[0].ratingFrom("Кинопоиск")!!.value, 0.01)
            assertEquals(7.5, page.items[0].ratingFrom("IMDb")!!.value, 0.01)
            assertEquals(java.time.LocalDate.parse("2024-01-03"), page.items[0].releaseDate)
            assertEquals(1, seen.count { it.url.encodedPath == "/3/search/multi" })
            assertEquals(1, seen.count { it.url.encodedPath == "/api/v2.2/films" })
            assertNull(seen.first { it.url.encodedPath == "/3/search/multi" }.headers["X-API-KEY"])
            assertNull(seen.first { it.url.encodedPath == "/api/v2.2/films" }.url.queryParameter("api_key"))
            val catalog = adapters.catalog(Unit, MediaId.TMDB)
            val details = catalog.details(MediaId.tmdb(MediaType.MOVIE, 11))
            assertNull(details.summary.ratingFrom("Кинопоиск"))
            assertEquals(0, seen.count { it.url.queryParameter("imdbId") == "tt1234567" })
            val enriched = CatalogDetailEnrichment(provider, kp).enrich(details)
            assertEquals(8.4, enriched.details.summary.ratingFrom("Кинопоиск")!!.value, 0.01)
            assertEquals(7.5, enriched.details.summary.ratingFrom("IMDb")!!.value, 0.01)
            assertEquals(MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "41"), enriched.verifiedCounterpart!!.id)
            catalog.details(details.id)
            assertEquals(1, seen.count { it.url.queryParameter("imdbId") == "tt1234567" })
        }
    }
}

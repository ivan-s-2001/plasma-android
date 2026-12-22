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

class CatalogDetailEnrichmentTest {
    @Test fun nativeStaffAndVerifiedTmdbMetadataEnrichOpenedSeriesWithoutChangingEpisodePlan() = runBlocking {
        MockWebServer().use { server ->
            val calls = mutableListOf<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    synchronized(calls) { calls += path }
                    val body = when (path) {
                        "/api/v2.2/films/91" -> """{"kinopoiskId":91,"type":"TV_SERIES","nameRu":"Сериал","ratingKinopoisk":8.4,"ratingImdb":7.8,"imdbId":"tt1234567"}"""
                        "/api/v2.2/films/91/seasons" -> """{"items":[{"number":1,"episodes":[{"episodeNumber":1,"releaseDate":"2020-01-01","nameRu":"Первая"}]}]}"""
                        "/api/v1/staff" -> {
                            assertEquals("91", request.url.queryParameter("filmId"))
                            """[{"staffId":1,"nameRu":"Актёр","professionKey":"ACTOR","description":"Герой"},{"staffId":2,"nameRu":"Режиссёр","professionKey":"DIRECTOR"}]"""
                        }
                        "/3/find/tt1234567" -> {
                            assertEquals("imdb_id", request.url.queryParameter("external_source"))
                            """{"movie_results":[{"id":999}],"tv_results":[{"id":42}]}"""
                        }
                        "/3/tv/42" -> """{"id":42,"name":"Other title","external_ids":{"imdb_id":"tt1234567"},"vote_average":7.2,"vote_count":100,"backdrop_path":"/wide.jpg","overview":"Описание","production_companies":[{"id":1,"name":"Studio"}],"seasons":[{"season_number":7,"episode_count":20}],"recommendations":{"results":[{"id":22,"name":"Другой сериал"}]}}"""
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().code(200).body(body).build()
                }
            }
            server.start()
            val client = OkHttpClient()
            val kp = KinopoiskHomeProvider("test-kp", client, base = server.url("/"))
            val tmdb = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), client)
            val id = MediaId(MediaId.KINOPOISK, MediaType.SERIES, "91")
            val base = kp.details(id)
            assertEquals(listOf("/api/v2.2/films/91", "/api/v2.2/films/91/seasons"), calls)
            val result = CatalogDetailEnrichment(tmdb, kp).enrich(base)
            val enriched = result.details
            assertEquals(id, enriched.id)
            assertEquals(base.seasons, enriched.seasons)
            assertEquals(base.lastAiredEpisode, enriched.lastAiredEpisode)
            assertEquals("Сериал", enriched.summary.title)
            assertEquals(8.4, enriched.summary.rating!!.value, 0.01)
            assertEquals(7.8, enriched.summary.ratingFrom("IMDb")!!.value, 0.01)
            assertEquals(7.2, enriched.summary.ratingFrom("TMDB")!!.value, 0.01)
            assertEquals(listOf("Режиссёр", "Актёр"), enriched.people.map { it.name })
            assertEquals("Описание", enriched.summary.overview)
            assertEquals(listOf("Studio"), enriched.studios)
            assertEquals(MediaId.tmdb(MediaType.SERIES, 22), enriched.recommendations.single().id)
            assertEquals(MediaId.tmdb(MediaType.SERIES, 42), result.verifiedCounterpart!!.id)
            assertEquals(5, calls.size)
        }
    }

    @Test fun mismatchedExternalIdCannotEnrichCardAndUntypedSimilarIsNotGuessed() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = when (request.url.encodedPath) {
                        "/api/v2.2/films/91" -> """{"kinopoiskId":91,"type":"FILM","nameRu":"Фильм","imdbId":"tt1234567"}"""
                        "/api/v1/staff" -> return MockResponse.Builder().code(404).build()
                        "/api/v2.2/films/91/similars" -> """{"items":[{"filmId":55,"nameRu":"Неизвестный тип"},{"filmId":56,"type":"TV_SERIES","nameRu":"Сериал"}]}"""
                        "/3/find/tt1234567" -> """{"movie_results":[{"id":42}]}"""
                        "/3/movie/42" -> """{"id":42,"title":"Other movie","external_ids":{"imdb_id":"tt7654321"},"vote_average":9.0}"""
                        else -> return MockResponse.Builder().code(404).build()
                    }
                    return MockResponse.Builder().code(200).body(body).build()
                }
            }
            server.start()
            val client = OkHttpClient()
            val kp = KinopoiskHomeProvider("test-kp", client, base = server.url("/"))
            val tmdb = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), client)
            val base = kp.details(MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "91"))
            val result = CatalogDetailEnrichment(tmdb, kp).enrich(base)
            assertNull(result.verifiedCounterpart)
            assertNull(result.details.summary.ratingFrom("TMDB"))
            assertEquals(base.id, result.details.id)
            assertEquals(listOf(MediaId(MediaId.KINOPOISK, MediaType.SERIES, "56")), result.details.recommendations.map { it.id })
        }
    }

    @Test fun ambiguousOrWrongTypeFindDoesNotOpenAnyCounterpartDetails() = runBlocking {
        MockWebServer().use { server ->
            val calls = mutableListOf<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    calls += request.url.encodedPath
                    return MockResponse.Builder().code(200).body("""{"movie_results":[{"id":1},{"id":2}],"tv_results":[]}""").build()
                }
            }
            server.start()
            val tmdb = TmdbCatalogProvider(TmdbConfig("0123456789abcdef0123456789abcdef", apiHosts = listOf(server.url("/3/"))), OkHttpClient())
            assertNull(tmdb.detailsByImdb(MediaType.MOVIE, "tt1234567"))
            assertNull(tmdb.detailsByImdb(MediaType.SERIES, "tt1234567"))
            assertEquals(listOf("/3/find/tt1234567", "/3/find/tt1234567"), calls)
        }
    }
}

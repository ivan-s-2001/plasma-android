package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.catalog.BackgroundCatalogLoad
import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.core.model.recommendations.TitleActivity
import app.plasmatv.providers.catalog.tmdb.TmdbCatalogProvider
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A60-5 JVM benchmark: counts HTTP requests to TMDB over a fake OkHttp transport
 * for «cold start of Home» and «language switch» before (raw Airing/Reco) vs after (shared cache).
 */
class SharedCatalogFetchBenchmarkTest {

    private class CountingTmdbTransport : Interceptor {
        val paths = CopyOnWriteArrayList<String>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val path = req.url.encodedPath.removePrefix("/3/")
            val lang = req.url.queryParameter("language") ?: "ru-RU"
            val append = req.url.queryParameter("append_to_response")
            paths += if (append != null) "$path?append ($lang)" else "$path ($lang)"
            val body = when {
                path == "genre/movie/list" -> """{"genres":[{"id":18,"name":"Драма"},{"id":28,"name":"Боевик"}]}"""
                path == "genre/tv/list" -> """{"genres":[{"id":18,"name":"Драма"},{"id":10765,"name":"Фантастика"}]}"""
                path == "trending/all/week" -> """{"page":1,"total_pages":1,"results":[{"id":10,"media_type":"movie","title":"Trend-$lang","genre_ids":[18],"vote_count":500,"vote_average":7.8}]}"""
                path == "movie/now_playing" -> """{"page":1,"total_pages":1,"results":[{"id":11,"title":"Now-$lang","genre_ids":[28],"vote_count":400,"vote_average":7.5}]}"""
                path == "discover/tv" -> """{"page":1,"total_pages":1,"results":[{"id":21,"name":"Air-$lang","genre_ids":[18],"vote_count":300,"vote_average":8.1}]}"""
                path == "movie/1" -> """{
                    "id":1,"title":"Movie1-$lang","release_date":"2021-05-01","vote_average":8.0,"vote_count":1000,
                    "genres":[{"id":18,"name":"Драма"}],
                    "belongs_to_collection":{"id":77,"name":"Saga-$lang"},
                    "recommendations":{"page":1,"total_pages":1,"results":[
                        {"id":101,"title":"RecM1-$lang","genre_ids":[18],"vote_count":500,"vote_average":7.6},
                        {"id":102,"title":"RecM2-$lang","genre_ids":[28],"vote_count":450,"vote_average":7.4}
                    ]}
                }"""
                path == "movie/2" -> """{
                    "id":2,"title":"Movie2-$lang","release_date":"2022-03-10","vote_average":7.7,"vote_count":800,
                    "genres":[{"id":28,"name":"Боевик"}],
                    "recommendations":{"page":1,"total_pages":1,"results":[
                        {"id":103,"title":"RecM3-$lang","genre_ids":[28],"vote_count":400,"vote_average":7.2}
                    ]}
                }"""
                path == "tv/10" -> """{
                    "id":10,"name":"Series10-$lang","first_air_date":"2020-01-01","vote_average":8.5,"vote_count":1200,
                    "genres":[{"id":18,"name":"Драма"}],
                    "seasons":[{"season_number":1,"episode_count":8,"name":"S1"}],
                    "last_episode_to_air":{"season_number":1,"episode_number":8,"name":"Ep8-$lang","air_date":"2026-12-10"},
                    "recommendations":{"page":1,"total_pages":1,"results":[
                        {"id":201,"name":"RecS1-$lang","genre_ids":[18],"vote_count":600,"vote_average":8.0}
                    ]}
                }"""
                path == "tv/11" -> """{
                    "id":11,"name":"Series11-$lang","first_air_date":"2023-06-01","vote_average":8.2,"vote_count":900,
                    "genres":[{"id":10765,"name":"Фантастика"}],
                    "seasons":[{"season_number":1,"episode_count":6,"name":"S1"}],
                    "last_episode_to_air":{"season_number":1,"episode_number":6,"name":"Ep6-$lang","air_date":"2026-12-12"},
                    "recommendations":{"page":1,"total_pages":1,"results":[
                        {"id":202,"name":"RecS2-$lang","genre_ids":[10765],"vote_count":500,"vote_average":7.9}
                    ]}
                }"""
                path == "collection/77" -> """{"id":77,"name":"Saga-$lang","parts":[{"id":1,"title":"Movie1-$lang","release_date":"2021-05-01"},{"id":101,"title":"RecM1-$lang","release_date":"2023-05-01"}]}"""
                path.endsWith("/recommendations") -> """{"page":1,"total_pages":1,"results":[{"id":301,"title":"LightRec-$lang","name":"LightRec-$lang","genre_ids":[18],"vote_count":400,"vote_average":7.5}]}"""
                else -> """{"page":1,"total_pages":1,"results":[]}"""
            }
            return Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun runScenario(shared: Boolean): Pair<List<String>, List<String>> = runBlocking {
        val transport = CountingTmdbTransport()
        val client = OkHttpClient.Builder().addInterceptor(transport).build()
        val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val adapters = CatalogAdapters<String>(
            registrations = listOf(
                CatalogRegistration(AdapterInfo(MediaId.TMDB, "TMDB"), configKey = { it }) { lang ->
                    TmdbCatalogProvider(
                        TmdbConfig(credential = "0123456789abcdef0123456789abcdef", language = lang),
                        client,
                        Dispatchers.IO,
                    )
                },
            ),
            cacheScope = { cacheScope },
        )

        val movie1 = MediaId.tmdb(MediaType.MOVIE, 1)
        val movie2 = MediaId.tmdb(MediaType.MOVIE, 2)
        val series10 = MediaId.tmdb(MediaType.SERIES, 10)
        val series11 = MediaId.tmdb(MediaType.SERIES, 11)
        val store = MemoryRecoStore()
        var lang = "ru-RU"
        val airingCache = if (shared) {
            SeriesAiringCache(store, clock = { 1_800_000_000_000L }, configGeneration = { lang }, language = { lang })
        } else {
            SeriesAiringCache(store, clock = { 1_800_000_000_000L })
        }
        val collectionIndex = CollectionIndex(store)

        suspend fun runPass(currentLang: String) {
            lang = currentLang
            val catalog = adapters.open(MediaId.TMDB, currentLang)!!
            val raw = adapters.raw(MediaId.TMDB, currentLang)!!
            val relatedSource: RelatedTitlesSource = if (shared) {
                adapters.relatedSource(MediaId.TMDB, currentLang)!!
            } else {
                raw as RelatedTitlesSource
            }
            val collectionSource: CollectionSource = if (shared) {
                adapters.collectionSource(MediaId.TMDB, currentLang)!!
            } else {
                val rawCol = raw as CollectionSource
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = rawCol.collectionIdOf(id)
                    override suspend fun partsOf(collectionId: Long): List<MediaId> =
                        catalog.collection(collectionId).parts.map { it.id }
                }
            }
            suspend fun airingLoad(id: MediaId) = if (shared) {
                adapters.freshDetails(MediaId.TMDB, currentLang, id, SeriesAiringCache.TTL_MS)!!
            } else {
                raw.details(id)
            }

            // 1. Home first-screen sections + Continue row (movie1, movie2, series10).
            coroutineScope {
                listOf(
                    async { catalog.section("trending", 1) },
                    async { catalog.section("movie_now", 1) },
                    async { catalog.section("tv_ru_recent", 1) },
                    async { catalog.details(movie1) },
                    async { catalog.details(movie2) },
                    async { catalog.details(series10) },
                ).awaitAll()
            }

            // 2. Home Up Next + Watch Next (series10 already loaded above, series11 new).
            coroutineScope {
                listOf(
                    async(BackgroundCatalogLoad) { airingCache.get(series10, allowStale = false) { airingLoad(series10) } },
                    async(BackgroundCatalogLoad) { airingCache.get(series11, allowStale = false) { airingLoad(series11) } },
                    async(BackgroundCatalogLoad) { catalog.details(movie1).summary },
                    async(BackgroundCatalogLoad) { catalog.details(series10).summary },
                    async(BackgroundCatalogLoad) { catalog.details(series11).summary },
                ).awaitAll()
            }

            // 3. Recommendations: RecoCalculator (related + genresOf) + CollectionResolver (movie1, movie2).
            val calc = RecoCalculator(
                store = store,
                source = RelatedTitlesSource { withContext(BackgroundCatalogLoad) { relatedSource.related(it) } },
                genresOf = { id -> withContext(BackgroundCatalogLoad) { catalog.details(id).summary.genres } },
                clock = { 1_800_000_000_000L },
                language = currentLang,
            )
            val inputs = RecoInputs(
                activities = listOf(
                    TitleActivity(movie1, bestFraction = 1.0f, started = true, lastEventMs = 1_800_000_000_000L),
                    TitleActivity(movie2, bestFraction = 1.0f, started = true, lastEventMs = 1_800_000_000_000L),
                    TitleActivity(series10, bestFraction = 1.0f, started = true, lastEventMs = 1_800_000_000_000L),
                    TitleActivity(series11, bestFraction = 1.0f, started = true, lastEventMs = 1_800_000_000_000L),
                ),
                seen = setOf(movie1, movie2, series10, series11),
            )
            calc.compute(inputs, emptyMap(), null, LocalDate.of(2026, 12, 15), "sig-$currentLang")
            withContext(BackgroundCatalogLoad) {
                CollectionResolver(collectionIndex, collectionSource).resolve(listOf(movie1, movie2), budget = 8)
            }
        }

        try {
            runPass("ru-RU")
            val coldStartRequests = transport.paths.toList()
            transport.paths.clear()

            // Language switch: ru-RU -> en-US (clear legacy airing store entry only when simulating forced reload,
            // while shared mode invalidates automatically via language check).
            if (!shared) {
                store.delete("${SeriesAiringCache.PREFIX}${series10.key}")
                store.delete("${SeriesAiringCache.PREFIX}${series11.key}")
            }
            runPass("en-US")
            val langSwitchRequests = transport.paths.toList()
            coldStartRequests to langSwitchRequests
        } finally {
            cacheScope.cancel()
        }
    }

    @Test
    fun `shared cache reduces TMDB HTTP requests on cold start and language switch`() {
        val (legacyCold, legacySwitch) = runScenario(shared = false)
        val (sharedCold, sharedSwitch) = runScenario(shared = true)

        println("A60-5 BENCHMARK coldStart: legacy=${legacyCold.size}, shared=${sharedCold.size}")
        println("  legacyCold: $legacyCold")
        println("  sharedCold: $sharedCold")
        println("A60-5 BENCHMARK langSwitch: legacy=${legacySwitch.size}, shared=${sharedSwitch.size}")
        println("  legacySwitch: $legacySwitch")
        println("  sharedSwitch: $sharedSwitch")

        // Cold start: eliminates duplicate tv/10 (Airing vs Continue), duplicate tv/11 (Airing vs WatchNext desc),
        // 4 /recommendations calls (reused from Details), and 2 movie/{id} collectionIdOf calls (reused from Details).
        assertEquals(18, legacyCold.size)
        assertEquals(10, sharedCold.size)
        assertTrue("shared cold start must make strictly fewer HTTP requests", sharedCold.size < legacyCold.size)

        // Language switch: same deduplication applies in en-US (collectionIndex already knows movie1/movie2 from ru-RU).
        assertEquals(16, legacySwitch.size)
        assertEquals(10, sharedSwitch.size)
        assertTrue("shared language switch must make strictly fewer HTTP requests", sharedSwitch.size < legacySwitch.size)
    }
}

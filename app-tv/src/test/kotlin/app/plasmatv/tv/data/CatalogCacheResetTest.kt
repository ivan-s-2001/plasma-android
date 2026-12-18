package app.plasmatv.tv.data

import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.core.catalog.isCatalogCacheInvalidated
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.Genre
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.Rating
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.home.HomePageCache
import app.plasmatv.tv.data.home.RoomGenreStore
import app.plasmatv.tv.data.recommendations.MemoryRecoStore
import app.plasmatv.tv.data.recommendations.PlaybackActivity
import app.plasmatv.tv.data.recommendations.RecoCalculator
import app.plasmatv.tv.data.recommendations.RecommendationsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogCacheResetTest {

    private data class TestConfig(val language: String, val proxy: String = "", val key: String = "k1")

    @Test
    fun `language change resets all catalog caches and failed english load never serves russian`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
        val catalogStore = MemoryRecoStore()
        val profileStore = MemoryRecoStore()
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val series = MediaId.tmdb(MediaType.SERIES, 2)
        val now = 1_800_000_000_000L

        var failEn = false
        var providerCreations = 0
        val adapters = CatalogAdapters<TestConfig>(
            registrations = listOf(
                CatalogRegistration(
                    info = AdapterInfo(MediaId.TMDB, "TMDB"),
                    configKey = { it },
                    create = { cfg ->
                        providerCreations++
                        object : CatalogProvider {
                            override val capabilities = emptySet<CatalogCapability>()
                            override suspend fun details(id: MediaId): MediaDetails {
                                if (cfg.language == "en" && failEn) throw CatalogException(CatalogError.Unreachable)
                                return MediaDetails(
                                    summary = MediaSummary(id, "Title-${cfg.language}", null, 2024, null, listOf("Genre-${cfg.language}"), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(), seasons = emptyList(),
                                )
                            }
                            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                                if (cfg.language == "en" && failEn) throw CatalogException(CatalogError.Unreachable)
                                return Page(listOf(MediaSummary(movie, "Row-${cfg.language}", null, 2024, null, emptyList(), null, Artwork(null, null))), page, 1)
                            }
                            override suspend fun genres(type: MediaType): List<Genre> {
                                if (cfg.language == "en" && failEn) throw CatalogException(CatalogError.Unreachable)
                                return listOf(Genre("18", "Genre-${cfg.language}"))
                            }
                            override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = emptyList()
                            override suspend fun search(query: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
                        }
                    },
                ),
            ),
            cacheScope = { cacheScope },
        )

        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k1",
                catalogAdapter = MediaId.TMDB,
                searchEndpoints = emptyMap(),
                lastSearchAdapter = "",
                torrServerUrl = "",
                torrServerUser = "",
                torrServerPassword = "",
                recoUseHistory = true,
                language = "ru",
            )
        )
        val watched = listOf(WatchedEntity(movie.key, true, 1, now - 1000))
        val reco = RecommendationsRepository(
            historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched),
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = profileStore,
            source = {
                RelatedTitlesSource {
                    val lang = settingsFlow.value.language
                    if (lang == "en" && failEn) throw java.io.IOException("down")
                    (10L..15L).map {
                        MediaSummary(MediaId.tmdb(MediaType.MOVIE, it), "Rec-$it-$lang", null, 2024, null, listOf("Genre-$lang"), Rating("TMDB", 7.5, 500), Artwork(null, null))
                    }
                }
            },
            genresOf = {
                val lang = settingsFlow.value.language
                if (lang == "en" && failEn) throw java.io.IOException("down")
                listOf("Genre-$lang")
            },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = cacheScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        val reset = CatalogCacheReset(adapters, catalogStore) { reco.clearCatalogCaches() }

        // Initial configuration must NOT reset caches.
        val ruConfig = TestConfig("ru")
        assertFalse(reset.onConfiguration("profile-1", ruConfig))

        // Seed all RU caches.
        val ruProvider = adapters.open(MediaId.TMDB, ruConfig)!!
        assertEquals("Title-ru", ruProvider.details(movie).summary.title)
        val ruPage = ruProvider.section("popular", 1)
        assertEquals("Row-ru", ruPage.items.single().title)
        assertEquals("Genre-ru", ruProvider.genres(MediaType.MOVIE).single().name)

        val ruHomeCache = HomePageCache(catalogStore, "tmdb/ru/RU", work = dispatcher, nowMs = { now })
        ruHomeCache.write("popular", ruPage)
        val ruGenreStore = RoomGenreStore(catalogStore, "genres:ru")
        ruGenreStore.write("""{"movie":{"18":"Драма"}}""", now)

        reco.start()
        advanceTimeBy(3_000)
        runCurrent()
        reco.airing.get(series, allowStale = true, expectedLanguage = "ru") { ruProvider.details(series) }
        reco.collectionIndex.recordMember(movie, 500L)
        reco.collectionIndex.save()

        // Confirm RU caches are populated.
        assertNotNull(ruHomeCache.read("popular"))
        assertNotNull(ruGenreStore.read())
        assertEquals("Title-ru", reco.airing.peek(series)?.summary?.title)
        assertNotNull(reco.latest.value)
        assertTrue(profileStore.data.keys.any { it.startsWith(RecoCalculator.RELATED_PREFIX) })

        // Switch RU -> EN while EN network fails.
        failEn = true
        val enConfig = TestConfig("en")
        settingsFlow.value = settingsFlow.value.copy(language = "en")
        assertTrue(reset.onConfiguration("profile-1", enConfig))
        advanceTimeBy(3_000)
        runCurrent()

        // 1. CatalogAdapters / CachingCatalogProvider: EN fails, no RU fallback; old RU instance was dropped.
        val enProvider = adapters.open(MediaId.TMDB, enConfig)!!
        try {
            enProvider.details(movie)
            fail("Expected EN details to fail")
        } catch (_: CatalogException) { }
        try {
            enProvider.section("popular", 1)
            fail("Expected EN section to fail")
        } catch (_: CatalogException) { }
        try {
            enProvider.genres(MediaType.MOVIE)
            fail("Expected EN genres to fail")
        } catch (_: CatalogException) { }

        // 2. Persistent catalogStore: HomePageCache and RoomGenreStore cleared.
        assertNull("RU HomePageCache must be cleared", ruHomeCache.read("popular"))
        assertNull("RU RoomGenreStore must be cleared", ruGenreStore.read())

        // 3. Profile language-dependent caches: SeriesAiringCache and Recommendations cleared.
        assertNull("RU SeriesAiringCache must be cleared", reco.airing.peek(series))
        try {
            reco.airing.get(series, allowStale = true, expectedLanguage = "en") { enProvider.details(series) }
            fail("Expected EN airing to fail with no RU fallback")
        } catch (_: CatalogException) { }
        assertNull("RU recommendations latest must be cleared", reco.latest.value)
        assertTrue("RU recommendations visible must be empty", reco.visible().isEmpty())
        assertNull("RU recommendation result in store must be cleared", profileStore.data["result"])
        assertTrue("RU related cache must be cleared", profileStore.data.keys.none { it.startsWith(RecoCalculator.RELATED_PREFIX) })

        // 4. Language-independent collection index (and user profile data) untouched.
        assertEquals(500L, reco.collectionIndex.collectionOf(movie))
        assertTrue(providerCreations >= 2)
    }

    @Test
    fun `proxy and key changes trigger reset while profile switch does not wipe catalog store`() = runTest {
        val cacheScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val catalogStore = MemoryRecoStore()
        var profileClears = 0
        val adapters = CatalogAdapters<TestConfig>(
            registrations = listOf(
                CatalogRegistration(
                    info = AdapterInfo(MediaId.TMDB, "TMDB"),
                    configKey = { it },
                    create = { error("unused") },
                ),
            ),
            cacheScope = { cacheScope },
        )
        val reset = CatalogCacheReset(adapters, catalogStore) { profileClears++ }

        catalogStore.put("home-page:tmdb/ru/RU:popular", "{}", 100L)
        assertFalse(reset.onConfiguration("p1", TestConfig("ru", proxy = "", key = "k1")))
        assertEquals(0, profileClears)
        assertNotNull(catalogStore.get("home-page:tmdb/ru/RU:popular"))

        // Proxy change clears caches.
        assertTrue(reset.onConfiguration("p1", TestConfig("ru", proxy = "https://proxy.example", key = "k1")))
        assertEquals(1, profileClears)
        assertNull(catalogStore.get("home-page:tmdb/ru/RU:popular"))

        // Key change clears caches.
        catalogStore.put("genres:ru", "{}", 200L)
        assertTrue(reset.onConfiguration("p1", TestConfig("ru", proxy = "https://proxy.example", key = "k2")))
        assertEquals(2, profileClears)
        assertNull(catalogStore.get("genres:ru"))

        // Profile switch updates baseline without wiping catalogStore.
        catalogStore.put("genres:en", "{}", 300L)
        assertFalse(reset.onConfiguration("p2", TestConfig("en", proxy = "", key = "k1")))
        assertEquals(2, profileClears)
        assertNotNull(catalogStore.get("genres:en"))
    }

    @Test
    fun `configuration change resets adapters, drops old instance, and cancels in-flight load with CatalogCacheInvalidatedException`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
        val catalogStore = MemoryRecoStore()
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val ruStarted = CompletableDeferred<Unit>()
        val ruGate = CompletableDeferred<Unit>()
        var providerCreations = 0

        val adapters = CatalogAdapters<TestConfig>(
            registrations = listOf(
                CatalogRegistration(
                    info = AdapterInfo(MediaId.TMDB, "TMDB"),
                    configKey = { it },
                    create = { cfg ->
                        providerCreations++
                        object : CatalogProvider {
                            override val capabilities = emptySet<CatalogCapability>()
                            override suspend fun details(id: MediaId): MediaDetails {
                                if (cfg.language == "ru") {
                                    ruStarted.complete(Unit)
                                    ruGate.await()
                                }
                                return MediaDetails(
                                    summary = MediaSummary(id, "Title-${cfg.language}", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(), seasons = emptyList(),
                                )
                            }
                            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun genres(type: MediaType): List<Genre> = emptyList()
                            override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = emptyList()
                            override suspend fun search(query: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
                        }
                    },
                ),
            ),
            cacheScope = { cacheScope },
        )
        val reset = CatalogCacheReset(adapters, catalogStore) { }
        val ruConfig = TestConfig("ru")
        assertFalse(reset.onConfiguration("p1", ruConfig))

        val ruProvider = adapters.open(MediaId.TMDB, ruConfig)!!
        assertEquals(1, providerCreations)

        val inFlight = async {
            runCatching { ruProvider.details(movie) }
        }
        runCurrent()
        ruStarted.await()

        assertTrue(reset.onConfiguration("p1", TestConfig("en")))
        ruGate.complete(Unit)
        val result = inFlight.await()
        val error = result.exceptionOrNull()
        assertNotNull("In-flight RU load must be cancelled on reset", error)
        assertTrue("Expected CatalogCacheInvalidatedException, got $error", error!!.isCatalogCacheInvalidated())

        // Re-opening ruConfig after reset must create a fresh provider instance.
        adapters.open(MediaId.TMDB, ruConfig)
        assertEquals(2, providerCreations)
    }
}

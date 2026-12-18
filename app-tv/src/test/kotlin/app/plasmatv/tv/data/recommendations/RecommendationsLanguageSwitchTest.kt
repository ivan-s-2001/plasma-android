package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.MediaCollection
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
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchedEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationsLanguageSwitchTest {
    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun title(id: MediaId) = MediaSummary(
        id = id,
        title = "Title-${id.value}",
        originalTitle = null,
        year = 2020,
        overview = null,
        genres = listOf("Драма"),
        rating = Rating("TMDB", 7.5, 500),
        artwork = Artwork(null, null),
    )

    @Test fun `collection indexing round resumes on updated adapter after language switch without user event`() = runTest {
        val anchor = movie(1)
        val part2 = movie(2)
        val ruPartsStarted = CompletableDeferred<Unit>()
        val requestedCollectionLanguages = mutableListOf<String>()
        val cacheScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val adapters = CatalogAdapters<String>(
            registrations = listOf(
                CatalogRegistration(
                    info = AdapterInfo(MediaId.TMDB, "TMDB"),
                    configKey = { it },
                    create = { lang ->
                        object : CatalogProvider, CollectionSource {
                            override val capabilities = emptySet<CatalogCapability>()
                            override suspend fun collectionIdOf(id: MediaId): Long? = if (id == anchor) 77L else null
                            override suspend fun partsOf(collectionId: Long): List<MediaId> = listOf(anchor, part2)
                            override suspend fun collection(collectionId: Long): MediaCollection {
                                requestedCollectionLanguages += lang
                                if (lang == "ru") {
                                    ruPartsStarted.complete(Unit)
                                    awaitCancellation()
                                }
                                return MediaCollection(collectionId, "Collection-$lang", listOf(title(anchor), title(part2)))
                            }
                            override suspend fun details(id: MediaId): MediaDetails =
                                MediaDetails(title(id), null, null, null, null, emptyList(), emptyList())
                            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun search(query: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
                            override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
                        }
                    },
                ),
            ),
            cacheScope = { cacheScope },
        )

        var currentLanguage = "ru"
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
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
        val playback = PlaybackActivity()
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = MemoryRecoStore(),
            source = { RelatedTitlesSource { (101L..106L).map { title(movie(it)) } } },
            genresOf = { listOf("Драма") },
            collections = { adapters.collectionSource(MediaId.TMDB, currentLanguage)!! },
            scope = repoScope,
            playback = playback,
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        repo.start()
        advanceTimeBy(3_000)
        runCurrent()
        ruPartsStarted.await()
        assertEquals(listOf("ru"), requestedCollectionLanguages)

        // Language changes and another reader opens the English catalog, invalidating the Russian adapter.
        // Note: history, favorites, recoUseHistory and recoResetAtMs do not change.
        currentLanguage = "en"
        adapters.open(MediaId.TMDB, "en")

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf("ru", "en"), requestedCollectionLanguages)
        assertTrue(repo.collectionIndex.isExpanded(77L))
        assertEquals(77L, repo.collectionIndex.collectionOf(part2))
    }

    @Test fun `language switch recalculates with language-specific key and rejects late write of old generation`() = runTest {
        val anchor = movie(1)
        val ruStarted = CompletableDeferred<Unit>()
        val releaseRu = CompletableDeferred<Unit>()
        val store = MemoryRecoStore()
        var currentLang = "ru"
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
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
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = store,
            source = {
                val lang = currentLang
                RelatedTitlesSource {
                    if (lang == "ru") {
                        ruStarted.complete(Unit)
                        releaseRu.await()
                    }
                    (101L..106L).map {
                        title(movie(it)).copy(title = "Rec-$lang-$it")
                    }
                }
            },
            genresOf = { listOf(if (currentLang == "ru") "Драма" else "Drama") },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = repoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        repo.start()
        advanceTimeBy(3_000)
        runCurrent()
        ruStarted.await()

        // Switch language to English while Russian related() is still in flight.
        currentLang = "en"
        settingsFlow.value = settingsFlow.value.copy(language = "en")
        runCurrent()

        // Release the stale Russian response: it must NOT be written to store or _latest.
        releaseRu.complete(Unit)
        advanceTimeBy(3_000)
        runCurrent()

        assertTrue("English related cache key must be populated", store.data.keys.any { it.startsWith("related:") && it.endsWith(":en") })
        assertTrue("Stale Russian related cache key must not be written", store.data.keys.none { it.startsWith("related:") && it.endsWith(":ru") })
        val shown = repo.latest.value?.shown.orEmpty()
        assertTrue("English recommendations must be published", shown.isNotEmpty())
        assertTrue("No Russian titles in published recommendations", shown.all { it.title.startsWith("Rec-en-") })
    }

    @Test fun `late noteDetails of previous language does not pollute known genres after language switch`() = runTest {
        val anchor = movie(1)
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
                catalogAdapter = MediaId.TMDB,
                searchEndpoints = emptyMap(),
                lastSearchAdapter = "",
                torrServerUrl = "",
                torrServerUser = "",
                torrServerPassword = "",
                recoUseHistory = true,
                language = "en",
            )
        )
        var genresAskedForEn = 0
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = MemoryRecoStore(),
            source = { RelatedTitlesSource { (101L..106L).map { title(movie(it)).copy(genres = listOf("Drama")) } } },
            genresOf = {
                genresAskedForEn++
                listOf("Drama")
            },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = repoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        repo.start()
        runCurrent()

        // Late Russian details arrives after repository is already on "en".
        val staleRuDetails = MediaDetails(
            title(anchor).copy(genres = listOf("Драма")),
            null, null, null, null, emptyList(), emptyList(),
        )
        repo.noteDetails(staleRuDetails, language = "ru")

        advanceTimeBy(3_000)
        runCurrent()

        assertEquals("English calculation must fetch English genres instead of stale Russian known entry", 1, genresAskedForEn)
        val genreTop = repo.latest.value?.genreProfile?.keys.orEmpty()
        assertTrue("No Russian genre leaked into English profile", "Драма" !in genreTop)
    }

    @Test fun `configuration change right after calculator compute prevents writing result to store and latest`() = runTest {
        val anchor = movie(1)
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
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
        var profileGen = "p1"
        val backing = MemoryRecoStore()
        // Flip profileGen inside store.prune(), which runs AFTER RecoCalculator's final isCurrentGeneration() check
        // and right BEFORE RecommendationsRepository.calculate() writes RESULT_KEY and _latest.
        val interceptingStore = object : RecoStore by backing {
            override suspend fun prune(prefix: String, olderThanMs: Long) {
                backing.prune(prefix, olderThanMs)
                profileGen = "p2"
            }
        }
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = interceptingStore,
            source = { RelatedTitlesSource { (101L..106L).map { title(movie(it)) } } },
            genresOf = { listOf("Драма") },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = repoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
            profileGeneration = { profileGen },
        )

        repo.start()
        advanceTimeBy(3_000)
        runCurrent()

        assertEquals("stale calculation result must not be persisted to RESULT_KEY", null, backing.data["result"])
        assertEquals("stale calculation result must not be published to latest", null, repo.latest.value)
    }

    @Test fun `noteDetails before start does not pollute known genres with another language`() = runTest {
        val anchor = movie(1)
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
                catalogAdapter = MediaId.TMDB,
                searchEndpoints = emptyMap(),
                lastSearchAdapter = "",
                torrServerUrl = "",
                torrServerUser = "",
                torrServerPassword = "",
                recoUseHistory = true,
                language = "en",
            )
        )
        var genresAskedForEn = 0
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = MemoryRecoStore(),
            source = { RelatedTitlesSource { (101L..106L).map { title(movie(it)).copy(genres = listOf("Drama")) } } },
            genresOf = {
                genresAskedForEn++
                listOf("Drama")
            },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = repoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        // Arrives before repo.start() initializes latestLanguage (latestLanguage == null).
        val staleRuDetails = MediaDetails(
            title(anchor).copy(genres = listOf("Драма")),
            null, null, null, null, emptyList(), emptyList(),
        )
        repo.noteDetails(staleRuDetails, language = "ru")

        repo.start()
        advanceTimeBy(3_000)
        runCurrent()

        assertEquals("English calculation must fetch English genres instead of pre-start Russian entry", 1, genresAskedForEn)
        val genreTop = repo.latest.value?.genreProfile?.keys.orEmpty()
        assertTrue("No Russian genre leaked into English profile", "Драма" !in genreTop)
    }

    @Test fun `language change clears russian recommendations, related and airing caches so failed english load never serves russian`() = runTest {
        val anchor = movie(1)
        val series = MediaId.tmdb(MediaType.SERIES, 77)
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to watched)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                tmdbKey = "k",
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
        val store = MemoryRecoStore()
        var failNetwork = false
        val repoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val repo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = settingsFlow,
            store = store,
            source = {
                RelatedTitlesSource {
                    if (failNetwork) throw java.io.IOException("network down")
                    (101L..106L).map { title(movie(it)).copy(title = "Фильм-$it-ru", genres = listOf("Драма")) }
                }
            },
            genresOf = {
                if (failNetwork) throw java.io.IOException("network down")
                listOf("Драма")
            },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = repoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )

        repo.start()
        advanceTimeBy(3_000)
        runCurrent()

        // Seed airing cache and collection index (language-independent) under RU.
        repo.airing.get(series, allowStale = true, expectedLanguage = "ru") {
            MediaDetails(
                MediaSummary(series, "Сериал-ru", null, 2024, null, emptyList(), null, Artwork(null, null)),
                null, null, null, null, emptyList(), emptyList(),
            )
        }
        repo.collectionIndex.recordMember(anchor, 9001L)
        repo.collectionIndex.save()

        assertTrue("RU recommendations should be populated", repo.latest.value?.shown?.isNotEmpty() == true)
        assertEquals("Сериал-ru", repo.airing.peek(series)?.summary?.title)
        assertTrue("related RU cache should exist", store.data.keys.any { it.startsWith(RecoCalculator.RELATED_PREFIX) })

        // Switch RU -> EN while network fails.
        failNetwork = true
        settingsFlow.value = settingsFlow.value.copy(language = "en")
        advanceTimeBy(3_000)
        runCurrent()

        assertEquals("RU recommendations must be cleared on language switch when EN fails", null, repo.latest.value)
        assertTrue("visible() must not return RU recommendations", repo.visible().isEmpty())
        assertEquals("stored RESULT_KEY must be cleared", null, store.data["result"])
        assertTrue("related:* cache must be cleared", store.data.keys.none { it.startsWith(RecoCalculator.RELATED_PREFIX) })
        assertEquals("RU airing entry must be cleared", null, repo.airing.peek(series))
        // Language-independent collection index must stay intact.
        assertEquals(9001L, repo.collectionIndex.collectionOf(anchor))
    }

    @Test fun `stored recommendations of another language are not published on start`() = runTest {
        val anchor = movie(1)
        val store = MemoryRecoStore()
        val now = 1_800_000_000_000L
        val watched = listOf(WatchedEntity(anchor.key, true, 1, now - 1000))
        val historyFlow = flowOf(emptyList<ProgressEntity>() to watched)
        val baseSettings = AppSettings(
            tmdbKey = "k",
            catalogAdapter = MediaId.TMDB,
            searchEndpoints = emptyMap(),
            lastSearchAdapter = "",
            torrServerUrl = "",
            torrServerUser = "",
            torrServerPassword = "",
            recoUseHistory = true,
            language = "ru-RU",
        )
        val ruRepoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val ruRepo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = MutableStateFlow(baseSettings),
            store = store,
            source = {
                RelatedTitlesSource { (101L..106L).map { title(movie(it)).copy(title = "Фильм-$it-ru") } }
            },
            genresOf = { listOf("Драма") },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = ruRepoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )
        ruRepo.start()
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(ruRepo.latest.value?.shown?.isNotEmpty() == true)

        // Start a new repository on the same store with English profile language and failing network.
        val enRepoScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val enRepo = RecommendationsRepository(
            historyFlow = historyFlow,
            favorites = flowOf(emptyList<FavoriteEntry>()),
            settings = MutableStateFlow(baseSettings.copy(language = "en-US")),
            store = store,
            source = { RelatedTitlesSource { throw java.io.IOException("offline") } },
            genresOf = { throw java.io.IOException("offline") },
            collections = {
                object : CollectionSource {
                    override suspend fun collectionIdOf(id: MediaId): Long? = null
                    override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
                }
            },
            scope = enRepoScope,
            playback = PlaybackActivity(),
            clock = { now + currentTime },
            monotonicMs = { currentTime },
        )
        enRepo.start()
        runCurrent()
        assertEquals(null, enRepo.latest.value)
        assertTrue(enRepo.visible().isEmpty())
    }
}

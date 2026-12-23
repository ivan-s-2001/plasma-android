package app.plasmatv.tv.data.profile

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.data.recommendations.MemoryRecoStore
import app.plasmatv.tv.data.recommendations.SeriesAiring
import app.plasmatv.tv.data.recommendations.SeriesAiringCache
import app.plasmatv.core.catalog.CachingCatalogProvider
import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.provider.AdapterInfo
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchNextUpdatesTest {
    @Test fun `local progress publishes while catalog calls occupy their full time budget`() = runTest {
        val favorites = (1L..20).map { FavoriteEntry(summary(MediaId.tmdb(MediaType.SERIES, it)), 0) }
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val rows = MutableStateFlow(emptyList<ContinueEntry>())
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val requests = mutableListOf<MediaId>()
        var active = 0
        var peak = 0
        val watcher = WatchNextUpdates(loadAiring = { id ->
            requests += id
            active++
            peak = maxOf(peak, active)
            try { awaitCancellation() } finally { active-- }
        }, loadDescription = { awaitCancellation() })
        backgroundScope.launch {
            watcher.observe(rows, flowOf(favorites), flowOf(emptyList<Nothing>() to emptyList())) { updates += it }
        }
        runCurrent()
        assertEquals(4, active)
        val started = ContinueEntry(movie, null, SourceKey("test"), "test.mkv", 90_000, 900_000, 0, null)
        rows.value = listOf(started)
        runCurrent()
        assertEquals(listOf(started), updates.last().rows)
        advanceTimeBy(1_000)
        rows.value = listOf(started.copy(positionMs = 105_000))
        runCurrent()
        assertEquals(105_000L, updates.last().rows.single().positionMs)
        assertEquals(4, requests.size)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(8, requests.distinct().size)
        rows.value = emptyList()
        runCurrent()
        assertTrue(updates.last().rows.isEmpty())
        advanceTimeBy(8_000)
        runCurrent()
        assertEquals(0, active)
        assertEquals(12, requests.distinct().size)
        assertEquals(4, peak)
        assertEquals(favorites.map { it.summary.id.key }.toSet(), updates.last().preserve)
    }

    // --- REV-A58-2 N2: a slow description is not lost to the 4 s limit of each attempt ---

    @Test fun `a description slower than one attempt arrives through the shared catalog cache`() = runTest {
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        var started = 0
        var finished = 0
        val slow = object : CatalogProvider {
            override val capabilities = emptySet<CatalogCapability>()
            override suspend fun details(id: MediaId): MediaDetails {
                started++
                delay(5_000)
                finished++
                return MediaDetails(summary(id), releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null, countries = emptyList(), seasons = emptyList())
            }
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
            override suspend fun search(query: String, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
            override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> = Page(emptyList(), page, 1)
            override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
        }
        val catalog = CachingCatalogProvider(slow, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()))
        val rows = MutableStateFlow(listOf(ContinueEntry(movie, null, SourceKey("test"), "test.mkv", 90_000, 900_000, 0, null)))
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val watcher = WatchNextUpdates(loadAiring = { awaitCancellation() }, loadDescription = { catalog.details(it).summary })
        backgroundScope.launch {
            watcher.observe(rows, flowOf(emptyList()), flowOf(emptyList<Nothing>() to emptyList())) { updates += it }
        }
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("one request, however often it is asked for", 1, started)
        assertEquals(1, finished)
        assertEquals(setOf(movie), updates.last().descriptions.keys)
        assertEquals(listOf(movie), updates.last().rows.map { it.media })
    }

    @Test fun `a new episode follows a finished episode but yields to an unfinished viewing`() = runTest {
        val series = MediaId.tmdb(MediaType.SERIES, 101)
        val prior = EpisodeRef(series, 1, 1)
        val latest = EpisodeRef(series, 1, 2)
        val today = LocalDate.of(2026, 12, 7)
        val details = SeriesAiring(summary(series), emptyList(),
            EpisodeSummary(latest, "E2", null, today, null, null))
        val rows = MutableStateFlow(emptyList<ContinueEntry>())
        val history = MutableStateFlow(emptyList<ProgressEntity>() to emptyList<WatchedEntity>())
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val watcher = WatchNextUpdates(loadAiring = { details }, today = { today })
        backgroundScope.launch {
            watcher.observe(rows, flowOf(listOf(FavoriteEntry(summary(series), 0))), history) { updates += it }
        }
        runCurrent()
        assertEquals(latest, updates.last().news.single().episode.ref)

        val finished = ProgressEntity(episodeKey(prior), "test", "", "e1.mkv", null,
            900_000, 900_000, true, 0, "test", 1, 100)
        history.value = listOf(finished) to emptyList()
        runCurrent()
        assertEquals(latest, updates.last().news.single().episode.ref)

        val viewing = ContinueEntry(series, prior, SourceKey("test"), "e1.mkv", 120_000, 900_000, 200, null)
        rows.value = listOf(viewing)
        runCurrent()
        assertEquals(listOf(viewing), updates.last().rows)
        assertTrue(updates.last().news.isEmpty())

        rows.value = emptyList()
        history.value = listOf(finished) to listOf(WatchedEntity(episodeKey(latest), true, 0, 300))
        runCurrent()
        assertTrue(updates.last().news.isEmpty())
    }

    @Test fun `failed favorites are preserved only while still eligible`() = runTest {
        val failed = MediaId.tmdb(MediaType.SERIES, 201)
        val available = MediaId.tmdb(MediaType.SERIES, 202)
        val movie = MediaId.tmdb(MediaType.MOVIE, 203)
        val today = LocalDate.of(2026, 12, 7)
        val entries = listOf(failed, available, movie).map { FavoriteEntry(summary(it), 0) }
        val favorites = MutableStateFlow(entries)
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val requests = mutableListOf<MediaId>()
        val watcher = WatchNextUpdates(loadAiring = { id ->
            requests += id
            if (id == failed) throw IOException("catalog unavailable")
            SeriesAiring(summary(id), emptyList(), EpisodeSummary(EpisodeRef(id, 1, 2), "E2", null, today, null, null))
        }, today = { today })
        backgroundScope.launch {
            watcher.observe(flowOf(emptyList()), favorites, flowOf(emptyList<ProgressEntity>() to emptyList())) { updates += it }
        }
        runCurrent()
        assertEquals(setOf(failed, available), requests.toSet())
        assertEquals(setOf(failed.key), updates.last().preserve)
        assertEquals(available, updates.last().news.single().series.id)

        favorites.value = entries.filter { it.summary.id != failed }
        runCurrent()
        assertTrue(updates.last().preserve.isEmpty())
        assertEquals(available, updates.last().news.single().series.id)
    }

    @Test fun `F6 a failed refresh decides by the older copy with watched marks and the 28 day window`() = runTest {
        // 16 series with a hanging catalog: the last ones get no request within the 12 s budget.
        val ids = (1L..16).map { MediaId.tmdb(MediaType.SERIES, it) }
        val today = MutableStateFlow(LocalDate.of(2026, 12, 7))
        val aired = today.value
        val history = MutableStateFlow(emptyList<ProgressEntity>() to emptyList<WatchedEntity>())
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val watcher = WatchNextUpdates(loadAiring = { awaitCancellation() }, today = { today.value }, cachedAiring = { id ->
            SeriesAiring(summary(id), emptyList(), EpisodeSummary(EpisodeRef(id, 1, 2), "E2", null, aired, null, null))
        })
        backgroundScope.launch {
            watcher.observe(flowOf(emptyList()), flowOf(ids.map { FavoriteEntry(summary(it), 0) }), history) { updates += it }
        }
        runCurrent()
        assertEquals(ids.toSet(), updates.last().news.map { it.series.id }.toSet())
        advanceTimeBy(13_000)
        runCurrent()
        assertEquals(ids.size, updates.last().news.size)

        history.value = emptyList<ProgressEntity>() to listOf(WatchedEntity(episodeKey(EpisodeRef(ids[0], 1, 2)), true, 0, 300))
        runCurrent()
        assertEquals(ids.drop(1).toSet(), updates.last().news.map { it.series.id }.toSet())
        assertTrue(updates.last().preserve.isEmpty())

        today.value = aired.plusDays(29)
        advanceTimeBy(60 * 60 * 1000L)
        runCurrent()
        assertTrue(updates.last().news.isEmpty())
    }

    @Test fun `N1 a failed description is requested again and then published`() = runTest {
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val entry = ContinueEntry(movie, null, SourceKey("test"), "a.mkv", 90_000, 900_000, 0, null)
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        var online = false
        var requests = 0
        backgroundScope.launch {
            WatchNextUpdates(loadAiring = { error("no series") }, loadDescription = {
                requests++
                if (!online) throw IOException("catalog is not reachable yet")
                summary(it)
            }).observe(flowOf(listOf(entry)), flowOf(emptyList()), flowOf(emptyList<ProgressEntity>() to emptyList())) { updates += it }
        }
        runCurrent()
        // The row does not wait for its description.
        assertEquals(listOf(entry), updates.last().rows)
        assertEquals(1, requests)
        advanceTimeBy(15_001)
        assertEquals(2, requests)
        advanceTimeBy(30_000)
        assertEquals(3, requests)
        // The pause grows, but never past an hour.
        advanceTimeBy(10 * 60 * 60 * 1000L)
        assertTrue("$requests", requests in 12..22)
        online = true
        advanceTimeBy(60 * 60 * 1000L)
        runCurrent()
        assertEquals(summary(movie), updates.last().descriptions[movie])
        val settled = requests
        advanceTimeBy(5 * 60 * 60 * 1000L)
        assertEquals(settled, requests)
    }

    @Test fun `description resumes on updated catalog language without continuation list changes`() = runTest {
        val movie = MediaId.tmdb(MediaType.MOVIE, 1)
        val entry = ContinueEntry(movie, null, SourceKey("test"), "a.mkv", 90_000, 900_000, 0, null)
        val ruStarted = CompletableDeferred<Unit>()
        val requestedLanguages = mutableListOf<String>()
        val cacheScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val adapters = CatalogAdapters<String>(
            registrations = listOf(
                CatalogRegistration(
                    info = AdapterInfo(MediaId.TMDB, "TMDB"),
                    configKey = { it },
                    create = { lang ->
                        object : CatalogProvider {
                            override val capabilities = emptySet<CatalogCapability>()
                            override suspend fun details(id: MediaId): MediaDetails {
                                requestedLanguages += lang
                                if (lang == "ru") {
                                    ruStarted.complete(Unit)
                                    awaitCancellation()
                                }
                                return MediaDetails(
                                    summary = MediaSummary(id, "Title-$lang", null, null, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(), seasons = emptyList(),
                                )
                            }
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
        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val job = backgroundScope.launch {
            WatchNextUpdates(
                loadAiring = { awaitCancellation() },
                loadDescription = { id -> adapters.open(MediaId.TMDB, currentLanguage)!!.details(id).summary },
            ).observe(flowOf(listOf(entry)), flowOf(emptyList()), flowOf(emptyList<ProgressEntity>() to emptyList())) {
                updates += it
            }
        }
        runCurrent()
        ruStarted.await()
        assertEquals(listOf("ru"), requestedLanguages)

        // Another reader opens the English catalog, replacing and invalidating the Russian adapter.
        currentLanguage = "en"
        adapters.open(MediaId.TMDB, "en")

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(listOf("ru", "en"), requestedLanguages)
        assertEquals("Title-en", updates.last().descriptions[movie]?.title)

        // Cancelling the observing coroutine stops the work cleanly.
        job.cancel()
        runCurrent()
        assertTrue(job.isCancelled)
    }

    @Test fun `language switch does not publish cached RU airing when EN load fails before airing clear`() = runTest {
        val seriesId = MediaId.tmdb(MediaType.SERIES, 42)
        val today = LocalDate.of(2026, 12, 15)
        val store = MemoryRecoStore()
        val airingCache = SeriesAiringCache(store, { 1_000_000L }, configGeneration = { "ru" }, language = { "ru" })
        airingCache.get(seriesId, allowStale = true, expectedLanguage = "ru") {
            MediaDetails(
                summary = MediaSummary(seriesId, "Сериал-ru", null, 2024, null, emptyList(), null, Artwork(null, null)),
                releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                countries = emptyList(), seasons = emptyList(),
                lastAiredEpisode = EpisodeSummary(EpisodeRef(seriesId, 1, 2), "Серия 2", null, today, null, null),
            )
        }

        val updates = mutableListOf<WatchNextUpdates.Publication>()
        val watcher = WatchNextUpdates(
            loadAiring = {
                airingCache.get(seriesId, allowStale = false, expectedLanguage = "en") {
                    throw IOException("EN network down")
                }
            },
            today = { today },
            cachedAiring = { media -> airingCache.peek(media, expectedLanguage = "en") },
        )
        backgroundScope.launch {
            watcher.observe(
                rows = flowOf(emptyList()),
                favorites = flowOf(listOf(FavoriteEntry(summary(seriesId), 0))),
                history = flowOf(emptyList<ProgressEntity>() to emptyList()),
            ) { updates += it }
        }
        runCurrent()

        assertTrue("Watch Next must not publish RU title when EN fails", updates.last().news.isEmpty())
        assertEquals(setOf(seriesId.key), updates.last().preserve)
    }

    private fun summary(id: MediaId) = MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null))
}

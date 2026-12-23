package app.plasmatv.tv.ui.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.core.catalog.ReleaseWhenUnused
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.tv.ui.DetailsContentState
import app.plasmatv.tv.ui.DetailsViewModel
import app.plasmatv.tv.ui.LoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsViewModelLanguageTest {
    @Test fun `language change reconnects details and selected season to the same configuration`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { lang ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails = MediaDetails(
                                    summary = MediaSummary(id, "Series-$lang", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(),
                                    seasons = listOf(
                                        SeasonSummary(1, "Season 1-$lang", 1, null, null),
                                        SeasonSummary(2, "Season 2-$lang", 1, null, null),
                                    ),
                                )
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$lang", null, null, null, null),
                                )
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

            val language = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, language.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, language.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, language.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, language.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = language,
            )

            runCurrent()
            val initialDetails = vm.details.value
            assertTrue("expected ru details, got $initialDetails", initialDetails is LoadState.Content)
            assertEquals("Series-ru", (initialDetails as LoadState.Content).value.summary.title)

            vm.loadSeason(1)
            runCurrent()
            val s1Ru = vm.episodes.value.stateFor(1)
            assertEquals("S1E1-ru", (s1Ru as LoadState.Content).value.single().name)

            // Language changes between loading details and opening another season.
            language.value = "en"
            runCurrent()

            // Both the card and the already-selected season 1 should now reflect "en".
            val updatedDetails = vm.details.value
            assertTrue("expected en details, got $updatedDetails", updatedDetails is LoadState.Content)
            assertEquals("Series-en", (updatedDetails as LoadState.Content).value.summary.title)
            val s1En = vm.episodes.value.stateFor(1)
            assertTrue("expected en season 1, got $s1En", s1En is LoadState.Content)
            assertEquals("S1E1-en", (s1En as LoadState.Content).value.single().name)

            // Opening a previously unloaded season 2 also matches the card language "en".
            vm.loadSeason(2)
            runCurrent()
            val s2En = vm.episodes.value.stateFor(2)
            assertTrue("expected en season 2, got $s2En", s2En is LoadState.Content)
            assertEquals("S2E1-en", (s2En as LoadState.Content).value.single().name)
            assertEquals("Series-en", (vm.details.value as LoadState.Content).value.summary.title)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `fast new season does not mix with old language details while new details is loading`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enDetailsGate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { lang ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (lang == "en") enDetailsGate.await()
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$lang", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(SeasonSummary(1, "Season 1-$lang", 1, null, null)),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$lang", null, null, null, null),
                                )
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

            val language = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, language.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, language.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, language.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, language.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = language,
            )

            runCurrent()
            vm.loadSeason(1)
            runCurrent()
            assertEquals("Series-ru", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S1E1-ru", (vm.episodes.value.stateFor(1) as LoadState.Content).value.single().name)

            // Switch ru -> en while en details is still pending and en season responds immediately.
            language.value = "en"
            runCurrent()

            val detailsWhilePending = vm.details.value
            val episodesWhilePending = vm.episodes.value.stateFor(1)
            assertTrue("card must stay in Content without Loading reset, got $detailsWhilePending", detailsWhilePending is LoadState.Content)
            assertTrue("episodes must stay in Content without Loading reset, got $episodesWhilePending", episodesWhilePending is LoadState.Content)
            assertEquals("Series-ru", (detailsWhilePending as LoadState.Content).value.summary.title)
            assertEquals("S1E1-ru", (episodesWhilePending as LoadState.Content).value.single().name)

            // Once en details completes, both card and season reflect en.
            enDetailsGate.complete(Unit)
            runCurrent()
            assertEquals("Series-en", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S1E1-en", (vm.episodes.value.stateFor(1) as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `fast new details does not mix with old language season while new season is loading`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enEpisodesGate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { lang ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails = MediaDetails(
                                    summary = MediaSummary(id, "Series-$lang", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(),
                                    seasons = listOf(SeasonSummary(1, "Season 1-$lang", 1, null, null)),
                                )
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (lang == "en") enEpisodesGate.await()
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$lang", null, null, null, null),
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

            val language = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, language.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, language.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, language.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, language.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, language.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = language,
            )

            runCurrent()
            vm.loadSeason(1)
            runCurrent()
            assertEquals("Series-ru", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S1E1-ru", (vm.episodes.value.stateFor(1) as LoadState.Content).value.single().name)

            // Switch ru -> en while en details responds immediately and en season is still pending.
            language.value = "en"
            runCurrent()

            assertEquals("Series-ru", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S1E1-ru", (vm.episodes.value.stateFor(1) as LoadState.Content).value.single().name)

            enEpisodesGate.complete(Unit)
            runCurrent()
            assertEquals("Series-en", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S1E1-en", (vm.episodes.value.stateFor(1) as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `configuration change keeps old content without Loading and swaps card and selected season atomically`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enDetailsGate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") enDetailsGate.await()
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
                                )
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, config.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, config.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, config.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals("Series-ru", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S2E1-ru", (vm.episodes.value.stateFor(2) as LoadState.Content).value.single().name)
            assertEquals(2, vm.contentState.value.selectedSeason)

            val transitions = mutableListOf<DetailsContentState>()
            val collector = launch { vm.contentState.collect(transitions::add) }
            runCurrent()
            transitions.clear()

            // Trigger config change (e.g. proxy/language from phone remote); en episodes finishes immediately, en details waits.
            config.value = "en"
            runCurrent()

            assertTrue("details must never drop to Loading on config switch", transitions.none { it.details is LoadState.Loading })
            assertEquals("Series-ru", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals("S2E1-ru", (vm.contentState.value.episodes.stateFor(2) as LoadState.Content).value.single().name)
            assertEquals(2, vm.contentState.value.selectedSeason)

            enDetailsGate.complete(Unit)
            runCurrent()

            assertTrue("details must never drop to Loading on config switch", transitions.none { it.details is LoadState.Loading })
            assertTrue("every published state must pair card and episodes from one configuration", transitions.all { s ->
                val d = s.details as? LoadState.Content ?: return@all false
                val e = s.episodes.stateFor(2) as? LoadState.Content ?: return@all false
                d.value.summary.title.substringAfter('-') == e.value.single().name.substringAfter('-')
            })
            assertEquals("Series-en", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals("S2E1-en", (vm.contentState.value.episodes.stateFor(2) as LoadState.Content).value.single().name)
            assertEquals(2, vm.contentState.value.selectedSeason)
            assertEquals(false, vm.contentState.value.stale)
            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `configuration change selects closest valid season when previous season is absent in new details`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails = MediaDetails(
                                    summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(),
                                    seasons = if (cfg == "ru") {
                                        listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                            SeasonSummary(3, "Season 3-$cfg", 1, null, null),
                                        )
                                    } else {
                                        listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        )
                                    },
                                )
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
                                )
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, config.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, config.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, config.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(3)
            runCurrent()
            assertEquals("S3E1-ru", (vm.episodes.value.stateFor(3) as LoadState.Content).value.single().name)

            config.value = "en"
            runCurrent()

            assertEquals("Series-en", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals(2, vm.contentState.value.selectedSeason)
            assertEquals("S2E1-en", (vm.contentState.value.episodes.stateFor(2) as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `configuration change failure keeps previous card and episodes and marks stale`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") throw CatalogException(CatalogError.Unreachable)
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
                                )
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, config.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, config.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, config.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals("Series-ru", (vm.details.value as LoadState.Content).value.summary.title)
            assertEquals("S2E1-ru", (vm.episodes.value.stateFor(2) as LoadState.Content).value.single().name)

            config.value = "en"
            runCurrent()

            assertEquals("Series-ru", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals("S2E1-ru", (vm.contentState.value.episodes.stateFor(2) as LoadState.Content).value.single().name)
            assertEquals(2, vm.contentState.value.selectedSeason)
            assertTrue("failed config reload must mark state stale", vm.contentState.value.stale)

            // Selecting an uncached season after a stale config error must never mix en episodes under the ru card.
            vm.loadSeason(1)
            runCurrent()
            val afterDetails = vm.contentState.value.details as LoadState.Content
            val activeSeason = vm.contentState.value.selectedSeason!!
            val afterEpisodes = vm.contentState.value.episodes.stateFor(activeSeason) as LoadState.Content
            assertEquals(
                "card and episodes must stay in the same language after stale config error",
                afterDetails.value.summary.title.substringAfter('-'),
                afterEpisodes.value.single().name.substringAfter('-'),
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `season selection during background configuration reload is preserved at commit`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enSeason2Gate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails = MediaDetails(
                                    summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(),
                                    seasons = listOf(
                                        SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                        SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        SeasonSummary(3, "Season 3-$cfg", 1, null, null),
                                    ),
                                )
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (cfg == "en" && season == 2) enSeason2Gate.await()
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetails = { flow { adapters.open(MediaId.TMDB, config.value)!!.observeDetails(series).collect { emit(it) } } },
                invalidateDetails = { adapters.open(MediaId.TMDB, config.value)!!.invalidateDetails(series) },
                observeEpisodes = { season -> flow { adapters.open(MediaId.TMDB, config.value)!!.observeEpisodes(series, season).collect { emit(it) } } },
                invalidateEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals("S2E1-ru", (vm.episodes.value.stateFor(2) as LoadState.Content).value.single().name)

            // Switch ru -> en; en details returns immediately, en season 2 waits on enSeason2Gate.
            config.value = "en"
            runCurrent()

            // User selects season 3 while en season 2 is still in flight.
            vm.loadSeason(3)
            runCurrent()

            enSeason2Gate.complete(Unit)
            runCurrent()

            assertEquals("Series-en", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals(3, vm.contentState.value.selectedSeason)
            assertEquals("S3E1-en", (vm.contentState.value.episodes.stateFor(3) as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `season load after stale config failure uses displayed card configuration until reload commits new configuration`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            var failEnDetails = true
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en" && failEnDetails) throw CatalogException(CatalogError.Unreachable)
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
                                )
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetailsFor = { cfg ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                },
                invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                observeEpisodesFor = { cfg, season ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                },
                invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals("ru", vm.contentState.value.configuration)
            assertEquals("S2E1-ru", (vm.contentState.value.episodes.stateFor(2) as LoadState.Content).value.single().name)

            // Switch to en while en details fails -> stays on ru with stale=true.
            config.value = "en"
            runCurrent()
            assertEquals("ru", vm.contentState.value.configuration)
            assertTrue(vm.contentState.value.stale)

            // User picks uncached season 1 -> loads from displayed "ru" adapter, not desired "en".
            vm.loadSeason(1)
            runCurrent()
            assertEquals("Series-ru", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals(1, vm.contentState.value.selectedSeason)
            assertEquals("S1E1-ru", (vm.contentState.value.episodes.stateFor(1) as LoadState.Content).value.single().name)
            assertEquals("ru", vm.contentState.value.configuration)
            assertTrue(vm.contentState.value.stale)

            // Once en recovers, reload() retries stageConfigurationReload and commits en card + season 1 atomically.
            failEnDetails = false
            vm.reload()
            runCurrent()
            assertEquals("Series-en", (vm.contentState.value.details as LoadState.Content).value.summary.title)
            assertEquals(1, vm.contentState.value.selectedSeason)
            assertEquals("S1E1-en", (vm.contentState.value.episodes.stateFor(1) as LoadState.Content).value.single().name)
            assertEquals("en", vm.contentState.value.configuration)
            assertEquals(false, vm.contentState.value.stale)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `configuration change failure while season is loading resumes loading season from displayed configuration`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val ruSeason2Gate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") throw CatalogException(CatalogError.Unreachable)
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (cfg == "ru" && season == 2) ruSeason2Gate.await()
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetailsFor = { cfg ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                },
                invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                observeEpisodesFor = { cfg, season ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                },
                invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals(LoadState.Loading, vm.contentState.value.episodes.stateFor(2))

            // Switch to en while ru season 2 is still Loading; en details fails -> stale=true.
            config.value = "en"
            runCurrent()
            assertTrue("failed config reload must mark state stale", vm.contentState.value.stale)

            // Release ru season 2 gate -> season 2 must finish loading instead of staying stuck on skeleton.
            ruSeason2Gate.complete(Unit)
            runCurrent()

            val state = vm.contentState.value
            assertEquals("Series-ru", (state.details as LoadState.Content).value.summary.title)
            assertEquals(2, state.selectedSeason)
            val s2 = state.episodes.stateFor(2)
            assertTrue("expected season 2 Content after stale config failure, got $s2", s2 is LoadState.Content)
            assertEquals("S2E1-ru", (s2 as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `F1 evicting displayed adapter during resumed season load surfaces retryable error instead of stuck skeleton`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val ruSeason2Gate = CompletableDeferred<Unit>()
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") throw CatalogException(CatalogError.Unreachable)
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (cfg == "ru" && season == 2) ruSeason2Gate.await()
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetailsFor = { cfg ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                },
                invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                observeEpisodesFor = { cfg, season ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                },
                invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(2)
            runCurrent()
            assertEquals(LoadState.Loading, vm.contentState.value.episodes.stateFor(2))

            // Switch to en while ru season 2 is still Loading; en details fails -> stale=true, resumes ru season 2.
            config.value = "en"
            runCurrent()
            assertTrue("failed config reload must mark state stale", vm.contentState.value.stale)

            // Another reader opens EN adapter while RU season 2 is in flight -> evicts RU instance and calls invalidateAll().
            adapters.open(MediaId.TMDB, "en")
            ruSeason2Gate.complete(Unit)
            runCurrent()

            val s2 = vm.contentState.value.episodes.stateFor(2)
            assertTrue("season 2 must not remain stuck on Loading skeleton after adapter eviction, got $s2", s2 !is LoadState.Loading)

            // Retry recovers cleanly.
            vm.retrySeason(2)
            runCurrent()
            val retried = vm.contentState.value.episodes.stateFor(2)
            assertTrue("retrySeason(2) must recover Content, got $retried", retried is LoadState.Content)
            assertEquals("S2E1-ru", (retried as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `active season receives live cache updates after successful configuration switch`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            var enRevision = 1
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails = MediaDetails(
                                    summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                    releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                    countries = emptyList(),
                                    seasons = listOf(SeasonSummary(1, "Season 1-$cfg", 1, null, null)),
                                )
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> = listOf(
                                    EpisodeSummary(
                                        EpisodeRef(series, season, 1),
                                        if (cfg == "en") "S${season}E1-en-v$enRevision" else "S${season}E1-$cfg",
                                        null, null, null, null,
                                    ),
                                )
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

            val config = MutableStateFlow("ru")
            val vm = DetailsViewModel(
                id = series,
                history = null,
                autoPick = flowOf(true),
                loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                observeDetailsFor = { cfg ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                },
                invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                observeEpisodesFor = { cfg, season ->
                    flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                },
                invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                catalogConfiguration = config,
            )

            runCurrent()
            vm.loadSeason(1)
            runCurrent()
            assertEquals("S1E1-ru", (vm.contentState.value.episodes.stateFor(1) as LoadState.Content).value.single().name)

            config.value = "en"
            runCurrent()
            assertEquals("S1E1-en-v1", (vm.contentState.value.episodes.stateFor(1) as LoadState.Content).value.single().name)

            // Cache invalidation for active season must propagate live to the screen without switching tabs.
            enRevision = 2
            adapters.open(MediaId.TMDB, "en")!!.invalidateEpisodes(series, 1)
            runCurrent()
            assertEquals("S1E1-en-v2", (vm.contentState.value.episodes.stateFor(1) as LoadState.Content).value.single().name)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `closing details cancels in-flight configuration reload requests when no other reader waits`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enDetailsGate = CompletableDeferred<Unit>()
            val enEpisodesGate = CompletableDeferred<Unit>()
            var startedDetails = 0
            var cancelledDetails = 0
            var startedEpisodes = 0
            var cancelledEpisodes = 0
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") {
                                        startedDetails++
                                        try { enDetailsGate.await() } catch (e: CancellationException) { cancelledDetails++; throw e }
                                    }
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (cfg == "en") {
                                        startedEpisodes++
                                        try { enEpisodesGate.await() } catch (e: CancellationException) { cancelledEpisodes++; throw e }
                                    }
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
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

            val config = MutableStateFlow("ru")
            @Suppress("UNCHECKED_CAST")
            val vm = ViewModelProvider(store, object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = DetailsViewModel(
                    id = series,
                    history = null,
                    autoPick = flowOf(true),
                    loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                    loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                    observeDetailsFor = { cfg ->
                        flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                    },
                    invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                    observeEpisodesFor = { cfg, season ->
                        flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                    },
                    invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                    catalogConfiguration = config,
                ) as T
            })[DetailsViewModel::class.java]

            runCurrent()
            vm.loadSeason(2)
            runCurrent()

            config.value = "en"
            runCurrent()
            assertEquals(1, startedDetails)
            assertEquals(1, startedEpisodes)

            // Closing the card must cancel both staged requests when nobody else awaits them.
            store.clear()
            runCurrent()
            assertEquals("details delegate request must be cancelled after ViewModelStore.clear()", 1, cancelledDetails)
            assertEquals("episodes delegate request must be cancelled after ViewModelStore.clear()", 1, cancelledEpisodes)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun `closing details keeps shared single-flight request alive while another reader waits`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        try {
            val series = MediaId.tmdb(MediaType.SERIES, 42)
            val enDetailsGate = CompletableDeferred<Unit>()
            val enEpisodesGate = CompletableDeferred<Unit>()
            var startedDetails = 0
            var cancelledDetails = 0
            var cancelledEpisodes = 0
            val cacheScope = CoroutineScope(dispatcher + SupervisorJob())
            val adapters = CatalogAdapters<String>(
                registrations = listOf(
                    CatalogRegistration(
                        info = AdapterInfo(MediaId.TMDB, "TMDB"),
                        configKey = { it },
                        create = { cfg ->
                            object : CatalogProvider {
                                override val capabilities = emptySet<CatalogCapability>()
                                override suspend fun details(id: MediaId): MediaDetails {
                                    if (cfg == "en") {
                                        startedDetails++
                                        try { enDetailsGate.await() } catch (e: CancellationException) { cancelledDetails++; throw e }
                                    }
                                    return MediaDetails(
                                        summary = MediaSummary(id, "Series-$cfg", null, 2024, null, emptyList(), null, Artwork(null, null)),
                                        releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null,
                                        countries = emptyList(),
                                        seasons = listOf(
                                            SeasonSummary(1, "Season 1-$cfg", 1, null, null),
                                            SeasonSummary(2, "Season 2-$cfg", 1, null, null),
                                        ),
                                    )
                                }
                                override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                                    if (cfg == "en") {
                                        try { enEpisodesGate.await() } catch (e: CancellationException) { cancelledEpisodes++; throw e }
                                    }
                                    return listOf(
                                        EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1-$cfg", null, null, null, null),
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

            val config = MutableStateFlow("ru")
            @Suppress("UNCHECKED_CAST")
            val vm = ViewModelProvider(store, object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = DetailsViewModel(
                    id = series,
                    history = null,
                    autoPick = flowOf(true),
                    loadDetails = { adapters.open(MediaId.TMDB, config.value)!!.details(series) },
                    loadEpisodes = { season -> adapters.open(MediaId.TMDB, config.value)!!.episodes(series, season) },
                    observeDetailsFor = { cfg ->
                        flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeDetails(series).collect { emit(it) } }
                    },
                    invalidateDetailsFor = { cfg -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateDetails(series) },
                    observeEpisodesFor = { cfg, season ->
                        flow { adapters.open(MediaId.TMDB, cfg as String)!!.observeEpisodes(series, season).collect { emit(it) } }
                    },
                    invalidateEpisodesFor = { cfg, season -> adapters.open(MediaId.TMDB, cfg as String)!!.invalidateEpisodes(series, season) },
                    catalogConfiguration = config,
                ) as T
            })[DetailsViewModel::class.java]

            runCurrent()
            vm.loadSeason(2)
            runCurrent()

            config.value = "en"
            runCurrent()
            assertEquals(1, startedDetails)

            // Another screen joins the same in-flight details request (also with ReleaseWhenUnused).
            val otherScreen = async { withContext(ReleaseWhenUnused) { adapters.open(MediaId.TMDB, "en")!!.details(series) } }
            runCurrent()
            assertEquals(1, startedDetails)

            // Closing the first card cancels episodes (no other reader) but keeps details alive for otherScreen.
            store.clear()
            runCurrent()
            assertEquals(0, cancelledDetails)
            assertEquals(1, cancelledEpisodes)

            enDetailsGate.complete(Unit)
            runCurrent()
            assertEquals("Series-en", otherScreen.await().summary.title)
            assertEquals(1, startedDetails)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }
}

package app.plasmatv.tv.di

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.profile.WatchNextUpdates
import app.plasmatv.tv.data.recommendations.MemoryRecoStore
import app.plasmatv.tv.data.recommendations.SeriesAiringCache
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV-SMALL-BATCH-2 P3 (REV-LANG-CACHE-RESET P2): the language protection must travel with the config
 * snapshot into Watch Next. [AppContainer] builds [WatchNextUpdates] only through [watchNextUpdatesFor];
 * this test drives that function, so dropping `expectedLanguage` from the wiring turns it red instead of
 * silently reopening the race where a new-language cycle publishes an old-language cached airing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchNextWiringTest {

    @Test
    fun `language switch wiring does not serve old language cached airing when new load fails`() =
        checkOldAiringIsExcluded(language = "en", mode = TmdbSourceMode.AUTO)

    @Test
    fun `direct mode does not use cached airing from auto when direct load fails`() =
        checkOldAiringIsExcluded(language = "ru", mode = TmdbSourceMode.DIRECT)

    private fun checkOldAiringIsExcluded(language: String, mode: TmdbSourceMode) = runTest {
        val seriesId = MediaId.tmdb(MediaType.SERIES, 42)
        val today = LocalDate.of(2026, 12, 15)
        val store = MemoryRecoStore()
        // A RU configuration seeded a fresh airing entry (title in Russian).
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
        val watcher = watchNextUpdatesFor(
            config = AppSettings(
                tmdbKey = "k", catalogAdapter = MediaId.TMDB, searchEndpoints = emptyMap(), lastSearchAdapter = "",
                torrServerUrl = "", torrServerUser = "", torrServerPassword = "", language = language, tmdbSources = app.plasmatv.tv.data.TmdbSources(mode = mode),
            ),
            airingCache = airingCache,
            isCurrent = { true },
            loadFreshAiring = { throw IOException("network down") },
            loadDescription = { null },
            today = { today },
        )
        backgroundScope.launch {
            watcher.observe(
                rows = flowOf(emptyList()),
                favorites = flowOf(listOf(FavoriteEntry(summary(seriesId), 0))),
                history = flowOf(emptyList<ProgressEntity>() to emptyList()),
            ) { updates += it }
        }
        runCurrent()

        assertTrue("The current settings must exclude the previous cached airing", updates.last().news.isEmpty())
        assertEquals(setOf(seriesId.key), updates.last().preserve)
    }

    private fun summary(id: MediaId) = MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null))
}
package app.plasmatv.tv.di

import app.plasmatv.core.catalog.BackgroundCatalogLoad
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.tmdbApiCacheSuffix
import app.plasmatv.tv.data.profile.WatchNextUpdates
import app.plasmatv.tv.data.recommendations.SeriesAiringCache
import java.time.LocalDate
import kotlinx.coroutines.withContext

/**
 * Single place that wires one Watch Next cycle's catalog loaders to the current config snapshot.
 *
 * REV-SMALL-BATCH-2 P3 (REV-LANG-CACHE-RESET P2): the language protection must travel with the
 * snapshot — [SeriesAiringCache.get] `expectedLanguage`/`isCurrent` for the load and
 * [SeriesAiringCache.peek] `expectedLanguage` for the cached copy. [AppContainer] builds
 * [WatchNextUpdates] only through this function, so a regression of the wiring (e.g. dropping
 * `expectedLanguage`) is caught by [app.plasmatv.tv.di.WatchNextWiringTest] instead of silently
 * reopening the race where a new-language cycle publishes an old-language cached airing.
 */
internal fun watchNextUpdatesFor(
    config: AppSettings,
    airingCache: SeriesAiringCache,
    isCurrent: () -> Boolean,
    loadFreshAiring: suspend (MediaId) -> MediaDetails,
    loadDescription: suspend (MediaId) -> MediaSummary?,
    today: () -> LocalDate = LocalDate::now,
): WatchNextUpdates = WatchNextUpdates(
    loadAiring = { media ->
        withContext(BackgroundCatalogLoad) {
            airingCache.get(
                series = media,
                allowStale = false,
                expectedLanguage = config.language,
                sourceScope = config.tmdbApiCacheSuffix(),
                isCurrent = isCurrent,
            ) { loadFreshAiring(media) }
        }
    },
    loadDescription = loadDescription,
    today = today,
    cachedAiring = { media -> airingCache.peek(media, expectedLanguage = config.language, sourceScope = config.tmdbApiCacheSuffix()) },
)
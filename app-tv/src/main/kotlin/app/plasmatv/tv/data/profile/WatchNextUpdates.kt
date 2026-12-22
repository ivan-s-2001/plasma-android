package app.plasmatv.tv.data.profile

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchStates
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.recommendations.SeriesAiring
import app.plasmatv.tv.ui.favorites.NewEpisode
import app.plasmatv.tv.ui.favorites.newEpisodeOf
import app.plasmatv.tv.ui.home.UpNext
import app.plasmatv.tv.ui.home.upNextOf
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Owns the observations and optional catalog work for one active profile. */
internal class WatchNextUpdates(
    private val loadAiring: suspend (MediaId) -> SeriesAiring,
    private val loadDescription: suspend (MediaId) -> MediaSummary? = { null },
    private val today: () -> LocalDate = LocalDate::now,
    /** The local copy of any age: decides about NEW while a refresh is pending or failing. */
    private val cachedAiring: suspend (MediaId) -> SeriesAiring? = { null },
) {
    data class Publication(
        val rows: List<ContinueEntry>,
        val news: List<NewEpisode>,
        val preserve: Set<String>,
        val descriptions: Map<MediaId, MediaSummary>,
        val upcoming: List<Pair<UpNext, MediaSummary>> = emptyList(),
    )

    suspend fun observe(
        rows: Flow<List<ContinueEntry>>,
        favorites: Flow<List<FavoriteEntry>>,
        history: Flow<Pair<List<ProgressEntity>, List<WatchedEntity>>>,
        identities: suspend () -> app.plasmatv.core.model.media.MediaIdentityIndex = { app.plasmatv.core.model.media.MediaIdentityIndex() },
        configured: () -> Set<String> = { setOf(MediaId.TMDB, MediaId.KINOPOISK) },
        publish: suspend (Publication) -> Unit,
    ): Unit = coroutineScope {
        val continues = rows.shareIn(this, SharingStarted.Eagerly, replay = 1)
        val series = favorites.map { entries ->
            entries.map { it.summary.id }.filter { it.type == MediaType.SERIES }.toSet()
        }.distinctUntilChanged().shareIn(this, SharingStarted.Eagerly, replay = 1)
        val airing = MutableStateFlow<Map<MediaId, SeriesAiring>>(emptyMap())
        val descriptions = MutableStateFlow<Map<MediaId, MediaSummary>>(emptyMap())
        val date = MutableStateFlow(today())

        val snapshots = history.shareIn(this, SharingStarted.Eagerly, replay = 1)
        val seeds = snapshots.map { (progress, marks) ->
            WatchStates.upNextSeeds(progress.take(200), marks, identities(), configured()).take(10)
        }.distinctUntilChanged()
        val airingIds = combine(series, seeds) { favorites, upcoming ->
            favorites + upcoming.map { it.series }
        }.distinctUntilChanged()
        launch {
            airingIds.collectLatest { ids ->
                airing.update { it.filterKeys(ids::contains) }
                // Local copies first: they need neither network nor a turn within the refresh budget.
                for (id in ids - airing.value.keys) {
                    catalogRequest { cachedAiring(id) }?.let { copy -> airing.update { it + (id to copy) } }
                }
                var pending = ids.toList()
                while (true) {
                    date.value = today()
                    var attempted = 0
                    withTimeoutOrNull(REFRESH_BUDGET_MS) {
                        for (group in pending.chunked(PARALLEL_REQUESTS)) {
                            attempted += group.size
                            coroutineScope {
                                group.map { id -> async {
                                    // A failure keeps what is already known about the series.
                                    catalogRequest { loadAiring(id) }?.let { result -> airing.update { it + (id to result) } }
                                } }.awaitAll()
                            }
                        }
                    }
                    // Start with the series that got no turn if the refresh budget ran out.
                    pending = pending.drop(attempted) + pending.take(attempted)
                    delay(REFRESH_INTERVAL_MS)
                }
            }
        }
        launch {
            continues.map { rows -> watchNextContinuations(rows).map { it.media }.toSet() }
                .distinctUntilChanged().collectLatest { ids ->
                    descriptions.update { it.filterKeys(ids::contains) }
                    // Rows are published without waiting; a failed description is asked for again later.
                    var pause = FIRST_RETRY_MS
                    while (true) {
                        coroutineScope {
                            (ids - descriptions.value.keys).map { id -> async {
                                catalogRequest { loadDescription(id) }?.let { summary ->
                                    descriptions.update { it + (id to summary) }
                                }
                            } }.awaitAll()
                        }
                        if (descriptions.value.keys.containsAll(ids)) break
                        delay(pause)
                        pause = minOf(pause * 2, REFRESH_INTERVAL_MS)
                    }
                }
        }
        val airingsByDate = combine(airing, date, ::Pair)
        combine(continues, series, snapshots, airingsByDate, descriptions) { rows, favorites, (progress, watched), (airing, date), descriptions ->
            val ids = identities()
            val continuing = rows.mapTo(HashSet()) { ids.canonical(it.media) }
            val states = WatchStates.of(progress, watched)
            val upcoming = WatchStates.upNextSeeds(progress.take(200), watched, ids, configured()).take(10).mapNotNull { seed ->
                airing[seed.series]?.let { details ->
                    upNextOf(seed, details, states, date)?.let { it to details.summary }
                }
            }
            val candidates = favorites.filter { ids.canonical(it) !in continuing }
            val news = candidates.mapNotNull { id ->
                airing[id]?.let { newEpisodeOf(it.summary, it.lastAired, states, date) }
            }.sortedByDescending { it.episode.airDate }
            val preserve = candidates.filter { it !in airing }.mapTo(HashSet()) { it.key }
            Publication(rows, news, preserve, descriptions, upcoming)
        }.distinctUntilChanged().conflate().collect { publish(it) }
    }

    private suspend fun <T> catalogRequest(load: suspend () -> T): T? =
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            try {
                load()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (_: Exception) {
                null
            }
        }

    private companion object {
        const val PARALLEL_REQUESTS = 4
        const val REFRESH_BUDGET_MS = 12_000L
        const val REQUEST_TIMEOUT_MS = 4_000L
        const val REFRESH_INTERVAL_MS = 60 * 60 * 1000L
        const val FIRST_RETRY_MS = 15_000L
    }
}

package app.plasmatv.tv.ui.details

import app.plasmatv.core.catalog.ReleaseWhenUnused
import app.plasmatv.core.catalog.isCatalogCacheInvalidated
import app.plasmatv.core.model.media.CatalogEntryState
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.isTransient
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.loadState
import app.plasmatv.tv.ui.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Episodes of one season and the season they belong to, so a screen never shows them under another tab. */
data class SeasonEpisodesState(val season: Int?, val state: LoadState<List<EpisodeSummary>>) {
    /** What to draw for the tab [season]: anything that is not this season's own answer is still loading. */
    fun stateFor(season: Int?): LoadState<List<EpisodeSummary>> =
        if (season != null && season == this.season) state else LoadState.Loading
}

/** What the row of episodes draws; each has the height of a row of cards. An empty season is not a row without height. */
enum class SeasonRow { Skeleton, Failed, Empty, Cards }

fun seasonRow(state: LoadState<List<EpisodeSummary>>): SeasonRow = when (state) {
    LoadState.Loading -> SeasonRow.Skeleton
    is LoadState.Failed -> SeasonRow.Failed
    is LoadState.Content -> if (state.value.isEmpty()) SeasonRow.Empty else SeasonRow.Cards
}

/**
 * Season rows of the series card (18-design-system.md 8.2, 7.7). A season that was loaded is kept for the life of the
 * screen: coming back to its tab shows the row at once, with no skeleton. A failure is not kept.
 */
class SeasonEpisodes private constructor(
    private val scope: CoroutineScope,
    private val fetch: (suspend (Int) -> List<EpisodeSummary>)?,
    private val observe: ((Int) -> Flow<CatalogEntryState<List<EpisodeSummary>>>)?,
    private val invalidate: (suspend (Int) -> Unit)?,
) {
    constructor(scope: CoroutineScope, fetch: suspend (Int) -> List<EpisodeSummary>) :
        this(scope, fetch, null, null)

    constructor(
        scope: CoroutineScope,
        observe: (Int) -> Flow<CatalogEntryState<List<EpisodeSummary>>>,
        invalidate: (suspend (Int) -> Unit)? = null,
    ) : this(scope, null, observe, invalidate)

    internal var onStateChanged: ((SeasonEpisodesState) -> Unit)? = null

    private val _state = MutableStateFlow(SeasonEpisodesState(null, LoadState.Loading))
    val state: StateFlow<SeasonEpisodesState> = _state.asStateFlow()
    private val loaded = HashMap<Int, List<EpisodeSummary>>()
    private var activeSeason: Int? = null
    private var generation = 0
    private var job: Job? = null

    fun load(season: Int) {
        job?.cancel()
        activeSeason = season
        val gen = generation
        loaded[season]?.let { setState(SeasonEpisodesState(season, LoadState.Content(it))); return }
        setState(SeasonEpisodesState(season, LoadState.Loading))
        val obs = observe
        if (obs != null) {
            job = scope.launch(ReleaseWhenUnused) {
                try {
                    obs(season).collect { entry ->
                        ensureActive()
                        if (activeSeason != season || generation != gen) return@collect
                        val next = entry.toLoadState()
                        if (next is LoadState.Content && !entry.refreshing && entry.refreshError == null) loaded[season] = next.value
                        setState(SeasonEpisodesState(season, next))
                    }
                } catch (e: CancellationException) {
                    if (e.isCatalogCacheInvalidated() && currentCoroutineContext().isActive && activeSeason == season && generation == gen) {
                        setState(SeasonEpisodesState(season, LoadState.Failed(CatalogException(CatalogError.Unreachable).toUserMessage())))
                    } else {
                        throw e
                    }
                } catch (e: Exception) {
                    if (activeSeason == season && generation == gen) {
                        setState(SeasonEpisodesState(season, LoadState.Failed(e.toUserMessage())))
                    }
                }
            }
            return
        }
        job = scope.launch(ReleaseWhenUnused) {
            val result = loadState { fetch!!(season) }
            if (activeSeason != season || generation != gen) return@launch
            if (result is LoadState.Content) loaded[season] = result.value
            setState(SeasonEpisodesState(season, result))
        }
    }

    /** Retry a specific season: drops its local copy, invalidates its cache key, and reloads it. */
    fun retry(season: Int) {
        loaded.remove(season)
        val inv = invalidate
        if (inv == null) {
            load(season)
            return
        }
        job?.cancel()
        activeSeason = season
        val gen = generation
        setState(SeasonEpisodesState(season, LoadState.Loading))
        job = scope.launch {
            try {
                inv(season)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Proceed to load so the failure is surfaced through the normal state.
            }
            if (activeSeason != season || generation != gen) return@launch
            load(season)
        }
    }

    fun cancel() { job?.cancel() }

    /** Switches to [season] only if it is already cached for the displayed configuration. */
    fun selectCached(season: Int): Boolean {
        val cached = loaded[season] ?: return false
        job?.cancel()
        activeSeason = season
        setState(SeasonEpisodesState(season, LoadState.Content(cached)))
        return true
    }

    /**
     * Atomically replaces cached seasons after a background configuration switch without emitting
     * an intermediate Loading state or triggering [onStateChanged].
     */
    fun resetWith(season: Int?, episodes: List<EpisodeSummary>?) {
        job?.cancel()
        generation++
        loaded.clear()
        activeSeason = season
        _state.value = if (season != null && episodes != null) {
            loaded[season] = episodes
            SeasonEpisodesState(season, LoadState.Content(episodes))
        } else {
            SeasonEpisodesState(season, LoadState.Loading)
        }
    }

    /** Re-attaches the live observer for an already-loaded [season] without emitting Loading. */
    fun observeLoaded(season: Int) {
        val obs = observe ?: return
        if (activeSeason != season || season !in loaded) return
        job?.cancel()
        val gen = generation
        job = scope.launch(ReleaseWhenUnused) {
            try {
                obs(season).collect { entry ->
                    ensureActive()
                    if (activeSeason != season || generation != gen) return@collect
                    val next = entry.toLoadState()
                    if (next is LoadState.Loading) return@collect
                    if (next is LoadState.Content && !entry.refreshing && entry.refreshError == null) loaded[season] = next.value
                    setState(SeasonEpisodesState(season, next))
                }
            } catch (e: CancellationException) {
                if (!e.isCatalogCacheInvalidated() || !currentCoroutineContext().isActive) throw e
            } catch (e: Exception) {
                if (activeSeason == season && generation == gen) {
                    setState(SeasonEpisodesState(season, LoadState.Failed(e.toUserMessage())))
                }
            }
        }
    }

    /** Configuration changed (e.g. catalog language): drop cached seasons and reload the active one. */
    fun rebind() {
        generation++
        loaded.clear()
        val current = activeSeason
        if (current != null) {
            load(current)
        } else {
            job?.cancel()
            setState(SeasonEpisodesState(null, LoadState.Loading))
        }
    }

    private fun setState(next: SeasonEpisodesState) {
        _state.value = next
        onStateChanged?.invoke(next)
    }

    private fun CatalogEntryState<List<EpisodeSummary>>.toLoadState(): LoadState<List<EpisodeSummary>> {
        val err = refreshError
        val data = value
        return when {
            err != null && (!err.isTransient || data == null) -> LoadState.Failed(CatalogException(err).toUserMessage())
            data != null -> LoadState.Content(data)
            else -> LoadState.Loading
        }
    }
}

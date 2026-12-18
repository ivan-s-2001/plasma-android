package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.CatalogEntryState
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.ui.LoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeasonEpisodesTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 42)
    private fun season(number: Int, count: Int = 2) = (1..count).map {
        EpisodeSummary(EpisodeRef(series, number, it), "С$number Э$it", null, null, null, null)
    }

    @Test fun `episodes of the previous season are never shown for the new one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val loader = SeasonEpisodes(this) { number -> if (number == 2) gate.await(); season(number) }
        loader.load(1); runCurrent()
        assertEquals(LoadState.Content(season(1)), loader.state.value.stateFor(1))
        loader.load(2); runCurrent()
        // The tab already shows season 2 while the request is open: nothing of season 1 may be on screen.
        assertEquals(LoadState.Loading, loader.state.value.stateFor(2))
        gate.complete(Unit); runCurrent()
        assertEquals(LoadState.Content(season(2)), loader.state.value.stateFor(2))
    }

    @Test fun `a state of another season reads as loading even before the new request starts`() = runTest {
        val loader = SeasonEpisodes(this) { season(it) }
        loader.load(1); runCurrent()
        // The tab changed to season 3 but load(3) has not been called yet (it runs in an effect, one frame later).
        assertEquals(LoadState.Loading, loader.state.value.stateFor(3))
        assertEquals(LoadState.Loading, loader.state.value.stateFor(null))
    }

    @Test fun `a season that was loaded is shown at once when the tab comes back`() = runTest {
        var calls = 0
        val loader = SeasonEpisodes(this) { calls++; season(it) }
        loader.load(1); runCurrent()
        loader.load(2); runCurrent()
        loader.load(1)
        assertEquals(LoadState.Content(season(1)), loader.state.value.stateFor(1))
        runCurrent()
        assertEquals(2, calls)
    }

    @Test fun `a failed season is retried and the failure is not remembered`() = runTest {
        var fail = true
        val loader = SeasonEpisodes(this) { if (fail) error("net") else season(it) }
        loader.load(1); runCurrent()
        assertTrue(loader.state.value.stateFor(1) is LoadState.Failed)
        fail = false
        loader.load(1); runCurrent()
        assertEquals(LoadState.Content(season(1)), loader.state.value.stateFor(1))
    }

    @Test fun `a late answer of the abandoned season does not replace the current one`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val loader = SeasonEpisodes(this) { number -> if (number == 1) slow.await(); season(number) }
        loader.load(1); runCurrent()
        loader.load(2); runCurrent()
        slow.complete(Unit); runCurrent()
        assertEquals(2, loader.state.value.season)
        assertEquals(LoadState.Content(season(2)), loader.state.value.stateFor(2))
    }

    @Test fun `an answer without episodes keeps the height of the row and says so`() {
        assertEquals(SeasonRow.Cards, seasonRow(LoadState.Content(season(1))))
        assertEquals(SeasonRow.Empty, seasonRow(LoadState.Content(emptyList())))
        assertEquals(SeasonRow.Skeleton, seasonRow(LoadState.Loading))
        assertEquals(SeasonRow.Failed, seasonRow(LoadState.Failed(app.plasmatv.tv.ui.UserMessage("x"))))
    }

    @Test fun `observed season switch shows only its own key and ignores late updates of previous season`() = runTest {
        val season1Flow = MutableStateFlow<CatalogEntryState<List<EpisodeSummary>>>(CatalogEntryState(refreshing = true))
        val season2Flow = MutableStateFlow<CatalogEntryState<List<EpisodeSummary>>>(CatalogEntryState(refreshing = true))
        val loader = SeasonEpisodes(
            scope = backgroundScope,
            observe = { s -> if (s == 1) season1Flow else season2Flow },
        )
        loader.load(1); runCurrent()
        loader.load(2); runCurrent()
        // Late season 1 emission must never appear under season 2.
        season1Flow.value = CatalogEntryState(value = season(1), updatedAtMs = 100L, refreshing = false)
        runCurrent()
        assertEquals(2, loader.state.value.season)
        assertEquals(LoadState.Loading, loader.state.value.stateFor(2))

        season2Flow.value = CatalogEntryState(value = season(2), updatedAtMs = 200L, refreshing = false)
        runCurrent()
        assertEquals(LoadState.Content(season(2)), loader.state.value.stateFor(2))
    }

    @Test fun `observed season retry invalidates only that season key and reloads it`() = runTest {
        val invalidated = mutableListOf<Int>()
        var failSeason1 = true
        val loader = SeasonEpisodes(
            scope = this,
            observe = { s ->
                if (s == 1 && failSeason1) flowOf(CatalogEntryState(refreshing = false, refreshError = CatalogError.Unreachable))
                else flowOf(CatalogEntryState(value = season(s), updatedAtMs = 100L, refreshing = false))
            },
            invalidate = { s -> invalidated += s },
        )
        loader.load(1); runCurrent()
        assertTrue(loader.state.value.stateFor(1) is LoadState.Failed)
        failSeason1 = false
        loader.retry(1); runCurrent()
        assertEquals(listOf(1), invalidated)
        assertEquals(LoadState.Content(season(1)), loader.state.value.stateFor(1))
    }

    @Test fun `observed season propagates CancellationException without emitting Failed state`() = runTest {
        val loader = SeasonEpisodes(
            scope = this,
            observe = {
                flow {
                    throw CancellationException("cancelled")
                }
            },
        )
        loader.load(1); runCurrent()
        assertEquals(LoadState.Loading, loader.state.value.stateFor(1))
    }
}

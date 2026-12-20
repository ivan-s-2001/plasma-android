package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Rating
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.core.model.recommendations.TitleActivity
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchedEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Щели 1 и подпись `seen` (§5.2 исследования startup-sync-freshness-2026-12, решение владельца 2026-12-16):
 * первый пересчёт процесса ждёт конца «догоняем» (вариант 2 — без двойной работы на устаревшей истории),
 * а подпись включает хеш множества `seen`, а не его размер. Мутации ключевых условий ловятся здесь:
 * без ожидания — тест 1 (пересчёт успевает на старой истории); без ожидания при `lastRunMs == 0` — тест 2;
 * подпись по размеру — тест 4 (замена тайтла при том же размере не меняет подпись).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationsCatchUpTest {
    private val now = 1_800_000_000_000L
    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun title(id: MediaId) = MediaSummary(id, "Title-${id.value}", null, 2020, null,
        listOf("Драма"), Rating("TMDB", 7.5, 500), Artwork(null, null))
    private fun settings() = AppSettings(
        tmdbKey = "k", catalogAdapter = "tmdb", searchEndpoints = emptyMap(), lastSearchAdapter = "",
        torrServerUrl = "", torrServerUser = "", torrServerPassword = "", recoUseHistory = true, language = "ru",
    )

    private fun repository(
        catchingUp: kotlinx.coroutines.flow.Flow<Boolean>,
        sourceCalls: () -> Unit = {},
        scope: CoroutineScope,
    ) = RecommendationsRepository(
        historyFlow = MutableStateFlow(emptyList<ProgressEntity>() to listOf(WatchedEntity(movie(1).key, true, 1, now - 1000))),
        favorites = flowOf(emptyList<FavoriteEntry>()),
        settings = flowOf(settings()),
        store = MemoryRecoStore(),
        source = { sourceCalls(); RelatedTitlesSource { (101L..106L).map { title(movie(it)) } } },
        genresOf = { listOf("Драма") },
        collections = { throw IllegalStateException("collections are not part of this test") },
        scope = scope,
        playback = PlaybackActivity(),
        catchingUp = catchingUp,
        clock = { now },
        monotonicMs = { 0L },
    )

    @Test fun `the first calculation of the process waits for «догоняем» to finish`() = runTest {
        val catchingUp = MutableStateFlow(true)
        var sourceCalls = 0
        val repo = repository(catchingUp, { sourceCalls++ }, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()))
        repo.start()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("no calculation on the stale history while «догоняем»", 0, sourceCalls)
        assertNull(repo.latest.value)
        assertFalse(repo.initialEvaluationComplete.value)
        catchingUp.value = false
        runCurrent()
        assertTrue("the calculation runs once the exchange lands, on the fresh history", sourceCalls > 0)
        assertTrue(repo.initialEvaluationComplete.value)
    }

    @Test fun `without «догоняем» the first calculation runs without waiting`() = runTest {
        var sourceCalls = 0
        val repo = repository(flowOf(false), { sourceCalls++ }, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()))
        repo.start()
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(sourceCalls > 0)
    }

    private fun minimalRepository(scope: CoroutineScope) = RecommendationsRepository(
        historyFlow = flowOf(emptyList<ProgressEntity>() to emptyList<WatchedEntity>()),
        favorites = flowOf(emptyList<FavoriteEntry>()),
        settings = flowOf(settings()),
        store = MemoryRecoStore(),
        source = { throw IllegalStateException() },
        genresOf = { null },
        collections = { throw IllegalStateException() },
        scope = scope,
        playback = PlaybackActivity(),
    )

    @Test fun `the signature hashes the seen set, not its size`() {
        val repo = minimalRepository(CoroutineScope(SupervisorJob()))
        val activity = TitleActivity(movie(1), finished = true, lastEventMs = now)
        fun inputs(seen: Set<MediaId>) = RecoInputs(listOf(activity), seen)
        val base = repo.signature(inputs(setOf(movie(1))), true, 0L, "ru")
        assertEquals("the same input gives the same signature", base, repo.signature(inputs(setOf(movie(1))), true, 0L, "ru"))
        assertEquals("the same members in another iteration order give the same signature",
            repo.signature(inputs(setOf(movie(1), movie(2))), true, 0L, "ru"),
            repo.signature(inputs(linkedSetOf(movie(2), movie(1))), true, 0L, "ru"))
        assertNotEquals("a swap of one title at the same size must change the signature",
            base, repo.signature(inputs(setOf(movie(2))), true, 0L, "ru"))
        assertNotEquals("adding a seen title changes the signature", base, repo.signature(inputs(setOf(movie(1), movie(2))), true, 0L, "ru"))
    }
}

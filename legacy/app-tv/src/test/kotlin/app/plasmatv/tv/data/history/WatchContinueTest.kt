package app.plasmatv.tv.data.history

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.WatchState
import app.plasmatv.tv.ui.components.watchKeyOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «Продолжить просмотр» (11-decisions 2026-11-17): последний просмотр тайтла, если он не досмотрен
 * и позиция ≥ 30 с. Ручная отметка «просмотрено» — тоже досмотр: тайтл уходит из ряда, а снятие
 * отметки возвращает его, пока прогресс остался. Правило одно — [WatchStates.markedWatched],
 * тот же, что у статуса карточки (7.3a).
 */
class WatchContinueTest {
    private val movie = MediaId.tmdb(MediaType.MOVIE, 42)
    private val series = MediaId.tmdb(MediaType.SERIES, 7)

    private fun row(key: String, pos: Long, dur: Long = 10_000_000, finished: Boolean = false, at: Long = 100) =
        ProgressEntity(key, "btih:aa/1", "aa", "f.mkv", null, pos, dur, finished, 0, "s", 1, at)
    private fun mark(key: String, watched: Boolean, at: Long) = WatchedEntity(key, watched, 0, at)

    @Test fun `unfinished movie past the threshold stays in the row`() {
        assertTrue(continueEntries(listOf(row(movie.key, 40_000)), emptyList(), 20).any { it.media == movie })
        // Below the resume threshold: not a continuation (existing rule).
        assertTrue(continueEntries(listOf(row(movie.key, 20_000)), emptyList(), 20).isEmpty())
    }

    @Test fun `movie marked watched leaves the row — both mark paths use the same key`() {
        // Path 1 — the card button (DetailsViewModel.setWatched): the movie key itself.
        val cardKey = movie.key
        // Path 2 — the card menu (TitleMenu MARK_WATCHED): watchKeyOf for a movie.
        val menuKey = watchKeyOf(movie, WatchState.InProgress(40_000, 10_000_000))
        assertEquals(cardKey, menuKey)
        val entries = continueEntries(listOf(row(movie.key, 40_000, at = 100)), listOf(mark(menuKey!!, true, 200)), 20)
        assertTrue(entries.none { it.media == movie })
    }

    @Test fun `unmark returns the movie while the progress remains`() {
        val entries = continueEntries(listOf(row(movie.key, 40_000, at = 100)), listOf(mark(movie.key, false, 200)), 20)
        assertTrue(entries.any { it.media == movie })
    }

    @Test fun `a newer viewing overrides the older watched mark`() {
        // Marked watched, then watched again from a new generation: in progress, back in the row.
        val entries = continueEntries(listOf(row(movie.key, 40_000, at = 300)), listOf(mark(movie.key, true, 200)), 20)
        assertTrue(entries.any { it.media == movie })
    }

    @Test fun `series follows its latest viewing`() {
        val e1 = "$series/s1e1"
        val e2 = "$series/s1e2"
        // Latest viewing is s1e2 in progress and marked watched: the series leaves the row.
        assertTrue(continueEntries(listOf(row(e2, 40_000, at = 100)), listOf(mark(e2, true, 200)), 20).none { it.media == series })
        // The mark is on an older episode, the latest viewing is newer and unmarked: the series stays.
        val rows = listOf(row(e1, 40_000, at = 100), row(e2, 50_000, at = 300))
        assertTrue(continueEntries(rows, listOf(mark(e1, true, 200)), 20).any { it.media == series })
    }

    @Test fun `finished latest viewing stays out of the row`() {
        assertTrue(continueEntries(listOf(row("$series/s1e1", 9_900_000, finished = true)), emptyList(), 20).isEmpty())
        assertTrue(continueEntries(listOf(row(movie.key, 9_900_000, finished = true)), emptyList(), 20).isEmpty())
    }

    @Test fun `one rule for the card status and the continue row`() {
        val scenarios = listOf(
            Triple(row(movie.key, 40_000, at = 100), mark(movie.key, true, 200), false),  // newer watched mark: out
            Triple(row(movie.key, 40_000, at = 300), mark(movie.key, true, 200), true),   // older mark: in
            Triple(row(movie.key, 40_000, at = 100), mark(movie.key, false, 200), true),  // unmark: in
            Triple(row(movie.key, 40_000, at = 100), null, true),                        // no mark: in
        )
        for ((r, m, inRow) in scenarios) {
            val marks = listOfNotNull(m)
            assertEquals(inRow, continueEntries(listOf(r), marks, 20).any { it.media == movie })
            assertEquals(!inRow, WatchStates.of(listOf(r), marks)[movie.key] is WatchState.Watched)
        }
    }
}
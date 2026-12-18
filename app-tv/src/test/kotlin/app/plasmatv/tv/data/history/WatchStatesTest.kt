package app.plasmatv.tv.data.history

import app.plasmatv.design.EpisodeNumber
import app.plasmatv.design.WatchState
import app.plasmatv.design.remainingWords
import app.plasmatv.design.watchStatusText
import org.junit.Assert.*
import org.junit.Test

class WatchStatesTest {
    private val movie = "tmdb:movie:1"
    private val series = "tmdb:tv:7"
    private fun row(key: String, pos: Long, dur: Long = 6_000_000, finished: Boolean = false, at: Long, source: String = "btih:aa/1", title: String? = null) =
        ProgressEntity(key, source, "aa", "f.mkv", title, pos, dur, finished, 0, "s", 1, at)
    private fun mark(key: String, watched: Boolean, at: Long) = WatchedEntity(key, watched, 0, at)

    @Test fun `unstarted media has no status`() {
        assertTrue(WatchStates.of(emptyList(), emptyList()).isEmpty())
        // Too short to resume: still nothing.
        assertNull(WatchStates.of(listOf(row(movie, 10_000, at = 1)), emptyList())[movie])
    }

    @Test fun `resumable position is in progress`() {
        assertEquals(WatchState.InProgress(1_000_000, 6_000_000), WatchStates.of(listOf(row(movie, 1_000_000, at = 1)), emptyList())[movie])
    }

    @Test fun `finished viewing is watched even before its mark arrives`() {
        assertEquals(WatchState.Watched(5), WatchStates.of(listOf(row(movie, 5_900_000, finished = true, at = 5)), emptyList())[movie])
        assertEquals(WatchState.Watched(6), WatchStates.of(listOf(row(movie, 5_900_000, finished = true, at = 5)), listOf(mark(movie, true, 6)))[movie])
    }

    @Test fun `manual marks override older progress and are overridden by newer viewing`() {
        // Marked watched from the card after a partial viewing.
        assertEquals(WatchState.Watched(9), WatchStates.of(listOf(row(movie, 1_000_000, at = 5)), listOf(mark(movie, true, 9)))[movie])
        // Watching again after the mark: in progress.
        assertTrue(WatchStates.of(listOf(row(movie, 1_000_000, at = 12)), listOf(mark(movie, true, 9)))[movie] is WatchState.InProgress)
        // Unmarked after finishing: no status.
        assertNull(WatchStates.of(listOf(row(movie, 5_900_000, finished = true, at = 5)), listOf(mark(movie, false, 9)))[movie])
        // Marked without ever playing.
        assertEquals(WatchState.Watched(3), WatchStates.of(emptyList(), listOf(mark(movie, true, 3)))[movie])
    }

    @Test fun `latest source of one entity wins`() {
        val states = WatchStates.of(listOf(row(movie, 5_900_000, finished = true, at = 5, source = "btih:aa/1"),
            row(movie, 2_000_000, at = 8, source = "btih:bb/1")), emptyList())
        assertEquals(WatchState.InProgress(2_000_000, 6_000_000), states[movie])
    }

    @Test fun `series shows the episode in progress and episodes keep their own status`() {
        val states = WatchStates.of(listOf(
            row("$series/s1e2", 5_900_000, finished = true, at = 1),
            row("$series/s1e3", 1_740_000, at = 2),
        ), listOf(mark("$series/s1e2", true, 1)))
        val progress = WatchState.InProgress(1_740_000, 6_000_000, EpisodeNumber(1, 3))
        assertEquals(progress, states[series])
        assertEquals(progress, states["$series/s1e3"])
        assertEquals(WatchState.Watched(1), states["$series/s1e2"])
    }

    @Test fun `series whose latest episode is finished is not shown as watched`() {
        val states = WatchStates.of(listOf(row("$series/s1e1", 5_900_000, finished = true, at = 1)), listOf(mark("$series/s1e1", true, 1)))
        assertNull(states[series])
        assertEquals(WatchState.Watched(1), states["$series/s1e1"])
    }

    @Test fun `unmapped series file is progress only, never watched`() {
        assertTrue(WatchStates.of(listOf(row(series, 1_000_000, at = 1)), emptyList())[series] is WatchState.InProgress)
        assertNull(WatchStates.of(listOf(row(series, 5_900_000, finished = true, at = 1)), emptyList())[series])
    }

    @Test fun `history has one entry per title, newest first`() {
        val entries = WatchStates.history(listOf(
            row(movie, 5_900_000, finished = true, at = 1, title = "Фильм"),
            row("$series/s1e1", 5_900_000, finished = true, at = 2),
            row("$series/s1e2", 1_000_000, at = 3, title = "Сериал"),
        ), emptyList())
        assertEquals(listOf(series, movie), entries.map { it.media.key })
        assertEquals(2, entries[0].episode?.episode)
        assertTrue(entries[0].state is WatchState.InProgress)
        assertEquals(WatchState.Watched(1), entries[1].state)
        assertEquals("Сериал", entries[0].title)
    }

    @Test fun `status texts`() {
        assertEquals("ещё 1 ч 41 мин", remainingWords(4_360_000, 10_420_000))
        assertEquals("ещё 47 мин", remainingWords(0, 47 * 60_000L + 5_000))
        assertEquals("ещё 2 ч", remainingWords(0, 120 * 60_000L))
        assertNull(remainingWords(5_970_000, 6_000_000))
        assertEquals("На 1:12:40 · ещё 1 ч 41 мин", watchStatusText(WatchState.InProgress(4_360_000, 10_420_000), wide = true))
        assertEquals("С1 Э3 · на 29:04 · ещё 47 мин", watchStatusText(WatchState.InProgress(1_744_000, 1_744_000 + 47 * 60_000L + 30_000, EpisodeNumber(1, 3)), wide = true))
        assertEquals("Ещё 46 мин", watchStatusText(WatchState.InProgress(0, 46 * 60_000L + 10_000), wide = false))
        assertEquals("С2 Э7 · ещё 31 мин", watchStatusText(WatchState.InProgress(0, 31 * 60_000L + 10_000, EpisodeNumber(2, 7)), wide = false))
        assertEquals("Просмотрено · 2 сезона", watchStatusText(WatchState.Watched(0, seasons = 2), wide = true))
        assertNull(watchStatusText(WatchState.None, wide = true))
    }
}

package app.plasmatv.tv.remote

import app.plasmatv.tv.data.history.*
import org.junit.Assert.*
import org.junit.Test

class RemoteWatchSnapshotTest {
    private fun row(key: String, position: Long, at: Long, finished: Boolean = false) =
        ProgressEntity(key, "btih:aa/1", "aa", "file.mkv", "Title", position, 1_000_000, finished, 0, "s", 1, at)
    @Test fun resumeThresholdAndManualPrecedenceAreTheTvRules() {
        assertNull(RemoteWatchSnapshot(listOf(row("tmdb:movie:1", 1000, 1)), emptyList()).progress("tmdb:movie:1"))
        val rows = listOf(row("tmdb:movie:1", 100_000, 20))
        assertFalse(RemoteWatchSnapshot(rows, listOf(WatchedEntity("tmdb:movie:1", true, 0, 10))).progress("tmdb:movie:1")!!.watched)
        assertTrue(RemoteWatchSnapshot(rows, listOf(WatchedEntity("tmdb:movie:1", true, 0, 30))).progress("tmdb:movie:1")!!.watched)
    }
    @Test fun episodeKeepsItsStatusWithoutMarkingTheWholeSeriesWatched() {
        val snapshot = RemoteWatchSnapshot(listOf(row("tmdb:tv:1/s1e3", 1_000_000, 20, true)),
            listOf(WatchedEntity("tmdb:tv:1/s1e3", true, 0, 20)))
        assertTrue(snapshot.progress("tmdb:tv:1/s1e3")!!.watched)
        assertNull(snapshot.progress("tmdb:tv:1"))
    }
}

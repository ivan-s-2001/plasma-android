package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.WatchedEntity
import org.junit.Assert.*
import org.junit.Test

class RecoActivitiesTest {
    private val movie = MediaId.tmdb(MediaType.MOVIE, 1)
    private val series = MediaId.tmdb(MediaType.SERIES, 7)
    private fun row(key: String, pos: Long, dur: Long = 6_000_000, finished: Boolean = false, at: Long) =
        ProgressEntity(key, "btih:aa/1", "aa", "f.mkv", null, pos, dur, finished, 0, "s", 1, at)
    private fun mark(key: String, watched: Boolean, at: Long) = WatchedEntity(key, watched, 0, at)
    private fun favorite(id: MediaId, at: Long) = FavoriteEntry(MediaSummary(id, "t", null, null, null, emptyList(), null, Artwork(null, null)), at)
    private fun build(progress: List<ProgressEntity> = emptyList(), watched: List<WatchedEntity> = emptyList(),
                      favorites: List<FavoriteEntry> = emptyList(), reset: Long = 0) = RecoActivities.build(progress, watched, favorites, reset)
    private fun RecoInputs.of(id: MediaId) = activities.single { it.media == id }

    @Test fun `finished movie is finished and fully watched`() {
        val a = build(progress = listOf(row(movie.key, 5_900_000, finished = true, at = 10))).of(movie)
        assertTrue(a.finished); assertEquals(1f, a.bestFraction, 0f); assertEquals(10, a.lastEventMs)
    }

    @Test fun `series counts episodes finished or marked and ignores a later unmark`() {
        val e1 = "${series.key}/s1e1"; val e2 = "${series.key}/s1e2"; val e3 = "${series.key}/s1e3"
        val a = build(
            progress = listOf(row(e1, 5_900_000, finished = true, at = 1), row(e2, 5_900_000, finished = true, at = 2), row(e3, 1_000_000, at = 3)),
            watched = listOf(mark(e2, false, 5)),
        ).of(series)
        // e2 was unmarked after finishing: one watched episode left.
        assertEquals(1, a.watchedEpisodes)
        assertFalse(a.finished)
        assertEquals(5, a.lastEventMs)
    }

    @Test fun `manual mark without any progress counts`() {
        assertTrue(build(watched = listOf(mark(movie.key, true, 4))).of(movie).finished)
        assertEquals(1, build(watched = listOf(mark("${series.key}/s2e5", true, 4))).of(series).watchedEpisodes)
    }

    @Test fun `short look is not a start, a longer one is`() {
        assertFalse(build(progress = listOf(row(movie.key, 10_000, at = 1))).of(movie).started)
        val a = build(progress = listOf(row(movie.key, 600_000, at = 1))).of(movie)
        assertTrue(a.started); assertEquals(0.1f, a.bestFraction, 1e-6f)
    }

    @Test fun `favorite is a signal with its time`() {
        val a = build(favorites = listOf(favorite(movie, 77))).of(movie)
        assertTrue(a.favorite); assertEquals(77, a.lastEventMs)
    }

    @Test fun `reset drops older events from the taste but not from the seen set`() {
        val progress = listOf(row(movie.key, 5_900_000, finished = true, at = 100), row("${series.key}/s1e1", 5_900_000, finished = true, at = 300))
        val result = build(progress, favorites = listOf(favorite(MediaId.tmdb(MediaType.MOVIE, 9), 50)), reset = 200)
        assertEquals(listOf(series), result.activities.map { it.media })
        // What was watched or bookmarked before the reset is still never recommended.
        assertEquals(setOf(movie, series, MediaId.tmdb(MediaType.MOVIE, 9)), result.seen)
    }

    @Test fun `seen is everything with a real look, mark or bookmark`() {
        val result = build(
            progress = listOf(row(movie.key, 10_000, at = 1), row(series.key, 700_000, at = 2)),
            watched = listOf(mark("tmdb:movie:3", true, 3), mark("tmdb:movie:4", false, 3)),
        )
        assertEquals(setOf(series, MediaId.tmdb(MediaType.MOVIE, 3)), result.seen)
    }

    @Test fun `legacy bookmark without a date survives until the first reset`() {
        assertEquals(1, build(favorites = listOf(favorite(movie, 0))).activities.size)
        assertEquals(0, build(favorites = listOf(favorite(movie, 0)), reset = 5).activities.size)
    }
}

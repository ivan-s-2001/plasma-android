package app.plasmatv.tv.ui.favorites

import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.core.model.media.*
import app.plasmatv.design.EpisodeNumber
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.episodeKey
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FavoritesModelTest {
    private val today = LocalDate.of(2026, 11, 23)
    private fun movie(id: Long, title: String = "M$id", year: Int? = null) =
        MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), title, null, year, null, emptyList(), null, Artwork(null, null))
    private fun series(id: Long, title: String = "S$id", year: Int? = null) =
        MediaSummary(MediaId.tmdb(MediaType.SERIES, id), title, null, year, null, emptyList(), null, Artwork(null, null))
    private fun episode(s: MediaSummary, season: Int, number: Int, aired: LocalDate?) =
        EpisodeSummary(EpisodeRef(s.id, season, number), "E$number", null, aired, null, null)

    @Test fun `recent sort puts newest first and dateless legacy entries last in stored order`() {
        val a = FavoriteEntry(movie(1), 0); val b = FavoriteEntry(movie(2), 0)
        val c = FavoriteEntry(movie(3), 2_000); val d = FavoriteEntry(movie(4), 5_000)
        val sorted = sortFavorites(listOf(a, b, c, d), FavoritesSort.RECENT)
        assertEquals(listOf(4, 3, 2, 1), sorted.map { it.summary.id.value.toInt() })
    }

    @Test fun `title sort is Russian alphabetical and ignores case`() {
        val list = listOf("яблоко", "Ёлка", "Арка", "бар", "Interstellar").mapIndexed { i, t -> FavoriteEntry(movie(i.toLong(), t), 0) }
        assertEquals(listOf("Interstellar", "Арка", "бар", "Ёлка", "яблоко"),
            sortFavorites(list, FavoritesSort.TITLE).map { it.summary.title })
    }

    @Test fun `year sort newest first and unknown year last`() {
        val list = listOf(movie(1, "A", 2014), movie(2, "B", null), movie(3, "C", 2026), movie(4, "D", 2014)).map { FavoriteEntry(it, 0) }
        assertEquals(listOf("C", "A", "D", "B"), sortFavorites(list, FavoritesSort.YEAR).map { it.summary.title })
    }

    @Test fun `filters by type and by anything in the history`() {
        val m1 = movie(1); val m2 = movie(2); val s1 = series(3); val s2 = series(4); val s3 = series(5)
        val states = mapOf(
            m1.id.key to WatchState.Watched(1),
            episodeKey(EpisodeRef(s1.id, 1, 2)) to WatchState.InProgress(1, 2, EpisodeNumber(1, 2)),
            m2.id.key to WatchState.None,
        )
        // s2 only has an unmapped file in the history; s3 nothing.
        val started = startedKeys(states, listOf(s2.id.key))
        val all = listOf(m1, m2, s1, s2, s3)
        assertEquals(listOf(m2, s3), all.filter { FavoritesFilter.UNWATCHED.accepts(it, started) })
        assertEquals(listOf(m1, m2), all.filter { FavoritesFilter.MOVIES.accepts(it, started) })
        assertEquals(listOf(s1, s2, s3), all.filter { FavoritesFilter.SERIES.accepts(it, started) })
    }

    @Test fun `new episode needs a recent aired regular episode that is not watched`() {
        val s = series(10)
        val fresh = episode(s, 2, 1, today.minusDays(1))
        assertEquals(NewEpisode(s, fresh), newEpisodeOf(s, fresh, emptyMap(), today))
        // Started but not finished still counts as new.
        val inProgress = mapOf(episodeKey(fresh.ref) to WatchState.InProgress(10, 100, EpisodeNumber(2, 1)))
        assertNotNull(newEpisodeOf(s, fresh, inProgress, today))
        assertNull(newEpisodeOf(s, fresh, mapOf(episodeKey(fresh.ref) to WatchState.Watched(5)), today))
        // Too old, in the future, special, no date, no data.
        assertNull(newEpisodeOf(s, episode(s, 2, 1, today.minusDays(NEW_EPISODE_WINDOW_DAYS + 1)), emptyMap(), today))
        assertNotNull(newEpisodeOf(s, episode(s, 2, 1, today.minusDays(NEW_EPISODE_WINDOW_DAYS)), emptyMap(), today))
        assertNull(newEpisodeOf(s, episode(s, 2, 1, today.plusDays(1)), emptyMap(), today))
        assertNull(newEpisodeOf(s, episode(s, 0, 1, today), emptyMap(), today))
        assertNull(newEpisodeOf(s, episode(s, 2, 1, null), emptyMap(), today))
        assertNull(newEpisodeOf(s, null, emptyMap(), today))
        // An episode of another series is never attributed to this one.
        assertNull(newEpisodeOf(s, episode(series(11), 1, 1, today), emptyMap(), today))
        assertNull(newEpisodeOf(movie(10), fresh, emptyMap(), today))
    }

    @Test fun `new episode caption`() {
        val s = series(1)
        assertEquals("С2 Э1 · вышла вчера", newEpisodeCaption(episode(s, 2, 1, today.minusDays(1)), today, TestStrings.ru, "ru"))
        assertEquals("С1 Э8 · вышла сегодня", newEpisodeCaption(episode(s, 1, 8, today), today, TestStrings.ru, "ru"))
        assertEquals("С4 Э6 · вышла 18 ноября", newEpisodeCaption(episode(s, 4, 6, LocalDate.of(2026, 11, 18)), today, TestStrings.ru, "ru"))
    }

    @Test fun `count words`() {
        assertEquals("24 фильма и сериала", favoritesCount(List(12) { movie(it.toLong()) } + List(12) { series(it.toLong()) }, TestStrings.ru))
        assertEquals("1 фильм", favoritesCount(listOf(movie(1)), TestStrings.ru))
        assertEquals("3 сериала", favoritesCount(List(3) { series(it.toLong()) }, TestStrings.ru))
        assertEquals("11 фильмов", favoritesCount(List(11) { movie(it.toLong()) }, TestStrings.ru))
        assertEquals("21 фильм и сериал", favoritesCount(List(20) { movie(it.toLong()) } + series(1), TestStrings.ru))
    }
}

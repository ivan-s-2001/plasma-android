package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.*
import app.plasmatv.design.WatchState
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CatalogVisibilityTest {
    private val today = LocalDate.of(2026, 12, 22)
    private fun title(id: Long, year: Int? = null, date: LocalDate? = null, type: MediaType = MediaType.MOVIE) =
        MediaSummary(MediaId.tmdb(type, id), "Title", null, year, null, emptyList(), null, Artwork(null, null), releaseDate = date)

    @Test fun `future known dates hidden but unknown and today remain visible`() {
        val filter = CatalogVisibility(hideUpcoming = true, today = today)
        assertFalse(filter.shows(title(1, 2026, today.plusDays(1))))
        assertFalse(filter.shows(title(2, 2027)))
        assertTrue(filter.shows(title(3, 2026, today)))
        assertTrue(filter.shows(title(4, 2026, null)))
        assertTrue(filter.shows(title(5)))
        assertFalse(filter.shows(title(6, 2026, today.plusDays(1), MediaType.SERIES)))
    }

    @Test fun `watched movies only disappear, ongoing and unknown series stay`() {
        val watched = title(1)
        val unfinished = title(2)
        val series = title(3, type = MediaType.SERIES)
        val unknown = title(4)
        val filter = CatalogVisibility(hideWatched = true, watched = mapOf(
            watched.id.key to WatchState.Watched(100),
            unfinished.id.key to WatchState.InProgress(100, 1000, null),
            series.id.key to WatchState.Watched(100),
        ), today = today)
        assertEquals(listOf(unfinished, series, unknown), filter.apply(listOf(watched, unfinished, series, unknown)))
    }

    @Test fun `watched movie from the matched source is hidden too`() {
        val kp = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "123")
        val item = title(1).copy(searchAliases = setOf(kp))
        val filter = CatalogVisibility(hideWatched = true, watched = mapOf(kp.key to WatchState.Watched(100)))
        assertFalse(filter.shows(item))
    }

    @Test fun `rating filter retains unknown scores and includes threshold`() {
        val filter = CatalogVisibility(minRating = 7)
        val below = title(1).copy(rating = Rating("TMDB", 6.9, 100))
        val exact = title(2).copy(rating = Rating("TMDB", 7.0, 100))
        val unknown = title(3)
        val unrated = title(4).copy(rating = Rating("TMDB", 0.0, 0))
        assertEquals(listOf(exact, unknown, unrated), filter.apply(listOf(below, exact, unknown, unrated)))
    }

    @Test fun `off policy returns raw list unchanged`() {
        val raw = listOf(title(1, 2027))
        val filter = CatalogVisibility(today = today)
        assertSame(raw, filter.apply(raw))
    }
}

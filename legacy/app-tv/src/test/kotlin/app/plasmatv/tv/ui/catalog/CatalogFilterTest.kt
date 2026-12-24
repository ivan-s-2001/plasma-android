package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.*
import org.junit.Test

class CatalogFilterTest {
    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "T$id", null, null, null, emptyList(), null, Artwork(null, null))

    @Test fun panelFiltersMapToCatalogFilter() {
        val f = BrowseFilter(MediaType.MOVIE, years = YearRange.Y2010, country = "KR", rating = RatingFloor.R7, runtime = RuntimeRange.MEDIUM)
        val c = f.toCatalog()
        assertEquals(2010, c.yearFrom); assertEquals(2019, c.yearTo)
        assertEquals("KR", c.country)
        assertEquals(7.0, c.minRating!!, 0.0)
        assertEquals(90, c.runtimeFrom); assertEquals(120, c.runtimeTo)
        assertEquals(4, f.panelCount)
    }

    @Test fun seriesRuntimeIsPerEpisodeAndLongHasNoUpperBound() {
        val c = BrowseFilter(MediaType.SERIES, runtime = RuntimeRange.LONG).toCatalog()
        assertEquals(60, c.runtimeFrom)
        assertNull(c.runtimeTo)
        assertEquals("Больше часа", TestStrings.ru(RuntimeRange.LONG.label(MediaType.SERIES)))
        assertEquals("Over an hour", TestStrings.en(RuntimeRange.LONG.label(MediaType.SERIES)))
    }

    @Test fun resetKeepsTypeGenreAndSort() {
        val f = BrowseFilter(MediaType.SERIES, genreId = "18", years = YearRange.OLDER, country = "US", sort = CatalogSort.RATING,
            rating = RatingFloor.R8, runtime = RuntimeRange.SHORT)
        val r = f.resetPanel()
        assertEquals(BrowseFilter(MediaType.SERIES, genreId = "18", sort = CatalogSort.RATING), r)
        assertEquals(0, r.panelCount)
        assertEquals(CatalogFilter(MediaType.SERIES, "18", sort = CatalogSort.RATING), r.toCatalog())
    }

    @Test fun foundTextUsesTheReportedTotalOnly() {
        val ru = TestStrings.ru
        assertNull(foundText(null, MediaType.MOVIE, ru))
        assertEquals("Найдено ≈ 3\u00A0200 фильмов", foundText(3200, MediaType.MOVIE, ru))
        assertEquals("Найдено ≈ 21 сериал", foundText(21, MediaType.SERIES, ru))
        assertEquals("Найдено ≈ 3 сериала", foundText(3, MediaType.SERIES, ru))
        assertEquals("Ничего не найдено", foundText(0, MediaType.MOVIE, ru))
        assertEquals("Найдено больше 20\u00A0000 фильмов", foundText(20001, MediaType.MOVIE, ru))
        assertEquals("Найдено ≈ 20\u00A0000 сериалов", foundText(20000, MediaType.SERIES, ru))
    }

    @Test fun foundTextInEnglishHasNoRussian() {
        val en = TestStrings.en
        assertEquals("Found ≈ 3\u00A0200 movies", foundText(3200, MediaType.MOVIE, en))
        assertEquals("Found ≈ 1 movie", foundText(1, MediaType.MOVIE, en))
        assertEquals("Nothing found", foundText(0, MediaType.MOVIE, en))
        assertEquals("Found more than 20\u00A0000 series", foundText(20001, MediaType.SERIES, en))
    }

    @Test fun countriesAreNamedInTheLanguageOfTheProfile() {
        assertEquals("Южная Корея", countryName("KR", TestStrings.ru))
        assertEquals("South Korea", countryName("KR", TestStrings.en))
        assertEquals(COUNTRY_CODES.size, COUNTRY_CODES.map { countryName(it, TestStrings.en) }.toSet().size)
    }

    @Test fun newFilterKeepsTitlesUntilTheFirstPageAndTakesTheTotal() = runTest {
        val pager = Pager(this)
        pager.reset { page -> Page(listOf(item(1), item(2)), page, 3, totalResults = 60) }
        runCurrent()
        assertEquals(60, pager.state.value.total)
        val next = CompletableDeferred<Page<MediaSummary>>()
        pager.reset(keepItems = true) { next.await() }
        runCurrent()
        val waiting = pager.state.value
        assertTrue(waiting.stale && waiting.loading)
        assertEquals(listOf(1L, 2L), waiting.items.map { it.id.value.toLong() })
        assertNull("no made-up number while loading", waiting.total)
        next.complete(Page(listOf(item(2), item(5)), 1, 1, totalResults = 2))
        runCurrent()
        val done = pager.state.value
        assertFalse(done.stale)
        assertEquals("replaced, not appended", listOf(2L, 5L), done.items.map { it.id.value.toLong() })
        assertEquals(2, done.total)
    }

    @Test fun failedFilterDoesNotWipeTheGridAndRetryReplacesIt() = runTest {
        val pager = Pager(this)
        pager.reset { page -> Page(listOf(item(1)), page, 1) }
        runCurrent()
        var fail = true
        pager.reset(keepItems = true) { page -> if (fail) throw CatalogException(CatalogError.Unreachable) else Page(listOf(item(7)), page, 1) }
        runCurrent()
        assertNotNull(pager.state.value.error)
        assertTrue(pager.state.value.stale)
        assertEquals(listOf(1L), pager.state.value.items.map { it.id.value.toLong() })
        fail = false
        pager.loadMore(); runCurrent()
        assertEquals(listOf(7L), pager.state.value.items.map { it.id.value.toLong() })
        assertFalse(pager.state.value.stale)
    }

    @Test fun quickFilterChangesCancelTheOlderRequest() = runTest {
        val pager = Pager(this)
        val slow = CompletableDeferred<Page<MediaSummary>>()
        pager.reset(keepItems = true) { slow.await() }
        runCurrent()
        pager.reset(keepItems = true) { Page(listOf(item(9)), 1, 1, 1) }
        runCurrent()
        slow.complete(Page(listOf(item(1)), 1, 1, 1)); runCurrent()
        assertEquals(listOf(9L), pager.state.value.items.map { it.id.value.toLong() })
    }
}

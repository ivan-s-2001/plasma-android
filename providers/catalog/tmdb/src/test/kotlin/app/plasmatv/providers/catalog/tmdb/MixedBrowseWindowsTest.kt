package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import java.time.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MixedBrowseWindowsTest {
    private val today = LocalDate.of(2026, 12, 22)
    private val clock = Clock.fixed(today.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
    private fun title(id: Long, score: Double = 7.0, year: Int? = null, date: LocalDate? = null) =
        MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "Title $id", null, year, null, emptyList(),
            Rating("TMDB", score, 1000), Artwork(null, null), releaseDate = date)

    @Test fun adjacentPageCandidatesAreRankedBeforeFirstPageAndSecondUsesSameWindow() = runTest {
        val windows = MixedBrowseWindows(clock)
        val filter = CatalogFilter(MediaType.MOVIE, sort = CatalogSort.RATING)
        val calls = mutableListOf<Int>()
        val loader: suspend (Int) -> Page<MediaSummary> = { n ->
            calls += n
            Page(if (n == 1) listOf(title(1, 8.0), title(2, 6.0)) else listOf(title(3, 9.0), title(4, 7.0)), n, 3)
        }
        assertEquals(listOf("3", "1"), windows.page(filter, 1, loader).items.map { it.id.value })
        assertEquals(listOf("4", "2"), windows.page(filter, 2, loader).items.map { it.id.value })
        assertEquals(listOf(1, 2), calls.sorted())
    }

    @Test fun slowLookaheadDoesNotHoldFirstPageIndefinitely() = runTest {
        val windows = MixedBrowseWindows(clock)
        val filter = CatalogFilter(MediaType.MOVIE, sort = CatalogSort.NEWEST)
        val first = Page(listOf(title(1)), 1, 4)
        assertEquals(first, windows.page(filter, 1) { n ->
            if (n == 1) first else { kotlinx.coroutines.delay(60_000); Page(listOf(title(2)), 2, 4) }
        })
    }

    @Test fun releaseMetadataDistinguishesFuturePastAndUnknown() {
        assertEquals(ReleaseStatus.UPCOMING, title(1, year = 2027).releaseStatus(today))
        assertEquals(ReleaseStatus.UPCOMING, title(2, date = today.plusDays(1)).releaseStatus(today))
        assertEquals(ReleaseStatus.DATED_RELEASED, title(3, date = today).releaseStatus(today))
        assertEquals(ReleaseStatus.UNKNOWN, title(4, year = 2020).releaseStatus(today))
        assertEquals(ReleaseStatus.UNKNOWN, title(5).releaseStatus(today))
    }
}

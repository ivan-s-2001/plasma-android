package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.recommendations.ForYouPart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ForYouPagingTest {
    private fun item(n: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, n), "t$n", null, null, null, emptyList(), null, Artwork(null, null))
    private fun items(range: LongRange) = range.map(::item)
    private val requested = mutableListOf<Int>()
    private var split: Int? = -1

    private fun paging(personal: List<MediaSummary>) = ForYouPaging(
        { ForYouPart(personal, 321) },
        { page -> requested += page; Page(items((page * 100L)..(page * 100L + 2)), page, 10) },
    ) { split = it }

    @Test fun `personal part is page one and the popular tail starts at page four`() = runBlocking {
        val p = paging(items(1L..5L))
        val first = p.page(1)
        assertEquals(5, first.items.size); assertTrue(first.hasMore); assertEquals(321, first.totalResults)
        assertEquals(5, split)
        // Nothing was requested for page one itself: pages 1–3 are the personal part's source.
        assertTrue(requested.isEmpty())
        val second = p.page(2)
        assertEquals(listOf(4), requested)
        assertEquals(2, second.page)
        assertEquals(8, second.totalPages) // list page 2 is TMDB page 4: 10 TMDB pages end at list page 8
        assertEquals(listOf(400L, 401L, 402L), second.items.map { it.id.value.toLong() })
        p.page(3)
        assertEquals(listOf(4, 5), requested)
    }

    @Test fun `last popular page ends the list`() = runBlocking {
        val p = paging(items(1L..2L))
        p.page(1)
        // TMDB page 10 is list page 8 of 8.
        val last = ForYouPaging({ ForYouPart(items(1L..2L), null) }, { page -> Page(items(1L..2L), page, 10) }) { }
        last.page(1)
        assertFalse(last.page(8).hasMore)
        assertTrue(last.page(7).hasMore)
    }

    @Test fun `empty personal part means no divider and the popular list from page one`() = runBlocking {
        val p = paging(emptyList())
        val first = p.page(1)
        assertNull(split)
        assertEquals(listOf(1), requested)
        assertEquals(1, first.page)
        p.page(2)
        assertEquals(listOf(1, 2), requested)
    }

    @Test fun `no repeats between the personal part and the tail`() = runTest {
        // The pager keeps each title once, the first occurrence wins: a personal title the popular tail lists again stays above the line.
        val p = ForYouPaging({ ForYouPart(items(1L..3L), null) }, { page -> Page(items(3L..6L), page, 10) }) { }
        val pager = Pager(this)
        pager.reset { page -> p.page(page) }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), pager.state.value.items.map { it.id.value.toLong() })
    }
}

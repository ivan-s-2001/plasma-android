package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.home.FirstPageCache
import app.plasmatv.tv.data.home.StoredPage
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogFeedTest {
    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "T$id", null, null, null, emptyList(), null, Artwork(null, null))
    private val popular = CatalogSection("popular", "Popular", MediaType.MOVIE)
    private val top = CatalogSection("top", "Top", MediaType.MOVIE)

    private fun HomeRow.ids() = (state as LoadState.Content).value.map { it.id.value.toLong() }
    private fun List<HomeRow>.row(section: CatalogSection) = first { it.section.id == section.id }

    /** [pages] cards per page; ids are `page * 100 + n`, so pages never overlap. */
    private fun page(number: Int, last: Int, size: Int = 3) = Page((1..size).map { item(number * 100L + it) }, number, last)

    @Test fun `first page of every row loads and the row reports that more follows`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        feed.configure(listOf(popular, top), keepRows = false)
        runCurrent()
        val row = feed.rows.value.row(popular)
        assertEquals(listOf(101L, 102L, 103L), row.ids())
        assertTrue(row.tail.hasMore)
        assertFalse(row.tail.loadingMore)
        assertNull(row.tail.moreError)
        assertEquals(1, row.tail.page)
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.row(top).ids())
    }

    @Test fun `a filtered first page does not end the row and raw pages survive disabling the filter`() = runTest {
        val calls = mutableListOf<Int>()
        val feed = CatalogFeed(backgroundScope) { _, number ->
            calls += number
            Page(listOf(item(number.toLong()).copy(year = if (number == 1) 2100 else 2020)), number, 4)
        }
        feed.setVisibility(app.plasmatv.tv.ui.catalog.CatalogVisibility(hideUpcoming = true))
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        assertEquals(listOf(1, 2), calls)
        assertEquals(listOf(2L), feed.rows.value.row(popular).ids())
        feed.setVisibility(app.plasmatv.tv.ui.catalog.CatalogVisibility())
        runCurrent()
        assertEquals(listOf(1, 2), calls)
        assertEquals(listOf(1L, 2L), feed.rows.value.row(popular).ids())
    }

    @Test fun `all hidden pages are bounded despite a long catalog`() = runTest {
        val calls = mutableListOf<Int>()
        val feed = CatalogFeed(backgroundScope) { _, number ->
            calls += number
            Page(listOf(item(number.toLong()).copy(year = 2100)), number, 500)
        }
        feed.setVisibility(app.plasmatv.tv.ui.catalog.CatalogVisibility(hideUpcoming = true))
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        assertEquals(listOf(1, 2, 3), calls)
        assertTrue(feed.rows.value.row(popular).ids().isEmpty())
    }

    // --- REV-A58-3 T2: a long row keeps every loaded card, so nothing moves under the user ---

    /** 20 cards a page like TMDB; ids are `page * 1000 + n`. */
    private fun twenty(number: Int) = Page((1..20).map { item(number * 1000L + it) }, number, 500)

    @Test fun `a row read past 8000 cards keeps all of them and the card the user is at stays at its index`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> twenty(number) }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.approach(popular.id); runCurrent()
        val watched = item(300L * 1000 + 7).id.key // page 300, 6 000 cards in
        var watchedIndex = -1
        repeat(410) {
            feed.loadMore(popular.id); runCurrent()
            val keys = (feed.rows.value.row(popular).state as LoadState.Content).value.map { it.id.key }
            val at = keys.indexOf(watched)
            if (at >= 0) { if (watchedIndex >= 0) assertEquals("the card moved at page ${keys.size / 20}", watchedIndex, at); watchedIndex = at }
        }
        val row = feed.rows.value.row(popular)
        val keys = (row.state as LoadState.Content).value.map { it.id.key }
        assertEquals(411 * 20, keys.size)
        assertEquals("the first card is still the first", item(1L * 1000 + 1).id.key, keys.first())
        assertEquals(5_986, watchedIndex)
        assertEquals("every page in order, each card once", (1..411).flatMap { p -> (1..20).map { item(p * 1000L + it).id.key } }, keys)
        assertEquals(411, row.tail.page)
        assertTrue(row.tail.hasMore)
    }

    // --- REV-A58-3: over the budget of cards, rows without the focus stop paging; nothing is cut ---

    private fun sectionsTwo() = listOf(popular, top)

    @Test fun `over the budget a row without the focus asks for no more pages, the focused row goes on`() = runTest {
        val requested = mutableListOf<Pair<String, Int>>()
        val feed = CatalogFeed(backgroundScope, maxCards = 100) { id, number -> requested += id to number; twenty(number) }
        feed.configure(sectionsTwo(), keepRows = false)
        runCurrent()
        feed.approach(popular.id); runCurrent()
        repeat(5) { feed.loadMore(popular.id); runCurrent() } // 6 pages = 120 cards, the other row has 20: over 100
        requested.clear()
        feed.loadMore(top.id); runCurrent()
        assertEquals("a row without the focus is not paged over the budget", emptyList<Pair<String, Int>>(), requested)
        assertEquals(20, feed.rows.value.row(top).ids().size)
        assertTrue("the row is not made the end of the list", feed.rows.value.row(top).tail.hasMore)
        feed.loadMore(popular.id); runCurrent()
        assertEquals(listOf(popular.id to 7), requested)
        assertEquals("nothing was cut", 140, feed.rows.value.row(popular).ids().size)
    }

    @Test fun `a row that gets the focus over the budget is paged, and rows under the budget are paged without it`() = runTest {
        val requested = mutableListOf<Pair<String, Int>>()
        val feed = CatalogFeed(backgroundScope, maxCards = 100) { id, number -> requested += id to number; twenty(number) }
        feed.configure(sectionsTwo(), keepRows = false)
        runCurrent()
        feed.loadMore(top.id); runCurrent() // 40 + 20 under 100, nobody has the focus
        assertEquals(40, feed.rows.value.row(top).ids().size)
        feed.approach(popular.id); runCurrent()
        repeat(5) { feed.loadMore(popular.id); runCurrent() }
        feed.approach(top.id); runCurrent()
        requested.clear()
        feed.loadMore(top.id); runCurrent()
        assertEquals(listOf(top.id to 3), requested)
    }

    // --- REV-A58-3 T1: after the screen is left nothing of the feed starts a request ---

    @Test fun `an empty answer that is seen after the screen was left starts no further row`() = runTest {
        val requested = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        lateinit var feed: CatalogFeed
        feed = CatalogFeed(backgroundScope, initialRows = 1, ahead = 1) { id, number ->
            requested += id
            if (id == popular.id) {
                gate.await()
                // The screen goes away right behind this answer, before the row watcher has looked at it.
                backgroundScope.launch { feed.cancelPending() }
                Page(emptyList(), number, number)
            } else page(number, 1)
        }
        feed.configure(listOf(popular, top), keepRows = false)
        runCurrent()
        assertEquals(listOf(popular.id), requested)
        gate.complete(Unit)
        runCurrent()
        assertEquals("nothing is asked for after the screen is left", listOf(popular.id), requested)
        // Coming back restores the look ahead.
        feed.approach(null); runCurrent()
        assertEquals(listOf(popular.id, top.id), requested)
    }

    @Test fun `rows configured after the screen was left wait for the return`() = runTest {
        val requested = mutableListOf<String>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id; page(number, 1) }
        feed.cancelPending()
        feed.configure(listOf(popular, top), keepRows = false)
        runCurrent()
        assertEquals(emptyList<String>(), requested)
        feed.approach(null); runCurrent()
        assertEquals(listOf(popular.id, top.id), requested)
    }

    @Test fun `a reload while the screen is left refreshes the shown rows when it returns`() = runTest {
        val requested = mutableListOf<String>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id; page(number, 1) }
        feed.configure(listOf(popular, top), keepRows = false)
        runCurrent()
        requested.clear()
        feed.cancelPending()
        feed.configure(listOf(popular, top), keepRows = true)
        runCurrent()
        assertEquals(emptyList<String>(), requested)
        feed.approach(null); runCurrent()
        assertEquals(setOf(popular.id, top.id), requested.toSet())
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.row(popular).ids())
    }

    @Test fun `next page is appended after the loaded cards and the order is kept`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id)
        runCurrent()
        val row = feed.rows.value.row(popular)
        assertEquals(listOf(101L, 102L, 103L, 201L, 202L, 203L), row.ids())
        assertEquals(2, row.tail.page)
    }

    @Test fun `a repeated card from the next page is shown once`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number ->
            if (number == 1) Page(listOf(item(1), item(2)), 1, 2) else Page(listOf(item(2), item(3)), 2, 2)
        }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id)
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L), feed.rows.value.row(popular).ids())
    }

    @Test fun `one request per row is in flight however often the end is reached`() = runTest {
        val requested = mutableListOf<Int>()
        val gate = CompletableDeferred<Unit>()
        val feed = CatalogFeed(backgroundScope) { _, number ->
            requested += number
            if (number == 2) gate.await()
            page(number, 3)
        }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id); feed.loadMore(popular.id); feed.loadMore(popular.id)
        runCurrent()
        assertEquals(listOf(1, 2), requested)
        assertTrue(feed.rows.value.row(popular).tail.loadingMore)
        gate.complete(Unit)
        runCurrent()
        assertFalse(feed.rows.value.row(popular).tail.loadingMore)
        assertEquals(listOf(1, 2), requested)
    }

    @Test fun `rows page independently of each other`() = runTest {
        val requested = mutableListOf<Pair<String, Int>>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id to number; page(number, 3) }
        feed.configure(listOf(popular, top), keepRows = false)
        runCurrent()
        feed.loadMore(top.id)
        runCurrent()
        assertEquals(1, feed.rows.value.row(popular).tail.page)
        assertEquals(2, feed.rows.value.row(top).tail.page)
        assertEquals(listOf("popular" to 1, "top" to 1, "top" to 2), requested)
    }

    @Test fun `no request after the last page and none for a row that has not started`() = runTest {
        val requested = mutableListOf<Int>()
        val feed = CatalogFeed(backgroundScope) { _, number -> requested += number; page(number, 2) }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id); runCurrent()
        assertFalse(feed.rows.value.row(popular).tail.hasMore)
        feed.loadMore(popular.id); runCurrent()
        feed.loadMore("unknown"); runCurrent()
        assertEquals(listOf(1, 2), requested)
    }

    @Test fun `an empty next page ends the row without error`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> if (number == 1) page(1, 5) else Page(emptyList(), number, 5) }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id); runCurrent()
        val row = feed.rows.value.row(popular)
        assertFalse(row.tail.hasMore)
        assertNull(row.tail.moreError)
        assertEquals(3, row.ids().size)
    }

    @Test fun `failed next page keeps the loaded cards and a retry appends it`() = runTest {
        var offline = true
        val feed = CatalogFeed(backgroundScope) { _, number ->
            if (number == 2 && offline) throw CatalogException(CatalogError.Unreachable)
            page(number, 3)
        }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id); runCurrent()
        var row = feed.rows.value.row(popular)
        assertEquals(listOf(101L, 102L, 103L), row.ids())
        assertNotNull(row.tail.moreError)
        assertFalse(row.tail.loadingMore)
        assertTrue(row.state is LoadState.Content)
        offline = false
        feed.retryMore(popular.id)
        runCurrent()
        row = feed.rows.value.row(popular)
        assertNull(row.tail.moreError)
        assertEquals(listOf(101L, 102L, 103L, 201L, 202L, 203L), row.ids())
    }

    @Test fun `a retry is visible while its request runs`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        val feed = CatalogFeed(backgroundScope) { _, number ->
            if (number == 2) { if (fail) throw CatalogException(CatalogError.Timeout); gate.await() }
            page(number, 3)
        }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        feed.loadMore(popular.id); runCurrent()
        assertFalse(feed.rows.value.row(popular).tail.retrying)
        fail = false
        feed.retryMore(popular.id); runCurrent()
        assertTrue(feed.rows.value.row(popular).tail.retrying)
        gate.complete(Unit); runCurrent()
        assertFalse(feed.rows.value.row(popular).tail.retrying)
        assertEquals(6, feed.rows.value.row(popular).ids().size)
    }

    @Test fun `reload keeps the cards on screen until the first page arrives`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var reload = false
        val feed = CatalogFeed(backgroundScope) { _, number ->
            if (reload) gate.await()
            page(number, 3)
        }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        reload = true
        feed.configure(listOf(popular), keepRows = true)
        runCurrent()
        assertEquals(3, feed.rows.value.row(popular).ids().size)
        assertFalse(feed.rows.value.row(popular).tail.loadingMore)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.row(popular).ids())
    }

    @Test fun `a first page that failed is a failed row with no tail`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, _ -> throw CatalogException(CatalogError.Unreachable) }
        feed.configure(listOf(popular), keepRows = false)
        runCurrent()
        val row = feed.rows.value.row(popular)
        assertTrue(row.state is LoadState.Failed)
        assertFalse(row.tail.hasMore)
    }

    @Test fun `the end of a row is near when the last visible card is within six of the last`() {
        assertFalse(nearRowEnd(lastVisible = 5, total = 20))
        assertTrue(nearRowEnd(lastVisible = 14, total = 20))
        assertTrue(nearRowEnd(lastVisible = 19, total = 20))
        assertTrue("a short row needs the next page at once", nearRowEnd(lastVisible = 3, total = 5))
        assertFalse("nothing is composed yet and the row is long", nearRowEnd(lastVisible = -1, total = 20))
    }

    // --- REV-A58-4 R1: a reload that arrives after the screen was left is not lost for a far row ---

    @Test fun `a reload seen after the screen was left refreshes the focused far row before it pages on`() = runTest {
        val requested = mutableListOf<Triple<String, String, Int>>()
        fun source(name: String) = FeedSource(null) { id, number -> requested += Triple(name, id, number); page(number, 5) }
        val feed = CatalogFeed(backgroundScope) { _, _ -> error("no default") }
        feed.configure(sections(8), keepRows = false, source = source("original"))
        runCurrent()
        feed.approach("row4"); runCurrent()
        feed.approach("row5"); runCurrent()
        feed.cancelPending()
        feed.configure(sections(8), keepRows = true, source = source("reloaded"))
        runCurrent()
        requested.clear()
        feed.approach("row5"); runCurrent()
        feed.loadMore("row5"); runCurrent()
        feed.approach("row5"); runCurrent()
        assertTrue("the far row is refreshed by the new source first: $requested", Triple("reloaded", "row5", 1) in requested)
        assertTrue("no page of the old source: $requested", requested.none { it.first == "original" })
    }

    // --- REV-A58-4 R2: a row that gets the focus over the budget starts the stopped paging again ---

    @Test fun `the paging wait of a row starts again when the focus comes in, with the same cards and page`() = runTest {
        val away = RowPagingKey("top", 20, 1, focusHere = false)
        assertNotEquals("focus is part of the key", away, away.copy(focusHere = true))
        assertEquals(away, RowPagingKey("top", 20, 1, focusHere = false))
        // The model refuses the stopped row and goes on once the focus is in it: one request, the next page.
        val requested = mutableListOf<Pair<String, Int>>()
        val feed = CatalogFeed(backgroundScope, maxCards = 100) { id, number -> requested += id to number; twenty(number) }
        feed.configure(sectionsTwo(), keepRows = false)
        runCurrent()
        feed.approach(popular.id); runCurrent()
        repeat(5) { feed.loadMore(popular.id); runCurrent() }
        requested.clear()
        feed.loadMore(top.id); runCurrent() // the wait ended at the edge while the row had no focus
        assertEquals(emptyList<Pair<String, Int>>(), requested)
        feed.approach(top.id); feed.loadMore(top.id); runCurrent() // what the restarted wait does
        assertEquals(listOf(top.id to 2), requested)
    }

    // --- lazy rows (A58 step 2) ---

    private fun sections(n: Int) = (1..n).map { CatalogSection("row$it", "Row $it", MediaType.MOVIE) }
    private fun List<HomeRow>.loaded() = filter { it.state is LoadState.Content }.map { it.section.id }

    @Test fun `only the first four rows load at once, the rest wait as skeletons`() = runTest {
        val requested = mutableListOf<String>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id; page(number, 3) }
        feed.configure(sections(8), keepRows = false)
        runCurrent()
        assertEquals(listOf("row1", "row2", "row3", "row4"), requested)
        assertEquals(8, feed.rows.value.size)
        assertEquals(listOf("row1", "row2", "row3", "row4"), feed.rows.value.loaded())
        assertTrue(feed.rows.value.drop(4).all { it.state == LoadState.Loading })
    }

    @Test fun `focus entering a row starts the two rows after it, in order`() = runTest {
        val requested = mutableListOf<String>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id; page(number, 3) }
        feed.configure(sections(10), keepRows = false)
        runCurrent()
        feed.approach("row3")
        runCurrent()
        assertEquals(listOf("row1", "row2", "row3", "row4", "row5"), requested)
        feed.approach("row4")
        runCurrent()
        assertEquals(listOf("row1", "row2", "row3", "row4", "row5", "row6"), requested)
        feed.approach("row4"); feed.approach("row2")
        runCurrent()
        assertEquals("a row is asked once", 6, requested.size)
    }

    @Test fun `a row of the home screen that is not in the feed does not start anything extra`() = runTest {
        val requested = mutableListOf<String>()
        val feed = CatalogFeed(backgroundScope) { id, number -> requested += id; page(number, 3) }
        feed.configure(sections(8), keepRows = false)
        runCurrent()
        feed.approach(null); feed.approach("continue"); feed.approach("for_you")
        runCurrent()
        assertEquals(4, requested.size)
    }

    @Test fun `no more than three list requests run at once`() = runTest {
        var running = 0; var peak = 0
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val feed = CatalogFeed(backgroundScope) { _, number ->
            running++; peak = maxOf(peak, running)
            try { CompletableDeferred<Unit>().also { gates += it }.await() } finally { running-- }
            page(number, 3)
        }
        feed.configure(sections(8), keepRows = false)
        runCurrent()
        assertEquals(3, running)
        gates.first().complete(Unit); runCurrent()
        assertEquals("the fourth row takes the free place", 4, gates.size)
        assertEquals(3, peak)
    }

    @Test fun `leaving the screen cancels running requests and coming back asks for them again`() = runTest {
        val requested = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        var hold = true
        val feed = CatalogFeed(backgroundScope) { id, number ->
            requested += id
            if (hold) gate.await()
            page(number, 3)
        }
        feed.configure(sections(2), keepRows = false)
        runCurrent()
        feed.cancelPending()
        gate.complete(Unit); runCurrent()
        assertTrue("a cancelled request never lands", feed.rows.value.all { it.state == LoadState.Loading })
        hold = false
        feed.approach(null); runCurrent()
        assertEquals(listOf("row1", "row2", "row1", "row2"), requested)
        assertEquals(listOf("row1", "row2"), feed.rows.value.loaded())
    }

    @Test fun `cancelling a next page leaves the loaded cards and the page can be asked again`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val feed = CatalogFeed(backgroundScope) { _, number -> if (number == 2) gate.await(); page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        feed.cancelPending(); runCurrent()
        var row = feed.rows.value.first()
        assertEquals(3, row.ids().size)
        assertFalse(row.tail.loadingMore)
        assertTrue(row.tail.hasMore)
        gate.complete(Unit)
        feed.loadMore("row1"); runCurrent()
        assertEquals(6, feed.rows.value.first().ids().size)
    }

    @Test fun `a page with nothing new ends the row instead of being asked again and again`() = runTest {
        val requested = mutableListOf<Int>()
        // The provider ignores `page` (trending is not documented to take it): every page is the same twenty cards.
        val feed = CatalogFeed(backgroundScope) { _, number -> requested += number; Page(listOf(item(1), item(2), item(3)), number, 500) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        assertFalse(feed.rows.value.first().tail.hasMore)
        feed.loadMore("row1"); runCurrent()
        assertEquals(listOf(1, 2), requested)
        assertEquals(3, feed.rows.value.first().ids().size)
    }

    @Test fun `feed rows are marked to disappear when empty`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, _ -> Page(emptyList(), 1, 1) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        assertTrue(feed.rows.value.single().hideWhenEmpty)
    }

    // --- first pages kept on the device (A58 step 3) ---

    private class FakeCache(val stored: MutableMap<String, StoredPage> = mutableMapOf(), var failRead: Boolean = false) : FirstPageCache {
        val written = mutableListOf<Pair<String, Page<MediaSummary>>>()
        override suspend fun read(sectionId: String): StoredPage? { if (failRead) throw java.io.IOException("db"); return stored[sectionId] }
        override suspend fun write(sectionId: String, page: Page<MediaSummary>) { written += sectionId to page }
    }
    private val HOUR = 60L * 60 * 1000
    private val DAY = 24 * HOUR
    private val now = 100 * DAY
    private fun stored(age: Long, vararg ids: Long, totalPages: Int = 5) = StoredPage(ids.map(::item), totalPages, now - age)
    private fun feedWith(scope: kotlinx.coroutines.CoroutineScope, cache: FirstPageCache, load: suspend (String, Int) -> Page<MediaSummary>) =
        CatalogFeed(scope, cache = cache, nowMs = { now }, load = load)

    @Test fun `a stored page shows at once while the network refreshes it`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val requested = mutableListOf<Int>()
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(2 * HOUR, 7, 8)))) { _, number -> requested += number; gate.await(); page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        assertEquals("cards before any answer", listOf(7L, 8L), feed.rows.value.single().ids())
        assertEquals(listOf(1), requested)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.single().ids())
        assertTrue(feed.rows.value.single().tail.hasMore)
    }

    /** A58-EMU (tv34, no network at start): a row shown from a fresh stored page, its next page fails, the tile retries it once the network is back. */
    @Test fun `a row started offline from a stored page is retried by its tile once the network is back`() = runTest {
        var offline = true
        val requested = mutableListOf<Int>()
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(10 * 60 * 1000L, 7, 8)))) { _, number ->
            requested += number
            if (offline) throw CatalogException(CatalogError.Unreachable)
            page(number, 3)
        }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.approach("row1"); feed.loadMore("row1"); runCurrent()
        var row = feed.rows.value.single()
        assertEquals("the stored cards stay", listOf(7L, 8L), row.ids())
        offline = false
        val before = requested.size
        feed.retryMore("row1"); runCurrent()
        row = feed.rows.value.single()
        assertTrue("the retry asks the network ($requested)", requested.size > before)
        assertNull(row.tail.moreError)
        assertTrue("cards of a fetched page are added ($requested): ${row.ids()}", row.ids().size > 2)
    }

    @Test fun `a page stored less than an hour ago needs no request, the next one is asked from the network`() = runTest {
        val requested = mutableListOf<Int>()
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(10 * 60 * 1000L, 7, 8)))) { _, number -> requested += number; page(number, 5) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        assertEquals(listOf(7L, 8L), feed.rows.value.single().ids())
        assertTrue(requested.isEmpty())
        assertTrue(feed.rows.value.single().tail.hasMore)
        feed.loadMore("row1"); runCurrent()
        assertEquals(listOf(2), requested)
        assertEquals(listOf(7L, 8L, 201L, 202L, 203L), feed.rows.value.single().ids())
    }

    @Test fun `a page stored over a week ago is not shown`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(8 * DAY, 7)))) { _, number -> gate.await(); page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        assertEquals(LoadState.Loading, feed.rows.value.single().state)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.single().ids())
    }

    @Test fun `a failed refresh keeps the stored cards and says they are old`() = runTest {
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(2 * HOUR, 7, 8)))) { _, _ -> throw CatalogException(CatalogError.Unreachable) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        val row = feed.rows.value.single()
        assertEquals(listOf(7L, 8L), row.ids())
        assertNotNull(row.refreshError)
    }

    @Test fun `a store that cannot be read is the same as no store`() = runTest {
        val feed = feedWith(backgroundScope, FakeCache(failRead = true)) { _, number -> page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.single().ids())
    }

    @Test fun `the first page from the network is stored, later pages and stale pages are not`() = runTest {
        val cache = FakeCache()
        val feed = feedWith(backgroundScope, cache) { _, number -> page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        assertEquals(listOf("row1"), cache.written.map { it.first })
        assertEquals(1, cache.written.single().second.page)
        val stale = FakeCache()
        val offlineFeed = feedWith(backgroundScope, stale) { _, number -> page(number, 3).copy(refreshError = CatalogError.Timeout) }
        offlineFeed.configure(sections(1), keepRows = false)
        runCurrent()
        assertTrue(stale.written.isEmpty())
    }

    @Test fun `a refresh that changes the row waits while the row has the focus and lands when focus leaves`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(2 * HOUR, 7, 8), "row2" to stored(2 * HOUR, 17)))) { id, number ->
            gate.await(); if (id == "row1") page(number, 3) else Page(listOf(item(17)), 1, 5)
        }
        feed.configure(sections(2), keepRows = false)
        runCurrent()
        feed.approach("row1")
        gate.complete(Unit); runCurrent()
        assertEquals("focused row keeps what the user looks at", listOf(7L, 8L), feed.rows.value.first().ids())
        assertEquals("the other row takes the new answer", listOf(17L), feed.rows.value[1].ids())
        feed.approach("row2"); runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.first().ids())
        assertTrue(feed.rows.value.first().tail.hasMore)
    }

    // --- REV-A58 F1: stored pages do not wait for the genre list ---

    private fun genreRows() = listOf(
        CatalogSection("a", "A", MediaType.MOVIE), CatalogSection("b", "B", MediaType.MOVIE), CatalogSection("c", "C", MediaType.MOVIE),
        CatalogSection("d", "D", MediaType.MOVIE), CatalogSection("e", "E", MediaType.MOVIE),
        CatalogSection("g1", "Боевики", MediaType.MOVIE, genreId = "28"), CatalogSection("g2", "Комедии", MediaType.MOVIE, genreId = "35"))
    private val genreNames = listOf(Genre("28", "Боевик"), Genre("35", "Комедия"))

    @Test fun `stored pages are shown before the genre list answers`() = runTest {
        val genres = CompletableDeferred<List<Genre>>()
        val cache = FakeCache(mutableMapOf("a" to stored(10 * 60 * 1000L, 7, 8)))
        val feed = feedWith(backgroundScope, cache) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genres.await() }, kotlinx.coroutines.flow.flowOf(mapOf("Комедия" to 1.0))))
        runCurrent()
        assertEquals("cards of the device before the genres", listOf(7L, 8L), feed.rows.value.row(genreRows()[0]).ids())
        assertEquals(listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
    }

    @Test fun `genre rows follow the taste when the genres arrive and nobody asked for them yet`() = runTest {
        val genres = CompletableDeferred<List<Genre>>()
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genres.await() }, kotlinx.coroutines.flow.flowOf(mapOf("Комедия" to 1.0))))
        runCurrent()
        genres.complete(genreNames); runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g2", "g1"), feed.rows.value.map { it.section.id })
    }

    @Test fun `genres that answer after a genre row started do not move it`() = runTest {
        val genres = CompletableDeferred<List<Genre>>()
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genres.await() }, kotlinx.coroutines.flow.flowOf(mapOf("Комедия" to 1.0))))
        runCurrent()
        feed.approach("e"); runCurrent()
        assertTrue(feed.rows.value.row(genreRows()[5]).state is LoadState.Content)
        genres.complete(genreNames); runCurrent()
        assertEquals("the row that shows cards keeps its place", listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
    }

    @Test fun `a genre list that cannot be loaded leaves the default order`() = runTest {
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ throw CatalogException(CatalogError.Unreachable) }, kotlinx.coroutines.flow.flowOf(mapOf("Комедия" to 1.0))))
        runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
    }

    // --- REV-A58 F2: one configuration for the request, the read and the write ---

    private fun itemsOf(language: String, number: Int) = Page((1..2).map { item(number * 100L + it + if (language == "en") 50 else 0) }, number, 3)

    @Test fun `an answer of the old language never lands under the new one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ru = FakeCache(); val en = FakeCache()
        // A request that does not stop when its job is cancelled (a socket read): it still returns after the switch.
        val russian = FeedSource(ru) { _, number -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }; itemsOf("ru", number) }
        val english = FeedSource(en) { _, number -> itemsOf("en", number) }
        val feed = CatalogFeed(backgroundScope, nowMs = { now }) { _, _ -> error("every configure names its source") }
        feed.configure(sections(1), keepRows = false, source = russian)
        runCurrent()
        feed.configure(sections(1), keepRows = false, source = english)
        runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals("the new language shows its own cards", listOf(151L, 152L), feed.rows.value.single().ids())
        assertTrue("nothing of the old language is stored, under any key", ru.written.isEmpty())
        assertEquals(listOf("row1"), en.written.map { it.first })
        assertEquals(listOf(151L, 152L), en.written.single().second.items.map { it.id.value.toLong() })
    }

    @Test fun `a reload with a new source asks the new source for the rows that were asked for`() = runTest {
        val asked = mutableListOf<String>()
        val first = FeedSource(null) { _, number -> asked += "first"; itemsOf("ru", number) }
        val second = FeedSource(null) { _, number -> asked += "second"; itemsOf("en", number) }
        val feed = CatalogFeed(backgroundScope) { _, _ -> error("every configure names its source") }
        feed.configure(sections(2), keepRows = false, source = first)
        runCurrent()
        feed.configure(sections(2), keepRows = true, source = second)
        runCurrent()
        assertEquals(listOf("first", "first", "second", "second"), asked)
        assertEquals(listOf(151L, 152L), feed.rows.value.first().ids())
        feed.loadMore("row1"); runCurrent()
        assertEquals("the next page comes from the new source too", "second", asked.last())
    }

    // --- REV-A58 F3: leaving the screen stops the read of the device too ---

    @Test fun `leaving the screen during the read of the device starts no request`() = runTest {
        val read = CompletableDeferred<StoredPage?>()
        val requested = mutableListOf<String>()
        val cache = object : FirstPageCache {
            override suspend fun read(sectionId: String) = read.await()
            override suspend fun write(sectionId: String, page: Page<MediaSummary>) {}
        }
        val feed = CatalogFeed(backgroundScope, cache = cache, nowMs = { now }) { id, number -> requested += id; page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.cancelPending()
        read.complete(null); runCurrent()
        assertTrue("nothing asked after the screen was left: $requested", requested.isEmpty())
        feed.approach(null); runCurrent()
        assertEquals("coming back asks again", listOf("row1"), requested)
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.single().ids())
    }

    @Test fun `leaving the screen during the refresh of a stored page lets the refresh run again on return`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var hold = true
        val feed = feedWith(backgroundScope, FakeCache(mutableMapOf("row1" to stored(2 * HOUR, 7, 8)))) { _, number -> if (hold) gate.await(); page(number, 3) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.cancelPending(); runCurrent()
        assertEquals("the stored cards stay", listOf(7L, 8L), feed.rows.value.single().ids())
        hold = false
        feed.approach(null); runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.single().ids())
    }

    // --- REV-A58 F4: rows that came back empty do not stop the rows below ---

    private fun feedWithEmpty(scope: kotlinx.coroutines.CoroutineScope, empty: Set<String>, requested: MutableList<String>) =
        CatalogFeed(scope) { id, number -> requested += id; if (id in empty) Page(emptyList(), 1, 1) else page(number, 3) }

    @Test fun `two empty rows below the focus do not stop the next rows from loading`() = runTest {
        val requested = mutableListOf<String>()
        val feed = feedWithEmpty(backgroundScope, setOf("row6", "row7"), requested)
        feed.configure(sections(10), keepRows = false)
        runCurrent()
        feed.approach("row4"); runCurrent()
        feed.approach("row5"); runCurrent()
        assertEquals(listOf("row1", "row2", "row3", "row4", "row5", "row6", "row7", "row8", "row9"), requested)
        assertTrue("row 10 is still two rows away", "row10" !in requested)
        assertFalse(feed.rows.value.row(sections(10)[7]).waiting)
        assertFalse(feed.rows.value.row(sections(10)[8]).waiting)
    }

    @Test fun `an empty row does not count among the rows asked for ahead of the focus`() = runTest {
        val requested = mutableListOf<String>()
        val feed = feedWithEmpty(backgroundScope, setOf("row6"), requested)
        feed.configure(sections(10), keepRows = false)
        runCurrent()
        feed.approach("row4"); runCurrent()
        feed.approach("row5"); runCurrent()
        assertEquals(listOf("row1", "row2", "row3", "row4", "row5", "row6", "row7", "row8"), requested)
    }

    @Test fun `a long run of empty rows is crossed without more than three requests at once`() = runTest {
        var running = 0; var peak = 0
        val feed = CatalogFeed(backgroundScope) { id, number ->
            running++; peak = maxOf(peak, running)
            try { kotlinx.coroutines.yield(); if (id in setOf("row6", "row7", "row8", "row9")) Page(emptyList(), 1, 1) else page(number, 3) } finally { running-- }
        }
        feed.configure(sections(14), keepRows = false)
        runCurrent()
        feed.approach("row4"); runCurrent()
        feed.approach("row5"); runCurrent()
        assertTrue(feed.rows.value.row(sections(14)[9]).ids().isNotEmpty())
        assertTrue(feed.rows.value.row(sections(14)[10]).ids().isNotEmpty())
        assertTrue("row 12 is out of reach", feed.rows.value.row(sections(14)[11]).waiting)
        assertTrue("peak $peak", peak <= 3)
    }

    // --- REV-A58 F5: the taste of the profile is the one that is there when the order is fixed ---

    @Test fun `a taste that is restored after the genres still orders the rows that were not asked for`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genreNames }, taste))
        runCurrent()
        assertEquals("no taste yet: the default order", listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
        taste.value = mapOf("Комедия" to 1.0); runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g2", "g1"), feed.rows.value.map { it.section.id })
    }

    @Test fun `a taste that arrives when a genre row is on screen does not move it`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genreNames }, taste))
        runCurrent()
        feed.approach("e"); runCurrent()
        taste.value = mapOf("Комедия" to 1.0); runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
    }

    // --- REV-A58 F6: an expired tail page is retried in its row ---

    @Test fun `an expired next page is retried by the tile of its row, not by the banner of the screen`() = runTest {
        val requested = mutableListOf<Int>()
        var offline = true
        val feed = CatalogFeed(backgroundScope) { _, number ->
            requested += number
            if (number == 2 && offline) page(2, 3).copy(refreshError = CatalogError.Timeout) else page(number, 3)
        }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        var row = feed.rows.value.single()
        assertEquals("the expired cards stay", 6, row.ids().size)
        assertNull("no banner for a tail page", row.refreshError)
        assertNotNull("the tile asks to retry this page", row.tail.moreError)
        assertEquals("the retry replaces the expired cards, starting at the first of them", 3, row.tail.staleFrom)
        assertEquals("nothing asks for the page again by itself", listOf(1, 2), requested)
        offline = false
        feed.retryMore("row1"); runCurrent()
        row = feed.rows.value.single()
        assertNull(row.tail.moreError)
        assertNull(row.tail.staleFrom)
        assertEquals(2, row.tail.page)
        assertEquals(listOf(101L, 102L, 103L, 201L, 202L, 203L), row.ids())
        assertEquals(listOf(1, 2, 2), requested)
    }

    @Test fun `an expired first page still shows the banner of the screen`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3).copy(refreshError = CatalogError.Unreachable) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        val row = feed.rows.value.single()
        assertNotNull(row.refreshError)
        assertNull(row.tail.moreError)
    }

    @Test fun `a retry of an expired next page that fails hard drops the expired cards`() = runTest {
        var mode = 0
        val feed = CatalogFeed(backgroundScope) { _, number ->
            when {
                number == 2 && mode == 0 -> page(2, 3).copy(refreshError = CatalogError.Timeout)
                number == 2 -> throw CatalogException(CatalogError.Unreachable)
                else -> page(number, 3)
            }
        }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        mode = 1
        feed.retryMore("row1"); runCurrent()
        val row = feed.rows.value.single()
        assertEquals(listOf(101L, 102L, 103L), row.ids())
        assertNotNull(row.tail.moreError)
        assertNull(row.tail.staleFrom)
    }

    // --- REV-A58-2 N1: clearing the rows needs no source (a build without a TMDB key has none) ---

    @Test fun `an empty list of rows is configured without a source`() = runTest {
        val feed = CatalogFeed(backgroundScope)
        feed.configure(emptyList(), keepRows = false)
        runCurrent()
        assertTrue(feed.rows.value.isEmpty())
    }

    @Test fun `rows that were shown are cleared by an empty configuration even with no source`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        feed.configure(sections(2), keepRows = false)
        runCurrent()
        val bare = CatalogFeed(backgroundScope)
        bare.configure(emptyList(), keepRows = true)
        assertTrue(bare.rows.value.isEmpty())
        feed.configure(emptyList(), keepRows = false, source = null)
        assertTrue(feed.rows.value.isEmpty())
    }

    @Test fun `rows to load with no source are still a programming error`() = runTest {
        val feed = CatalogFeed(backgroundScope)
        try { feed.configure(sections(1), keepRows = false); fail("no source, rows to load") } catch (_: IllegalStateException) { }
    }

    // --- REV-A58-2 N2: the feed is a reader the shared cache may stop; other readers of the same key are not ---

    private class GatedCatalog : app.plasmatv.core.model.media.CatalogProvider {
        override val capabilities = emptySet<app.plasmatv.core.model.media.CatalogCapability>()
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        var interrupted = 0
        var genreCalls = 0
        var genreInterrupted = 0
        override suspend fun details(id: MediaId): MediaDetails = error("not used")
        override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
            calls++
            try { gate.await() } catch (e: kotlinx.coroutines.CancellationException) { interrupted++; throw e }
            return Page(listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, 1), "T", null, null, null, emptyList(), null, Artwork(null, null))), page, 1)
        }
        override suspend fun genres(type: MediaType): List<Genre> {
            genreCalls++
            try { gate.await() } catch (e: kotlinx.coroutines.CancellationException) { genreInterrupted++; throw e }
            return listOf(Genre("28", "Боевик"))
        }
        override suspend fun search(query: String, page: Int): Page<MediaSummary> = error("not used")
        override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> = error("not used")
        override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
    }

    private fun kotlinx.coroutines.test.TestScope.sharedCache(catalog: GatedCatalog) = app.plasmatv.core.catalog.CachingCatalogProvider(catalog,
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler) + kotlinx.coroutines.SupervisorJob()))

    @Test fun `leaving the screen stops the list request when the feed is its only reader`() = runTest {
        val catalog = GatedCatalog()
        val shared = sharedCache(catalog)
        val feed = CatalogFeed(backgroundScope) { id, number -> shared.section(id, number) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.cancelPending(); runCurrent()
        assertEquals("the network call stopped", 1, catalog.interrupted)
    }

    @Test fun `leaving the screen keeps a list request that a background reader also asked for`() = runTest {
        val catalog = GatedCatalog()
        val shared = sharedCache(catalog)
        val feed = CatalogFeed(backgroundScope) { id, number -> shared.section(id, number) }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        val background = backgroundScope.launch { kotlinx.coroutines.withTimeoutOrNull(1_000) { shared.section("row1", 1) } }
        runCurrent()
        feed.cancelPending(); runCurrent()
        background.join()
        assertEquals(0, catalog.interrupted)
        catalog.gate.complete(Unit); runCurrent()
        assertEquals(1, shared.section("row1", 1).page)
        assertEquals(1, catalog.calls)
    }

    // --- REV-A58-2 N3: leaving the screen releases the genre request of the home screen too ---

    @Test fun `leaving the screen stops the genre request and coming back asks for it again`() = runTest {
        val catalog = GatedCatalog()
        val shared = sharedCache(catalog)
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        val ordering = GenreOrdering({ shared.genres(MediaType.MOVIE) }, kotlinx.coroutines.flow.flowOf(mapOf("Боевик" to 1.0)))
        feed.configure(genreRows(), keepRows = false, ordering = ordering)
        runCurrent()
        assertEquals(1, catalog.genreCalls)
        feed.cancelPending(); runCurrent()
        assertEquals("the genre request stopped with the screen", 1, catalog.genreInterrupted)
        feed.approach(null); runCurrent()
        assertEquals("coming back asks again", 2, catalog.genreCalls)
        catalog.gate.complete(Unit); runCurrent()
        assertEquals("the order is restored", listOf("a", "b", "c", "d", "e", "g1", "g2"), feed.rows.value.map { it.section.id })
    }

    @Test fun `a genre request that another reader also asked for survives the screen`() = runTest {
        val catalog = GatedCatalog()
        val shared = sharedCache(catalog)
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ shared.genres(MediaType.MOVIE) }, kotlinx.coroutines.flow.flowOf(emptyMap())))
        runCurrent()
        val other = backgroundScope.launch { kotlinx.coroutines.withTimeoutOrNull(1_000) { shared.genres(MediaType.MOVIE) } }
        runCurrent()
        feed.cancelPending(); runCurrent()
        other.join()
        assertEquals(0, catalog.genreInterrupted)
    }

    @Test fun `a screen left after the genres answered asks for nothing on return`() = runTest {
        val genreCalls = intArrayOf(0)
        val feed = CatalogFeed(backgroundScope) { _, number -> page(number, 3) }
        feed.configure(genreRows(), keepRows = false, ordering = GenreOrdering({ genreCalls[0]++; genreNames }, kotlinx.coroutines.flow.flowOf(mapOf("Комедия" to 1.0))))
        runCurrent()
        feed.cancelPending(); feed.approach(null); runCurrent()
        assertEquals(1, genreCalls[0])
    }

    // --- REV-A58-2 N4: empty rows at the top leave no card to focus; the rows below must still load ---

    @Test fun `four empty rows at the top do not leave the rows below on skeletons`() = runTest {
        val requested = mutableListOf<String>()
        val feed = feedWithEmpty(backgroundScope, setOf("row1", "row2", "row3", "row4"), requested)
        feed.configure(sections(10), keepRows = false)
        runCurrent()
        assertEquals("the first four non-empty rows below the empty ones are asked for", listOf("row1", "row2", "row3", "row4", "row5", "row6", "row7", "row8"), requested)
        assertTrue(feed.rows.value.row(sections(10)[4]).ids().isNotEmpty())
        assertTrue("row 9 waits for the focus", feed.rows.value.row(sections(10)[8]).waiting)
    }

    @Test fun `empty rows at the top are crossed with at most three requests at once`() = runTest {
        var running = 0; var peak = 0
        val empty = setOf("row1", "row2", "row3", "row4", "row5", "row6")
        val feed = CatalogFeed(backgroundScope) { id, number ->
            running++; peak = maxOf(peak, running)
            try { kotlinx.coroutines.yield(); if (id in empty) Page(emptyList(), 1, 1) else page(number, 3) } finally { running-- }
        }
        feed.configure(sections(14), keepRows = false)
        runCurrent()
        assertTrue(feed.rows.value.row(sections(14)[6]).ids().isNotEmpty())
        assertTrue("peak $peak", peak <= 3)
    }

    @Test fun `a feed with only empty rows asks every row once and stops`() = runTest {
        val requested = mutableListOf<String>()
        val feed = feedWithEmpty(backgroundScope, (1..6).map { "row$it" }.toSet(), requested)
        feed.configure(sections(6), keepRows = false)
        runCurrent()
        assertEquals((1..6).map { "row$it" }, requested)
        assertTrue(feed.rows.value.none { it.waiting })
        feed.approach(null); runCurrent()
        assertEquals("nothing is asked again", 6, requested.size)
    }

    // --- REV-A58-2 N6: an expired page with nothing new is not the end of the row ---

    @Test fun `an expired next page whose cards are all shown already keeps its retry`() = runTest {
        var fresh = false
        val requested = mutableListOf<Int>()
        val feed = CatalogFeed(backgroundScope) { _, number ->
            requested += number
            when {
                number == 1 -> Page(listOf(item(1), item(2), item(3)), 1, 4)
                !fresh -> Page(listOf(item(2), item(3)), 2, 4, refreshError = CatalogError.Timeout)
                else -> Page(listOf(item(4), item(5)), 2, 4)
            }
        }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        var row = feed.rows.value.single()
        assertEquals(listOf(1L, 2L, 3L), row.ids())
        assertTrue("not the end", row.tail.hasMore)
        assertNotNull("the tile asks to retry the page", row.tail.moreError)
        assertNull("no banner of the screen", row.refreshError)
        fresh = true
        feed.retryMore("row1"); runCurrent()
        row = feed.rows.value.single()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), row.ids())
        assertNull(row.tail.moreError)
        assertEquals(2, row.tail.page)
    }

    @Test fun `a fresh page with nothing new still ends the row`() = runTest {
        val feed = CatalogFeed(backgroundScope) { _, number ->
            if (number == 1) Page(listOf(item(1), item(2)), 1, 4) else Page(listOf(item(1), item(2)), number, 4)
        }
        feed.configure(sections(1), keepRows = false)
        runCurrent()
        feed.loadMore("row1"); runCurrent()
        val row = feed.rows.value.single()
        assertFalse(row.tail.hasMore)
        assertNull(row.tail.moreError)
    }

    // --- REV-A58-2 N5: a taste that comes late reorders the genre rows that were not asked for and are below the focus ---

    private fun lateGenreRows() = genreRows() + listOf(
        CatalogSection("g3", "Ужасы", MediaType.MOVIE, genreId = "27"), CatalogSection("g4", "Триллеры", MediaType.MOVIE, genreId = "53"))
    private val lateGenres = genreNames + listOf(Genre("27", "Ужас"), Genre("53", "Триллер"))
    private fun CatalogFeed.ids() = rows.value.map { it.section.id }

    @Test fun `a late taste reorders the genre rows that were not started while the ones that were started stay`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(lateGenreRows(), keepRows = false, ordering = GenreOrdering({ lateGenres }, taste))
        runCurrent()
        // The focus is at «e»: the two rows after it (g1, g2) are asked for before the taste is known.
        feed.approach("e"); runCurrent()
        assertTrue(feed.rows.value.row(lateGenreRows()[5]).state is LoadState.Content)
        taste.value = mapOf("Триллер" to 1.0); runCurrent()
        assertEquals("started rows keep their places, the rest follow the taste", listOf("a", "b", "c", "d", "e", "g1", "g2", "g4", "g3"), feed.ids())
    }

    @Test fun `a late taste moves the rows below the focus when no genre row was started`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(lateGenreRows(), keepRows = false, ordering = GenreOrdering({ lateGenres }, taste))
        runCurrent()
        feed.approach("c"); runCurrent()
        taste.value = mapOf("Триллер" to 1.0); runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g4", "g1", "g2", "g3"), feed.ids())
    }

    @Test fun `the order follows a taste that changes again while rows are still not started`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(lateGenreRows(), keepRows = false, ordering = GenreOrdering({ lateGenres }, taste))
        runCurrent()
        feed.approach("c"); runCurrent()
        taste.value = mapOf("Триллер" to 1.0); runCurrent()
        taste.value = mapOf("Ужас" to 1.0); runCurrent()
        assertEquals(listOf("a", "b", "c", "d", "e", "g3", "g1", "g2", "g4"), feed.ids())
    }

    // REV-A58-3 T5: a row that was asked for once keeps its place although the screen was left before the answer
    @Test fun `a genre row whose first request was cancelled by leaving does not move when the taste changes later`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val gate = CompletableDeferred<Unit>()
        // As on the main thread (Dispatchers.Main.immediate): the ordering job runs inside approach, before the rows start.
        val feed = feedWith(backgroundScope.plus(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)), FakeCache()) { id, number -> if (id == "g1") gate.await(); page(number, 3) }
        feed.configure(lateGenreRows(), keepRows = false, ordering = GenreOrdering({ lateGenres }, taste))
        runCurrent()
        feed.approach("e"); runCurrent()
        feed.cancelPending(); runCurrent()
        taste.value = mapOf("Триллер" to 1.0); runCurrent()
        assertEquals("the ordering waits for the return", listOf("a", "b", "c", "d", "e", "g1", "g2", "g3", "g4"), feed.ids())
        feed.approach("e"); runCurrent()
        assertEquals("coming back moves only what was never asked for", listOf("a", "b", "c", "d", "e", "g1", "g2", "g4", "g3"), feed.ids())
    }

    @Test fun `a genre row above the focus does not move even if it was not started`() = runTest {
        val taste = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Double>>(emptyMap())
        val feed = feedWith(backgroundScope, FakeCache()) { _, number -> page(number, 3) }
        feed.configure(lateGenreRows(), keepRows = false, ordering = GenreOrdering({ lateGenres }, taste))
        runCurrent()
        feed.approach("g3"); runCurrent()
        taste.value = mapOf("Триллер" to 1.0); runCurrent()
        // g1 and g2 are above the focus (not moved), g3 has it; g4 is alone below: nothing can change.
        assertEquals(listOf("a", "b", "c", "d", "e", "g1", "g2", "g3", "g4"), feed.ids())
    }

    @Test fun `observed stale refresh holds card replacement while row has focus and swaps when focus leaves`() = runTest {
        val staleEntry = kotlinx.coroutines.flow.MutableStateFlow(
            CatalogEntryState(value = page(1, 2), updatedAtMs = 100L, refreshing = true)
        )
        val feed = CatalogFeed(backgroundScope)
        val source = FeedSource(
            cache = null,
            observe = { id, number ->
                if (id == popular.id && number == 1) staleEntry
                else kotlinx.coroutines.flow.flowOf(CatalogEntryState(value = page(number, 2), updatedAtMs = 100L, refreshing = false))
            },
            load = { _, number -> page(number, 2) },
        )
        feed.configure(listOf(popular, top), keepRows = false, source = source)
        runCurrent()
        // Stale cards are visible immediately while refresh is in flight.
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.row(popular).ids())

        // Focus is on popular: background refresh with different cards must not shift cards under focus.
        feed.approach(popular.id); runCurrent()
        staleEntry.value = CatalogEntryState(value = page(2, 2), updatedAtMs = 200L, refreshing = false)
        runCurrent()
        assertEquals(listOf(101L, 102L, 103L), feed.rows.value.row(popular).ids())

        // Moving focus to another row publishes the held refreshed cards.
        feed.approach(top.id); runCurrent()
        assertEquals(listOf(201L, 202L, 203L), feed.rows.value.row(popular).ids())
    }

    @Test fun `observed feed retryMore invalidates only the retried page key`() = runTest {
        val invalidated = mutableListOf<Pair<String, Int>>()
        var failPage2 = true
        val feed = CatalogFeed(backgroundScope)
        val source = FeedSource(
            cache = null,
            observe = { id, number ->
                kotlinx.coroutines.flow.flow {
                    if (number == 2 && failPage2) {
                        emit(CatalogEntryState(value = null, refreshing = false, refreshError = CatalogError.Unreachable))
                    } else {
                        emit(CatalogEntryState(value = page(number, 3), updatedAtMs = 100L, refreshing = false))
                    }
                }
            },
            invalidate = { id, page -> invalidated += id to page },
            load = { _, number -> page(number, 3) },
        )
        feed.configure(listOf(popular), keepRows = false, source = source)
        runCurrent()
        feed.loadMore(popular.id); runCurrent()
        assertNotNull(feed.rows.value.row(popular).tail.moreError)

        failPage2 = false
        feed.retryMore(popular.id); runCurrent()
        assertEquals(listOf(popular.id to 2), invalidated)
        assertNull(feed.rows.value.row(popular).tail.moreError)
        assertEquals(2, feed.rows.value.row(popular).tail.page)
    }

    @Test fun `successful retryMore publishes replaced tail immediately while row has focus`() = runTest {
        var retried = false
        val fresh999 = MediaSummary(
            MediaId.tmdb(MediaType.MOVIE, 999), "Fresh 999", null, 2026, null, emptyList(), null, Artwork(null, null),
        )
        val feed = CatalogFeed(backgroundScope)
        val source = FeedSource(
            cache = null,
            observe = { _, number ->
                kotlinx.coroutines.flow.flow {
                    when {
                        number == 1 -> emit(CatalogEntryState(value = page(1, 3), updatedAtMs = 100L, refreshing = false))
                        !retried -> emit(CatalogEntryState(value = page(2, 3), updatedAtMs = 100L, refreshing = false, refreshError = CatalogError.Unreachable))
                        else -> emit(CatalogEntryState(value = Page(listOf(fresh999), 2, 3), updatedAtMs = 200L, refreshing = false))
                    }
                }
            },
            load = { _, number -> page(number, 3) },
        )
        feed.configure(listOf(popular), keepRows = false, source = source)
        runCurrent()
        feed.approach(popular.id); runCurrent()
        feed.loadMore(popular.id); runCurrent()
        val beforeRetry = feed.rows.value.row(popular)
        assertEquals(listOf(101L, 102L, 103L, 201L, 202L, 203L), beforeRetry.ids())
        assertEquals(3, beforeRetry.tail.staleFrom)
        assertNotNull(beforeRetry.tail.moreError)

        retried = true
        feed.retryMore(popular.id); runCurrent()
        val afterRetry = feed.rows.value.row(popular)
        assertEquals(listOf(101L, 102L, 103L, 999L), afterRetry.ids())
        assertNull(afterRetry.tail.moreError)
        assertNull(afterRetry.tail.staleFrom)
        assertEquals(2, afterRetry.tail.page)
    }
}

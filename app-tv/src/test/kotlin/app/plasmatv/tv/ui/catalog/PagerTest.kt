package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PagerTest {
    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "T$id", null, null, null, emptyList(), null, Artwork(null, null))

    @Test fun `cold offline request is an error and retry recovers`() = runTest {
        val pager = Pager(this)
        var offline = true
        pager.reset {
            if (offline) throw CatalogException(CatalogError.Unreachable)
            Page(listOf(item(1)), 1, 1)
        }
        runCurrent()
        assertNotNull(pager.state.value.error)
        assertTrue(pager.state.value.items.isEmpty())
        assertFalse(pager.state.value.loading)
        offline = false
        pager.loadMore(); runCurrent()
        assertNull(pager.state.value.error)
        assertEquals(listOf(item(1)), pager.state.value.items)
    }

    @Test fun `failed filter keeps previous titles with an error`() = runTest {
        val pager = Pager(this)
        pager.reset { Page(listOf(item(1)), 1, 1) }
        runCurrent()
        pager.reset(keepItems = true) { throw java.io.IOException("offline") }
        runCurrent()
        assertNotNull(pager.state.value.error)
        assertTrue(pager.state.value.stale)
        assertEquals(listOf(item(1)), pager.state.value.items)
    }

    @Test fun `pages append without duplicates and stop at the end`() = runTest {
        val pager = Pager(this)
        pager.reset { page -> Page(if (page == 1) listOf(item(1), item(2)) else listOf(item(2), item(3)), page, 2) }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertEquals(listOf(1L, 2L, 3L), pager.state.value.items.map { it.id.value.toLong() })
        assertFalse(pager.state.value.hasMore)
        pager.loadMore(); runCurrent()
        assertEquals(2, pager.state.value.page)
    }

    @Test fun `combined catalog does not duplicate a title arriving from another source on a later page`() = runTest {
        val tmdb = item(1).copy(title = "Фильм", originalTitle = "Film", year = 2025, rating = Rating("TMDB", 7.5, 100))
        val kp = tmdb.copy(id = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "123"),
            rating = Rating("Кинопоиск", 8.0, 100))
        val pager = Pager(this, mergeAcrossSources = true)
        pager.reset { page -> Page(if (page == 1) listOf(tmdb) else listOf(kp, item(2)), page, 2) }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertEquals(listOf(tmdb.id, item(2).id), pager.state.value.items.map { it.id })
        assertEquals(8.0, pager.state.value.items.first().ratingFrom("Кинопоиск")!!.value, 0.0)
        assertTrue(kp.id in pager.state.value.items.first().searchAliases)
    }

    @Test fun `a new query cancels the old one and its result never lands`() = runTest {
        val pager = Pager(this)
        val slow = CompletableDeferred<Page<MediaSummary>>()
        pager.reset { slow.await() }
        runCurrent()
        pager.reset { Page(listOf(item(9)), 1, 1) }
        runCurrent()
        slow.complete(Page(listOf(item(1)), 1, 1)); runCurrent()
        assertEquals(listOf(9L), pager.state.value.items.map { it.id.value.toLong() })
    }

    @Test fun `failed next page keeps items and can be retried`() = runTest {
        val pager = Pager(this)
        var fail = true
        pager.reset { page -> if (page == 2 && fail) throw CatalogException(CatalogError.Unreachable) else Page(listOf(item(page.toLong())), page, 3) }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertNotNull(pager.state.value.error)
        assertEquals(1, pager.state.value.items.size)
        fail = false
        pager.loadMore(); runCurrent()
        assertNull(pager.state.value.error)
        assertEquals(2, pager.state.value.items.size)
    }

    @Test fun `retry replaces an expired page in place and preserves fresh earlier pages`() = runTest {
        val pager = Pager(this)
        val requested = mutableListOf<Int>()
        var offline = true
        pager.reset { page ->
            requested += page
            when {
                page == 1 -> Page(listOf(item(1)), 1, 2)
                offline -> Page(listOf(item(2)), 2, 2, refreshError = CatalogError.Unreachable)
                else -> Page(listOf(item(3)), 2, 2)
            }
        }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertEquals(listOf(item(1), item(2)), pager.state.value.items)
        assertEquals("Данные каталога устарели", pager.state.value.error?.title)
        assertTrue(pager.state.value.hasMore)

        offline = false
        pager.loadMore(); runCurrent()
        assertEquals(listOf(1, 2, 2), requested)
        assertEquals(listOf(item(1), item(3)), pager.state.value.items)
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.hasMore)
    }

    @Test fun `authorization failure on retry removes the expired first page`() = runTest {
        val pager = Pager(this)
        var offline = true
        pager.reset {
            if (!offline) throw CatalogException(CatalogError.Unauthorized)
            Page(listOf(item(1)), 1, 1, refreshError = CatalogError.Unreachable)
        }
        runCurrent()
        assertEquals(listOf(item(1)), pager.state.value.items)
        offline = false
        pager.loadMore(); runCurrent()
        assertTrue(pager.state.value.items.isEmpty())
        assertEquals("Источник не принял ключ", pager.state.value.error?.title)
    }

    // --- REV-A58 F8: a page costs its own size, not the size of the row ---

    @Test fun `appending a page hashes only the ids of that page`() = runTest {
        val pager = Pager(this)
        pager.reset { page -> Page((1..20).map { item(page * 100L + it) }, page, 500) }
        runCurrent()
        repeat(49) { pager.loadMore(); runCurrent() }
        assertEquals(1000, pager.state.value.items.size)
        assertEquals("every id was put in the set once", 1000L, pager.idsHashed)
    }

    @Test fun `a repeated card is still shown once after a retry of an expired page`() = runTest {
        val pager = Pager(this)
        var offline = true
        pager.reset { page ->
            when {
                page == 1 -> Page(listOf(item(1), item(2)), 1, 3)
                offline -> Page(listOf(item(2), item(3)), 2, 3, refreshError = CatalogError.Timeout)
                else -> Page(listOf(item(2), item(4)), 2, 3)
            }
        }
        runCurrent()
        pager.loadMore(); runCurrent()
        assertEquals(listOf(1L, 2L, 3L), pager.state.value.items.map { it.id.value.toLong() })
        assertEquals(1, pager.state.value.page)
        offline = false
        pager.loadMore(); runCurrent()
        assertEquals("the expired copy is replaced, not kept beside the new page", listOf(1L, 2L, 4L), pager.state.value.items.map { it.id.value.toLong() })
        assertEquals(2, pager.state.value.page)
        assertTrue(pager.hasNew(listOf(item(3))))
        assertFalse(pager.hasNew(listOf(item(4), item(1))))
    }

    @Test fun `a seeded first page counts as seen`() = runTest {
        val pager = Pager(this)
        pager.seed(listOf(item(1), item(2)), hasMore = true) { page -> Page(listOf(item(2), item(3)), page, 3) }
        assertFalse(pager.hasNew(listOf(item(1), item(2))))
        assertTrue(pager.hasNew(listOf(item(3))))
        pager.loadMore(); runCurrent()
        assertEquals(listOf(1L, 2L, 3L), pager.state.value.items.map { it.id.value.toLong() })
    }

    @Test fun `observed cold miss shows loading then error without manufacturing a false empty page`() = runTest {
        val pager = Pager(backgroundScope)
        val entry = MutableStateFlow<CatalogEntryState<Page<MediaSummary>>>(CatalogEntryState(refreshing = true))
        pager.resetObserved { entry }
        runCurrent()
        assertTrue(pager.state.value.loading)
        assertEquals(0, pager.state.value.page)
        assertNull(pager.state.value.error)

        entry.value = CatalogEntryState(value = null, refreshing = false, refreshError = CatalogError.Unreachable)
        runCurrent()
        assertFalse(pager.state.value.loading)
        assertEquals(0, pager.state.value.page)
        assertNotNull(pager.state.value.error)
        assertTrue(pager.state.value.items.isEmpty())
    }

    @Test fun `observed stale page serves previous items immediately then swaps to refreshed items`() = runTest {
        val pager = Pager(backgroundScope)
        val entry = MutableStateFlow(
            CatalogEntryState(value = Page(listOf(item(1)), 1, 2), updatedAtMs = 100L, refreshing = true)
        )
        pager.resetObserved { entry }
        runCurrent()
        assertEquals(listOf(1L), pager.state.value.items.map { it.id.value.toLong() })
        assertTrue(pager.state.value.loading)
        assertNull(pager.state.value.error)

        entry.value = CatalogEntryState(value = Page(listOf(item(2), item(3)), 1, 2), updatedAtMs = 200L, refreshing = false)
        runCurrent()
        assertEquals(listOf(2L, 3L), pager.state.value.items.map { it.id.value.toLong() })
        assertFalse(pager.state.value.loading)
        assertEquals(1, pager.state.value.page)
        assertNull(pager.state.value.error)
    }

    @Test fun `observed stale page keeps previous items on transient error and discards on hard error`() = runTest {
        val pager = Pager(backgroundScope)
        val entry = MutableStateFlow(
            CatalogEntryState(value = Page(listOf(item(1)), 1, 1), updatedAtMs = 100L, refreshing = false, refreshError = CatalogError.Unreachable)
        )
        pager.resetObserved { entry }
        runCurrent()
        assertEquals(listOf(1L), pager.state.value.items.map { it.id.value.toLong() })
        assertEquals("Данные каталога устарели", pager.state.value.error?.title)

        entry.value = CatalogEntryState(value = Page(listOf(item(1)), 1, 1), updatedAtMs = 100L, refreshing = false, refreshError = CatalogError.Unauthorized)
        runCurrent()
        assertTrue(pager.state.value.items.isEmpty())
        assertEquals("Источник не принял ключ", pager.state.value.error?.title)
    }

    @Test fun `partial fallback shows valid results and treats valid empty as empty`() = runTest {
        val pager = Pager(backgroundScope)
        val rejected = CatalogError.SourceUnauthorized(MediaId.KINOPOISK)
        val entry = MutableStateFlow(CatalogEntryState(value =
            Page(listOf(item(1)), 1, 1, partialError = rejected), updatedAtMs = 100L, refreshing = false))
        pager.resetObserved { entry }
        runCurrent()
        assertEquals(listOf(item(1)), pager.state.value.items)
        assertNull(pager.state.value.error)
        entry.value = CatalogEntryState(value = Page(emptyList(), 1, 1, partialError = rejected),
            updatedAtMs = 200L, refreshing = false)
        runCurrent()
        assertTrue(pager.state.value.items.isEmpty())
        assertNull(pager.state.value.error)
        assertFalse(pager.state.value.loading)
    }
}


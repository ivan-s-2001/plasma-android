package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.recommendations.CollectionSource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CollectionsTest {
    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private val store = MemoryRecoStore()
    private val index = CollectionIndex(store)

    /** Collections: 77 = {1,2,3}, 88 = {40,41}; everything else has none. */
    private class FakeSource(var fail: Boolean = false) : CollectionSource {
        val ofCalls = mutableListOf<MediaId>()
        val partsCalls = mutableListOf<Long>()
        private val member = mapOf(1L to 77L, 2L to 77L, 3L to 77L, 40L to 88L, 41L to 88L)
        override suspend fun collectionIdOf(id: MediaId): Long? { if (fail) throw IOException("down"); ofCalls += id; return member[id.value.toLong()] }
        override suspend fun partsOf(collectionId: Long): List<MediaId> {
            if (fail) throw IOException("down"); partsCalls += collectionId
            return member.filterValues { it == collectionId }.keys.map { MediaId.tmdb(MediaType.MOVIE, it) }
        }
    }

    private fun resolve(source: CollectionSource, ids: List<MediaId>, budget: Int) = runBlocking { CollectionResolver(index, source).resolve(ids, budget) }

    @Test fun `a film costs one request, a new collection one more and names all its parts`() {
        val source = FakeSource()
        val result = resolve(source, listOf(movie(1), movie(2), movie(3)), budget = 8)
        // Only film 1 and its collection were asked: 2 and 3 came with the parts.
        assertEquals(listOf(movie(1)), source.ofCalls); assertEquals(listOf(77L), source.partsCalls)
        assertEquals(2, result.requests); assertEquals(0, result.unresolved)
        assertEquals(77L, index.collectionOf(movie(3)))
    }

    @Test fun `a film without a collection is asked once and never again`() {
        val source = FakeSource()
        resolve(source, listOf(movie(9)), 8)
        assertNull(index.collectionOf(movie(9)))
        assertTrue(index.isKnown(movie(9)))
        resolve(source, listOf(movie(9)), 8)
        assertEquals(1, source.ofCalls.size)
    }

    @Test fun `series are never asked`() {
        val source = FakeSource()
        val result = resolve(source, listOf(MediaId.tmdb(MediaType.SERIES, 5)), 8)
        assertTrue(source.ofCalls.isEmpty()); assertEquals(0, result.requests); assertEquals(0, result.unresolved)
    }

    @Test fun `the budget is respected and the rest waits for the next run`() {
        val source = FakeSource()
        val ids = listOf(movie(9), movie(10), movie(11), movie(12), movie(1))
        val first = resolve(source, ids, budget = 3)
        assertEquals(3, first.requests); assertEquals(2, first.unresolved)
        val second = resolve(source, ids, budget = 3)
        // Film 12 (1 request) and film 1 (its collection needs one more request: 2) — three in all.
        assertEquals(3, second.requests); assertEquals(0, second.unresolved)
        assertEquals(77L, index.collectionOf(movie(2)))
    }

    @Test fun `a film whose collection is known but not spelled out costs one request for the parts`() {
        index.recordMember(movie(1), 77)
        val source = FakeSource()
        val result = resolve(source, listOf(movie(1)), 8)
        assertTrue(source.ofCalls.isEmpty()); assertEquals(listOf(77L), source.partsCalls); assertEquals(1, result.requests)
    }

    @Test fun `a failing network stops the run, keeps what was learned and reports it`() {
        val source = FakeSource()
        resolve(source, listOf(movie(9)), 8)
        source.fail = true
        val result = resolve(source, listOf(movie(1), movie(10)), 8)
        assertTrue(result.failed); assertEquals(2, result.unresolved)
        assertTrue(index.isKnown(movie(9)))
    }

    @Test fun `what is learned survives a restart`() {
        resolve(FakeSource(), listOf(movie(1), movie(9)), 8)
        val again = CollectionIndex(store)
        runBlocking { again.load() }
        assertEquals(77L, again.collectionOf(movie(2)))
        assertTrue(again.isKnown(movie(9))); assertNull(again.collectionOf(movie(9)))
        assertTrue(again.isExpanded(77))
    }

    @Test fun `card details teach the index for free`() {
        fun details(id: MediaId, collection: MediaCollection?) = MediaDetails(MediaSummary(id, "t", null, 2020, null, emptyList(), null, Artwork(null, null)),
            null, null, null, null, emptyList(), emptyList(), collection = collection)
        index.noteDetails(details(movie(1), MediaCollection(77, "Серия", listOf(movie(1), movie(2), movie(3)).map { MediaSummary(it, "p", null, 2000, null, emptyList(), null, Artwork(null, null)) })))
        index.noteDetails(details(movie(9), null))
        index.noteDetails(details(MediaId.tmdb(MediaType.SERIES, 5), null))
        assertEquals(77L, index.collectionOf(movie(3))); assertTrue(index.isExpanded(77))
        assertTrue(index.isKnown(movie(9))); assertFalse(index.isKnown(MediaId.tmdb(MediaType.SERIES, 5)))
        // A collection whose parts failed to load is a member without being spelled out.
        index.noteDetails(details(movie(40), MediaCollection(88, "Другая", emptyList())))
        assertEquals(88L, index.collectionOf(movie(40))); assertFalse(index.isExpanded(88))
    }

    @Test fun `cancellation still saves the progress`() {
        val source = object : CollectionSource {
            override suspend fun collectionIdOf(id: MediaId): Long? = if (id == movie(10)) throw CancellationException("playback") else null
            override suspend fun partsOf(collectionId: Long) = emptyList<MediaId>()
        }
        try { resolve(source, listOf(movie(9), movie(10)), 8); fail() } catch (_: CancellationException) { }
        val again = CollectionIndex(store)
        runBlocking { again.load() }
        assertTrue(again.isKnown(movie(9)))
    }

    @Test fun `the index is capped and drops the oldest entries`() {
        repeat(CollectionIndex.MAX_ENTRIES + 5) { index.recordNone(movie(it.toLong() + 1)) }
        runBlocking { index.save() }
        val again = CollectionIndex(store)
        runBlocking { again.load() }
        assertEquals(CollectionIndex.MAX_ENTRIES, again.size)
        assertFalse(again.isKnown(movie(1)))
        assertTrue(again.isKnown(movie(CollectionIndex.MAX_ENTRIES + 5L)))
    }
}

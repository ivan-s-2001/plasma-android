package app.plasmatv.tv.data.home

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.recommendations.RecoStore
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HomePageCacheTest {
    private class MemoryStore : RecoStore {
        val rows = mutableMapOf<String, Pair<String, Long>>()
        override suspend fun get(key: String) = rows[key]
        override suspend fun put(key: String, json: String, atMs: Long) { rows[key] = json to atMs }
        override suspend fun delete(key: String) { rows.remove(key) }
        override suspend fun prune(prefix: String, olderThanMs: Long) { rows.entries.removeAll { it.key.startsWith(prefix) && it.value.second < olderThanMs } }
    }

    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "Фильм $id", "Film $id", 2026, "Описание", listOf("Драма"),
        Rating("TMDB", 7.5, 120), Artwork("https://image.tmdb.org/t/p/w342/p$id.jpg", "https://image.tmdb.org/t/p/w1280/b$id.jpg"))

    @Test fun `a first page comes back as it was written, with its time`() = runBlocking {
        val store = MemoryStore()
        val cache = HomePageCache(store, "tmdb/ru-RU/RU") { 1_000L }
        cache.write("movie_popular", Page(listOf(item(1), item(2)), 1, 37))
        val stored = cache.read("movie_popular")!!
        assertEquals(listOf(item(1).id, item(2).id), stored.items.map { it.id })
        assertEquals("Фильм 1", stored.items[0].title)
        assertEquals("Описание", stored.items[0].overview)
        assertEquals(7.5, stored.items[0].rating?.value ?: 0.0, 0.0)
        assertEquals(37, stored.totalPages)
        assertEquals(1_000L, stored.savedAtMs)
        assertNull(cache.read("movie_top"))
    }

    @Test fun `merged cards retain cross-source identities after a cold start`() = runBlocking {
        val cache = HomePageCache(MemoryStore(), "combined") { 1_000L }
        val kp = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "123")
        cache.write("movie_popular", Page(listOf(item(1).copy(searchAliases = setOf(kp))), 1, 2))
        assertEquals(setOf(kp), cache.read("movie_popular")!!.items.single().searchAliases)
    }

    @Test fun `language and region are part of the key`() = runBlocking {
        val store = MemoryStore()
        HomePageCache(store, "tmdb/ru-RU/RU") { 1L }.write("trending", Page(listOf(item(1)), 1, 1))
        assertNull(HomePageCache(store, "tmdb/en-US/RU") { 1L }.read("trending"))
        assertNull(HomePageCache(store, "tmdb/ru-RU/UA") { 1L }.read("trending"))
        assertNotNull(HomePageCache(store, "tmdb/ru-RU/RU") { 1L }.read("trending"))
    }

    @Test fun `a damaged or foreign record is no record`() = runBlocking {
        val store = MemoryStore()
        val cache = HomePageCache(store, "tmdb/ru-RU/RU") { 1L }
        cache.write("trending", Page(listOf(item(1)), 1, 1))
        val key = store.rows.keys.single()
        store.rows[key] = "{broken" to 1L
        assertNull(cache.read("trending"))
        store.rows[key] = """{"version":999,"totalPages":1,"items":[]}""" to 1L
        assertNull(cache.read("trending"))
    }

    @Test fun `old pages are dropped, the others stay`() = runBlocking {
        val store = MemoryStore()
        var now = 0L
        val cache = HomePageCache(store, "tmdb/ru-RU/RU") { now }
        cache.write("trending", Page(listOf(item(1)), 1, 1))
        now = 5 * DAY
        cache.write("movie_top", Page(listOf(item(2)), 1, 1))
        store.rows["other:key"] = "x" to 0L
        now = 8 * DAY
        cache.pruneOld(maxAgeMs = 7 * DAY)
        assertNull(cache.read("trending"))
        assertNotNull(cache.read("movie_top"))
        assertTrue("keys of other users of the table stay", "other:key" in store.rows)
    }

    @Test fun `a page with a stale mark is not worth keeping`() = runBlocking {
        val store = MemoryStore()
        HomePageCache(store, "tmdb/ru-RU/RU") { 1L }.write("trending", Page(listOf(item(1)), 1, 1, refreshError = CatalogError.Unreachable))
        assertTrue(store.rows.isEmpty())
        HomePageCache(store, "combined") { 1L }.write("trending",
            Page(listOf(item(1)), 1, 1, partialError = CatalogError.Unreachable))
        assertTrue(store.rows.isEmpty())
    }

    private companion object { const val DAY = 24L * 60 * 60 * 1000 }

    // --- REV-A58 F8: encoding and decoding a page is not the work of the caller's thread ---

    @Test fun `a page is encoded and decoded on the work context, not on the caller`() {
        val threads = mutableListOf<String>()
        val store = object : RecoStore {
            val rows = mutableMapOf<String, Pair<String, Long>>()
            override suspend fun get(key: String): Pair<String, Long>? { threads += Thread.currentThread().name.substringBefore(" @"); return rows[key] }
            override suspend fun put(key: String, json: String, atMs: Long) { threads += Thread.currentThread().name.substringBefore(" @"); rows[key] = json to atMs }
            override suspend fun delete(key: String) {}
            override suspend fun prune(prefix: String, olderThanMs: Long) {}
        }
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "home-cache-work") }
        try {
            val cache = HomePageCache(store, "tmdb/ru-RU/RU", worker.asCoroutineDispatcher()) { 1L }
            runBlocking {
                cache.write("trending", Page(listOf(item(1)), 1, 1))
                assertNotNull(cache.read("trending"))
            }
            assertEquals(listOf("home-cache-work", "home-cache-work"), threads)
        } finally { worker.shutdown() }
    }
}


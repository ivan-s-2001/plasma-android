package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.*
import app.plasmatv.core.network.NetworkCounters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CachingCatalogProviderTest {
    private val movie = MediaId.tmdb(MediaType.MOVIE, 550)

    @Test fun `capabilities are forwarded from the delegate`() = runTest {
        assertEquals(setOf(CatalogCapability.EPISODES), cache(Fake()).capabilities)
    }

    private class Fake(
        override val searchSuggestionsSectionId: String? = "trending",
        private val movieCollections: Map<MediaId, Long> = emptyMap(),
        private val collectionParts: Map<Long, List<MediaId>> = emptyMap(),
    ) : DeferredCollectionCatalog {
        override val capabilities = setOf(CatalogCapability.EPISODES)
        val calls = mutableMapOf<String, Int>()
        var gate: CompletableDeferred<Unit>? = null
        var collectionGate: CompletableDeferred<Unit>? = null
        var failNext = false
        var failNextCollection = false
        var nextFailure: Exception? = null
        var sectionRevision = 0
        var sectionPartial: CatalogError? = null
        /** Requests that were stopped while they waited for the gate (the network call was interrupted). */
        var interrupted = 0

        private suspend fun hit(key: String, customGate: CompletableDeferred<Unit>? = gate) {
            calls[key] = (calls[key] ?: 0) + 1
            try { customGate?.await() } catch (e: CancellationException) { interrupted++; throw e }
            nextFailure?.let { failure -> nextFailure = null; throw failure }
            if (failNext) { failNext = false; throw CatalogException(CatalogError.Unreachable) }
        }

        override suspend fun details(id: MediaId): MediaDetails {
            val base = detailsWithoutCollection(id)
            val ref = base.collection ?: return base
            val loaded = try { collection(ref.id) } catch (e: CancellationException) { throw e } catch (_: CatalogException) { ref }
            return base.copy(collection = loaded)
        }

        override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails {
            hit("details:${id.key}")
            val col = movieCollections[id]?.let { MediaCollection(it, "Col $it", emptyList()) }
            return MediaDetails(summary(id), releaseDate = null, runtimeMinutes = null, tagline = null, imdbId = null, countries = emptyList(), seasons = emptyList(), collection = col)
        }

        override suspend fun collection(collectionId: Long): MediaCollection {
            calls["collection:$collectionId"] = (calls["collection:$collectionId"] ?: 0) + 1
            try { (collectionGate ?: gate)?.await() } catch (e: CancellationException) { interrupted++; throw e }
            if (failNextCollection) { failNextCollection = false; throw CatalogException(CatalogError.HttpError(503)) }
            return MediaCollection(collectionId, "Col $collectionId", collectionParts[collectionId].orEmpty().map(::summary))
        }

        override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
            hit("section:$sectionId:$page")
            sectionRevision++
            return Page(listOf(summary(MediaId.tmdb(MediaType.MOVIE, sectionRevision.toLong()))), page, 1, partialError = sectionPartial)
        }

        override suspend fun searchSuggestions(page: Int): Page<MediaSummary> = section("trending", page)

        override suspend fun search(query: String, page: Int): Page<MediaSummary> {
            hit("search:$query:$page")
            return Page(emptyList(), page, 1)
        }

        override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> {
            hit("discover:${filter.subgenreId}:$page")
            return Page(emptyList(), page, 1)
        }

        override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> {
            hit("subgenres:$type:$genreId")
            return listOf(Subgenre("779", genreId, "Боевые искусства"))
        }

        fun summary(id: MediaId) = MediaSummary(id, "Title", null, null, null, emptyList(), null, Artwork(null, null))
    }

    private var clock = 0L
    private fun TestScope.cache(fake: Fake, max: Int = 300) =
        CachingCatalogProvider(fake, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            maxEntries = max, nowMs = { clock })

    @Test fun `partial successful page is usable but refreshes after short TTL`() = runTest {
        val fake = Fake().apply { sectionPartial = CatalogError.RateLimited(30) }
        val cache = cache(fake)
        val first = cache.section("mixed", 1)
        assertEquals(CatalogError.RateLimited(30), first.partialError)
        assertEquals(1, fake.calls["section:mixed:1"])
        clock = CachingCatalogProvider.PARTIAL_LIST_TTL_MS - 1
        assertEquals(first, cache.section("mixed", 1))
        assertEquals(1, fake.calls["section:mixed:1"])
        clock++
        fake.sectionPartial = null
        assertNull(cache.section("mixed", 1).partialError)
        assertEquals(2, fake.calls["section:mixed:1"])
    }

    @Test
    fun `search metrics contain only operation result and duration`() = runTest {
        val messages = mutableListOf<String>()
        val counters = NetworkCounters(messages::add)
        val fake = Fake()
        val cache = CachingCatalogProvider(fake, backgroundScope, counters = counters)
        val query = "synthetic-title & api_key=synthetic-private-value"

        cache.search(query, 7)
        cache.search(query, 7)

        assertEquals(1, fake.calls["search:$query:7"])
        assertEquals(2, messages.size)
        assertTrue(messages[0].matches(Regex("catalog_search miss [0-9]+ms")))
        assertTrue(messages[1].matches(Regex("catalog_search hit [0-9]+ms")))
        assertEquals(2L, counters.snapshot().values.sumOf { it.count })
    }

    @Test
    fun `repeated details read hits the network once`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        val first = cache.details(movie)
        val second = cache.details(movie)
        assertSame(first, second)
        assertEquals(1, fake.calls["details:${movie.key}"])
    }

    @Test
    fun `concurrent readers share one request`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val a = async { cache.details(movie) }
        val b = async { cache.details(movie) }
        advanceUntilIdle()
        fake.gate!!.complete(Unit)
        assertSame(a.await(), b.await())
        assertEquals(1, fake.calls["details:${movie.key}"])
    }

    @Test
    fun `leaving reader does not cancel the load for others`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val leaving = async { cache.details(movie) }
        val staying = async { cache.details(movie) }
        advanceUntilIdle()
        leaving.cancel()
        fake.gate!!.complete(Unit)
        assertEquals(movie, staying.await().id)
        assertTrue(leaving.isCancelled)
        cache.details(movie)
        assertEquals(1, fake.calls["details:${movie.key}"])
    }

    // --- REV-A58 F3: a request nobody waits for is stopped ---

    @Test
    fun `the only reader leaving stops the request itself`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val leaving = async { kotlinx.coroutines.withContext(ReleaseWhenUnused) { cache.section("trending", 1) } }
        advanceUntilIdle()
        leaving.cancel()
        advanceUntilIdle()
        assertEquals("the network call was interrupted", 1, fake.interrupted)
        // A reader that comes later is not handed the stopped request: it asks again.
        fake.gate = null
        assertEquals(1, cache.section("trending", 1).page)
        assertEquals(2, fake.calls["section:trending:1"])
    }

    // --- REV-A58-2 N2: only a reader that asks for it stops a request; a background reader keeps it alive ---

    @Test
    fun `a reader that gives up early does not lose the answer it started`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        // The same reader asks again after each timeout: the first request must still be there to answer the second ask.
        val first = async { kotlinx.coroutines.withTimeoutOrNull(4_000) { cache.details(movie) } }
        advanceUntilIdle()
        assertNull(first.await())
        assertEquals("the request was not stopped with its only reader", 0, fake.interrupted)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(movie, cache.details(movie).id)
        assertEquals("one request answered both asks", 1, fake.calls["details:${movie.key}"])
    }

    @Test
    fun `a request one background reader joined survives when the screen readers leave`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val screen = async { kotlinx.coroutines.withContext(ReleaseWhenUnused) { cache.section("trending", 1) } }
        val background = async { kotlinx.coroutines.withTimeoutOrNull(1_000) { cache.section("trending", 1) } }
        advanceUntilIdle()
        screen.cancel()
        advanceUntilIdle()
        assertNull(background.await())
        assertEquals("nobody waits, but a reader that was not a screen asked", 0, fake.interrupted)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, cache.section("trending", 1).page)
        assertEquals(1, fake.calls["section:trending:1"])
    }

    @Test
    fun `a background reader that joins a request of a screen keeps it too`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val screen = async { kotlinx.coroutines.withContext(ReleaseWhenUnused) { cache.section("trending", 1) } }
        advanceUntilIdle()
        val background = async { kotlinx.coroutines.withTimeoutOrNull(1_000) { cache.section("trending", 1) } }
        advanceUntilIdle()
        screen.cancel()
        advanceUntilIdle()
        assertNull(background.await())
        assertEquals(0, fake.interrupted)
    }

    @Test
    fun `screen readers sharing a request stop it together when the last one leaves`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val a = async { kotlinx.coroutines.withContext(ReleaseWhenUnused) { cache.section("trending", 1) } }
        val b = async { kotlinx.coroutines.withContext(ReleaseWhenUnused) { cache.section("trending", 1) } }
        advanceUntilIdle()
        a.cancel(); advanceUntilIdle()
        assertEquals(0, fake.interrupted)
        b.cancel(); advanceUntilIdle()
        assertEquals(1, fake.interrupted)
    }

    @Test
    fun `a request with another reader left keeps running when one reader leaves`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val leaving = async { cache.section("trending", 1) }
        val staying = async { cache.section("trending", 1) }
        advanceUntilIdle()
        leaving.cancel()
        advanceUntilIdle()
        assertEquals(0, fake.interrupted)
        fake.gate!!.complete(Unit)
        assertEquals(1, staying.await().page)
        assertEquals(1, fake.calls["section:trending:1"])
    }

    @Test
    fun `a reader that comes while the last one is leaving gets an answer, not a cancellation`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val leaving = async { cache.section("trending", 1) }
        advanceUntilIdle()
        leaving.cancel()
        val arriving = async { cache.section("trending", 1) }
        advanceUntilIdle()
        fake.gate!!.complete(Unit)
        assertEquals(1, arriving.await().page)
    }

    @Test
    fun `failures are not cached`() = runTest {
        val fake = Fake().apply { failNext = true }
        val cache = cache(fake)
        try { cache.details(movie); fail() } catch (_: CatalogException) {}
        advanceUntilIdle()
        assertEquals(movie, cache.details(movie).id)
        assertEquals(2, fake.calls["details:${movie.key}"])
    }

    @Test
    fun `lists expire after an hour, details do not`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1)
        cache.details(movie)
        clock += CachingCatalogProvider.LIST_TTL_MS - 1
        cache.section("trending", 1)
        assertEquals(1, fake.calls["section:trending:1"])
        clock += 1
        cache.section("trending", 1)
        cache.details(movie)
        assertEquals(2, fake.calls["section:trending:1"])
        assertEquals(1, fake.calls["details:${movie.key}"])
    }

    @Test fun `expired successful list survives offline refresh and retries on recovery`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.failNext = true
        assertEquals(first.copy(refreshError = CatalogError.Unreachable), cache.section("trending", 1))
        val recovered = cache.section("trending", 1)
        assertNull(recovered.refreshError)
        assertNotSame(first, recovered)
        assertEquals(3, fake.calls["section:trending:1"])
    }

    /** REV-A38: the fallback must outlive the first failed refresh, not only serve it. */
    @Test fun `stale list is still served on a second offline refresh`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.failNext = true
        assertEquals(first.copy(refreshError = CatalogError.Unreachable), cache.section("trending", 1))
        fake.failNext = true
        assertEquals(first.copy(refreshError = CatalogError.Unreachable), cache.section("trending", 1))
        assertEquals(3, fake.calls["section:trending:1"])
    }

    @Test fun `cancelled refresh propagates instead of returning the cached page`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.nextFailure = CancellationException("Refresh cancelled")

        try {
            cache.section("trending", 1)
            fail("Expected refresh cancellation")
        } catch (_: CancellationException) {
            assertEquals(2, fake.calls["section:trending:1"])
        }
    }

    @Test fun `cancelled refresh preserves the previous page for a later offline read`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.nextFailure = CancellationException("Refresh cancelled")
        try {
            cache.section("trending", 1)
            fail("Expected refresh cancellation")
        } catch (_: CancellationException) {
            // A later reader can still use the previous page if its refresh fails offline.
        }

        fake.nextFailure = CatalogException(CatalogError.Timeout)
        assertEquals(first.copy(refreshError = CatalogError.Timeout), cache.section("trending", 1))
        assertEquals(3, fake.calls["section:trending:1"])
    }

    @Test fun `expired cache does not mask authorization or rate limits`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        for (error in listOf(CatalogError.Unauthorized, CatalogError.RateLimited(30))) {
            fake.nextFailure = CatalogException(error)
            try {
                cache.section("trending", 1)
                fail("Expected $error")
            } catch (e: CatalogException) {
                assertEquals(error, e.error)
            }
        }
        assertEquals(3, fake.calls["section:trending:1"])
    }

    @Test fun `cold offline list throws instead of manufacturing empty results`() = runTest {
        val fake = Fake().apply { failNext = true }
        val cache = cache(fake)
        try { cache.section("trending", 1); fail() } catch (_: CatalogException) {}
        advanceUntilIdle()
        cache.section("trending", 1)
        assertEquals(2, fake.calls["section:trending:1"])
    }

    @Test
    fun `keys include parameters and page`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1); cache.section("trending", 2); cache.section("popular", 1)
        cache.search(" Матрица ", 1); cache.search("Матрица", 1)
        assertEquals(1, fake.calls["section:trending:2"])
        assertEquals(1, fake.calls["section:popular:1"])
        assertEquals(1, fake.calls.filterKeys { it.startsWith("search:") }.values.sum())
    }

    @Test
    fun `subgenres are forwarded to the delegate`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        val rows = cache.subgenres(MediaType.MOVIE, "28")
        // Built-in provider data: the wrapper must not hide it behind the interface default.
        assertEquals(listOf(Subgenre("779", "28", "Боевые искусства")), rows)
        assertEquals(1, fake.calls["subgenres:MOVIE:28"])
    }

    @Test
    fun `discover entries of different subgenre ids do not share a cache slot`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "779"))
        cache.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "9715"))
        cache.discover(CatalogFilter(MediaType.MOVIE, genreId = "28", subgenreId = "779"))
        // Both ids reached the delegate, the repeated one only once.
        assertEquals(1, fake.calls["discover:779:1"])
        assertEquals(1, fake.calls["discover:9715:1"])
    }

    @Test
    fun `least recently used entry is evicted`() = runTest {
        val fake = Fake()
        val cache = cache(fake, max = 2)
        val other = MediaId.tmdb(MediaType.MOVIE, 1)
        val third = MediaId.tmdb(MediaType.MOVIE, 2)
        cache.details(movie); cache.details(other)
        cache.details(movie) // movie is now most recent
        cache.details(third) // evicts other
        cache.details(movie)
        cache.details(other)
        assertEquals(1, fake.calls["details:${movie.key}"])
        assertEquals(2, fake.calls["details:${other.key}"])
    }

    @Test
    fun `trending section and search suggestions share one cache key`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1)
        cache.searchSuggestions(1)
        assertEquals(1, fake.calls["section:trending:1"])

        // Reverse order: suggestions first, then trending section.
        cache.searchSuggestions(2)
        cache.section("trending", 2)
        assertEquals(1, fake.calls["section:trending:2"])
    }

    @Test
    fun `concurrent trending section and search suggestions share one request`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val a = async { cache.section("trending", 1) }
        val b = async { cache.searchSuggestions(1) }
        advanceUntilIdle()
        fake.gate!!.complete(Unit)
        assertEquals(a.await(), b.await())
        assertEquals(1, fake.calls["section:trending:1"])
    }

    @Test
    fun `provider without searchSuggestionsSectionId keeps separate suggestions key`() = runTest {
        val fake = Fake(searchSuggestionsSectionId = null)
        val cache = cache(fake)
        cache.section("trending", 1)
        cache.searchSuggestions(1)
        assertEquals(2, fake.calls["section:trending:1"])
    }

    @Test
    fun `collection fetch is shared across movies of the same franchise and direct collection reads`() = runTest {
        val part1 = MediaId.tmdb(MediaType.MOVIE, 10)
        val part2 = MediaId.tmdb(MediaType.MOVIE, 11)
        val fake = Fake(
            movieCollections = mapOf(part1 to 77L, part2 to 77L),
            collectionParts = mapOf(77L to listOf(part1, part2)),
        )
        val cache = cache(fake)
        val d1 = cache.details(part1)
        val d2 = cache.details(part2)
        val col = cache.collection(77L)
        assertEquals(listOf(part1, part2), d1.collection?.parts?.map { it.id })
        assertEquals(listOf(part1, part2), d2.collection?.parts?.map { it.id })
        assertEquals(listOf(part1, part2), col.parts.map { it.id })
        assertEquals(1, fake.calls["collection:77"])
    }

    @Test
    fun `concurrent card details and collection indexer share one collection fetch`() = runTest {
        val part1 = MediaId.tmdb(MediaType.MOVIE, 10)
        val part2 = MediaId.tmdb(MediaType.MOVIE, 11)
        val fake = Fake(
            movieCollections = mapOf(part1 to 77L),
            collectionParts = mapOf(77L to listOf(part1, part2)),
        ).apply { collectionGate = CompletableDeferred() }
        val cache = cache(fake)
        val card = async { cache.details(part1) }
        val indexer = async { cache.collection(77L) }
        advanceUntilIdle()
        fake.collectionGate!!.complete(Unit)
        assertEquals(listOf(part1, part2), card.await().collection?.parts?.map { it.id })
        assertEquals(listOf(part1, part2), indexer.await().parts.map { it.id })
        assertEquals(1, fake.calls["collection:77"])
    }

    @Test
    fun `collection outage preserves playable details and is not cached`() = runTest {
        val part1 = MediaId.tmdb(MediaType.MOVIE, 10)
        val part2 = MediaId.tmdb(MediaType.MOVIE, 11)
        val fake = Fake(
            movieCollections = mapOf(part1 to 77L),
            collectionParts = mapOf(77L to listOf(part1, part2)),
        ).apply { failNextCollection = true }
        val cache = cache(fake)
        val d1 = cache.details(part1)
        assertEquals(77L, d1.collection?.id)
        assertTrue(d1.collection!!.parts.isEmpty())
        val recovered = cache.collection(77L)
        assertEquals(listOf(part1, part2), recovered.parts.map { it.id })
        assertEquals(2, fake.calls["collection:77"])
    }

    @Test
    fun `observeSection serves stale value immediately and runs one background refresh for active observers`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        clock = 1_000L
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS

        fake.gate = CompletableDeferred()
        val seenA = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val seenB = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val jobA = launch { cache.observeSection("trending", 1).collect(seenA::add) }
        val jobB = launch { cache.observeSection("trending", 1).collect(seenB::add) }
        advanceUntilIdle()

        // Immediately serves the previous value while refreshing in the background.
        assertEquals(1, seenA.size)
        assertEquals(first, seenA[0].value)
        assertEquals(1_000L, seenA[0].updatedAtMs)
        assertTrue(seenA[0].refreshing)
        assertNull(seenA[0].refreshError)
        assertEquals(seenA, seenB)
        assertEquals(2, fake.calls["section:trending:1"])

        clock = 5_000L + CachingCatalogProvider.LIST_TTL_MS
        fake.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, seenA.size)
        assertNotSame(first, seenA[1].value)
        assertEquals(clock, seenA[1].updatedAtMs)
        assertTrue(!seenA[1].refreshing)
        assertNull(seenA[1].refreshError)
        assertEquals(seenA, seenB)
        assertEquals(2, fake.calls["section:trending:1"])

        jobA.cancel()
        jobB.cancel()
    }

    @Test
    fun `observeSection keeps previous value and separates refreshError when background refresh fails`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        clock = 100L
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.failNext = true

        val states = cache.observeSection("trending", 1).take(2).toList()
        assertEquals(first, states[0].value)
        assertTrue(states[0].refreshing)
        assertEquals(first, states[1].value)
        assertEquals(100L, states[1].updatedAtMs)
        assertTrue(!states[1].refreshing)
        assertEquals(CatalogError.Unreachable, states[1].refreshError)
    }

    @Test
    fun `invalidateSection invalidates only that key and triggers active observer refresh`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        clock = 100L
        cache.section("trending", 1)
        cache.section("popular", 1)

        val seen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val job = launch { cache.observeSection("trending", 1).collect(seen::add) }
        advanceUntilIdle()
        assertEquals(1, seen.size)
        assertEquals(1, fake.calls["section:trending:1"])

        clock = 200L
        cache.invalidateSection("trending", 1)
        advanceUntilIdle()

        assertEquals(2, fake.calls["section:trending:1"])
        assertEquals(200L, seen.last().updatedAtMs)
        // Other keys remain fresh hits.
        cache.section("popular", 1)
        assertEquals(1, fake.calls["section:popular:1"])
        job.cancel()
    }

    @Test
    fun `invalidateAll bumps generation and prevents late write from polluting new generation`() = runTest {
        val fake = Fake().apply { gate = CompletableDeferred() }
        val cache = cache(fake)
        val gen0 = async {
            try { cache.section("trending", 1) } catch (_: CancellationException) { null }
        }
        advanceUntilIdle()
        assertEquals(1, fake.calls["section:trending:1"])

        cache.invalidateAll()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(gen0.await())

        // The old generation did not write to the cache; a new read fetches fresh gen-1 data.
        fake.gate = null
        val gen1 = cache.section("trending", 1)
        assertEquals(2, fake.calls["section:trending:1"])
        assertEquals("1", gen1.items.single().id.value)
    }

    @Test
    fun `observeSection propagates CancellationException and preserves previous stale entry`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        clock = 100L
        val first = cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.nextFailure = CancellationException("Refresh cancelled")

        val seen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        try {
            cache.observeSection("trending", 1).collect(seen::add)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Stale value was emitted before cancellation; cancellation was not turned into refreshError.
            assertEquals(1, seen.size)
            assertEquals(first, seen[0].value)
            assertTrue(seen[0].refreshing)
        }

        // Previous stale entry is preserved for a subsequent offline read.
        fake.nextFailure = CatalogException(CatalogError.Timeout)
        val fallback = cache.section("trending", 1)
        assertEquals(first.copy(refreshError = CatalogError.Timeout), fallback)
    }

    @Test
    fun `observeSection with ReleaseWhenUnused cancels background refresh when last observer leaves`() = runTest {
        val fake = Fake()
        val cache = cache(fake)
        cache.section("trending", 1)
        clock += CachingCatalogProvider.LIST_TTL_MS
        fake.gate = CompletableDeferred()

        val job = launch {
            kotlinx.coroutines.withContext(ReleaseWhenUnused) {
                cache.observeSection("trending", 1).collect { }
            }
        }
        advanceUntilIdle()
        assertEquals(2, fake.calls["section:trending:1"])
        job.cancel()
        advanceUntilIdle()
        assertEquals(1, fake.interrupted)
    }

    @Test fun `cold details observer displays the card while optional collection is still loading`() = runTest {
        val fake = Fake(movieCollections = mapOf(movie to 77L), collectionParts = mapOf(77L to listOf(movie)))
        val gate = CompletableDeferred<Unit>()
        fake.collectionGate = gate
        val cached = cache(fake)
        val states = mutableListOf<CatalogEntryState<MediaDetails>>()
        val job = launch { cached.observeDetails(movie).take(3).toList(states) }
        runCurrent()
        assertEquals(2, states.size)
        assertTrue(states.last().refreshing)
        assertEquals(movie, states.last().value?.id)
        assertTrue(states.last().value!!.collection!!.parts.isEmpty())
        gate.complete(Unit)
        job.join()
        assertEquals(listOf(movie), states.last().value!!.collection!!.parts.map { it.id })
        assertTrue(!states.last().refreshing)
        assertEquals(1, fake.calls["details:${movie.key}"])
        assertEquals(1, fake.calls["collection:77"])
    }

    @Test
    fun `observeDetails and observeEpisodes invalidate only their own keys`() = runTest {
        val series = MediaId.tmdb(MediaType.SERIES, 42)
        val otherMovie = MediaId.tmdb(MediaType.MOVIE, 999)
        var epCalls = mutableMapOf<Int, Int>()
        val fake = object : CatalogProvider {
            val detailCalls = mutableMapOf<MediaId, Int>()
            override suspend fun details(id: MediaId): MediaDetails {
                detailCalls[id] = (detailCalls[id] ?: 0) + 1
                return MediaDetails(MediaSummary(id, "T${detailCalls[id]}", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList())
            }
            override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> {
                epCalls[season] = (epCalls[season] ?: 0) + 1
                return listOf(EpisodeSummary(EpisodeRef(series, season, 1), "S${season}E1#${epCalls[season]}", null, null, null, null))
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(fake, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), nowMs = { clock })
        cache.details(movie)
        cache.details(otherMovie)
        cache.episodes(series, 1)
        cache.episodes(series, 2)

        cache.invalidateDetails(movie)
        cache.invalidateEpisodes(series, 1)

        assertEquals("T2", cache.details(movie).summary.title)
        assertEquals("T1", cache.details(otherMovie).summary.title)
        assertEquals("S1E1#2", cache.episodes(series, 1).single().name)
        assertEquals("S2E1#1", cache.episodes(series, 2).single().name)
        assertEquals(2, fake.detailCalls[movie])
        assertEquals(1, fake.detailCalls[otherMovie])
        assertEquals(2, epCalls[1])
        assertEquals(1, epCalls[2])
    }

    @Test
    fun `active observer receives refresh completion timestamp and error triggered by another reader on the same key`() = runTest {
        var revision = 0
        var nextError: CatalogException? = null
        val delegate = object : CatalogProvider {
            override val searchSuggestionsSectionId = "trending"
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                nextError?.let { nextError = null; throw it }
                revision++
                return Page(
                    listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, revision.toLong()), "Rev-$revision", null, 2026, null, emptyList(), null, Artwork(null, null))),
                    page, 1,
                )
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(delegate, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), nowMs = { clock })

        clock = 100L
        cache.section("trending", 1)

        val trendingSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val trendingJob = launch { cache.observeSection("trending", 1).collect(trendingSeen::add) }
        advanceUntilIdle()
        assertEquals("Rev-1", trendingSeen.last().value?.items?.single()?.title)
        assertEquals(100L, trendingSeen.last().updatedAtMs)

        // TTL expires; suggestions observer refreshes the shared key to Rev-2.
        clock = 100L + CachingCatalogProvider.LIST_TTL_MS
        val suggestionsSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val suggestionsJob = launch { cache.observeSearchSuggestions(1).collect(suggestionsSeen::add) }
        advanceUntilIdle()

        assertEquals(2, revision)
        assertEquals("Rev-2", suggestionsSeen.last().value?.items?.single()?.title)
        assertEquals(clock, suggestionsSeen.last().updatedAtMs)
        assertEquals("Rev-2", trendingSeen.last().value?.items?.single()?.title)
        assertEquals(clock, trendingSeen.last().updatedAtMs)
        assertTrue(!trendingSeen.last().refreshing)
        assertNull(trendingSeen.last().refreshError)

        // TTL expires again; another reader fails with a transient error -> active observers share the error snapshot.
        clock += CachingCatalogProvider.LIST_TTL_MS
        nextError = CatalogException(CatalogError.Unreachable)
        val thirdSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val thirdJob = launch { cache.observeSearchSuggestions(1).collect(thirdSeen::add) }
        advanceUntilIdle()

        assertEquals(CatalogError.Unreachable, thirdSeen.last().refreshError)
        assertEquals(CatalogError.Unreachable, trendingSeen.last().refreshError)
        assertEquals(CatalogError.Unreachable, suggestionsSeen.last().refreshError)
        assertEquals("Rev-2", trendingSeen.last().value?.items?.single()?.title)
        assertTrue(!trendingSeen.last().refreshing)

        trendingJob.cancel()
        suggestionsJob.cancel()
        thirdJob.cancel()
    }

    @Test
    fun `generation guard rejects late write when invalidateAll runs after ensureActive before lock`() = runBlocking {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(executor.asCoroutineDispatcher() + SupervisorJob())
        try {
            val inLoad = java.util.concurrent.CountDownLatch(1)
            val releaseLoad = java.util.concurrent.CountDownLatch(1)
            var writerThread: Thread? = null
            var calls = 0
            val delegate = object : CatalogProvider {
                override suspend fun details(id: MediaId): MediaDetails = error("unused")
                override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                    val n = ++calls
                    if (n == 1) {
                        writerThread = Thread.currentThread()
                        inLoad.countDown()
                        releaseLoad.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    return Page(
                        listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, n.toLong()), "Rev-$n", null, 2026, null, emptyList(), null, Artwork(null, null))),
                        page, 1,
                    )
                }
                override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
            }
            val cache = CachingCatalogProvider(delegate, scope, nowMs = { clock })

            val firstRead = async(kotlinx.coroutines.Dispatchers.IO) {
                try { cache.section("trending", 1) } catch (_: CancellationException) { null }
            }
            assertTrue("delegate did not enter load", inLoad.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val thread = checkNotNull(writerThread)

            synchronized(cache.lock) {
                releaseLoad.countDown()
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.sleep(1)
                }
                assertEquals("writer thread must pass ensureActive and block on cache lock", Thread.State.BLOCKED, thread.state)
                cache.invalidateAll()
            }

            firstRead.await()
            val afterInvalidation = cache.section("trending", 1)
            assertEquals(2, calls)
            assertEquals("2", afterInvalidation.items.single().id.value)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun `active observer and refreshing reader agree on stale snapshot when entry is evicted from LRU before transient error`() = runTest {
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()
        var trendingCalls = 0
        val delegate = object : CatalogProvider {
            override val searchSuggestionsSectionId = "trending"
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                if (sectionId == "trending") {
                    val call = ++trendingCalls
                    if (call == 2) {
                        refreshStarted.complete(Unit)
                        finishRefresh.await()
                        throw CatalogException(CatalogError.Unreachable)
                    }
                    return Page(
                        listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, call.toLong()), "Rev-$call", null, 2026, null, emptyList(), null, Artwork(null, null))),
                        page, 1,
                    )
                }
                return Page(
                    listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, 99), "Other", null, 2026, null, emptyList(), null, Artwork(null, null))),
                    page, 1,
                )
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            maxEntries = 1,
            nowMs = { clock },
        )

        clock = 100L
        cache.section("trending", 1)

        val trendingSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val trendingJob = launch { cache.observeSection("trending", 1).collect(trendingSeen::add) }
        advanceUntilIdle()
        assertEquals("Rev-1", trendingSeen.last().value?.items?.single()?.title)
        assertEquals(100L, trendingSeen.last().updatedAtMs)

        // TTL expires; suggestions observer starts refreshing the shared key.
        clock = 100L + CachingCatalogProvider.LIST_TTL_MS
        val suggestionsSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val suggestionsJob = launch { cache.observeSearchSuggestions(1).collect(suggestionsSeen::add) }
        runCurrent()
        assertTrue("refresh must be in flight", refreshStarted.isCompleted)

        // Another section evicts trending from the 1-entry LRU while the refresh is still running.
        cache.section("other", 1)
        runCurrent()

        // Refresh fails with a transient error; both subscribers must receive the same stale snapshot.
        finishRefresh.complete(Unit)
        advanceUntilIdle()

        val expected = suggestionsSeen.last()
        val broadcast = trendingSeen.last()
        assertEquals("Rev-1", expected.value?.items?.single()?.title)
        assertEquals(100L, expected.updatedAtMs)
        assertEquals(CatalogError.Unreachable, expected.refreshError)
        assertEquals(expected, broadcast)

        trendingJob.cancel()
        suggestionsJob.cancel()
    }

    @Test
    fun `active observer does not receive deferred snapshot from invalidated generation after invalidateAll`() = runTest {
        var revision = 0
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                revision++
                return Page(
                    listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, revision.toLong()), "Rev-$revision", null, 2026, null, emptyList(), null, Artwork(null, null))),
                    page, 1,
                )
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            nowMs = { clock },
        )

        clock = 100L
        cache.section("trending", 1)

        // Observer runs on its own scheduler so we can deterministically run invalidateAll() before it resumes.
        val observerScheduler = kotlinx.coroutines.test.TestCoroutineScheduler()
        val observerScope = CoroutineScope(StandardTestDispatcher(observerScheduler) + SupervisorJob())
        val trendingSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val trendingJob = observerScope.launch {
            cache.observeSection("trending", 1).collect(trendingSeen::add)
        }
        try {
            observerScheduler.advanceUntilIdle()
            assertEquals(listOf("Rev-1"), trendingSeen.map { it.value?.items?.single()?.title })

            // TTL expires; a separate reader refreshes the key to Rev-2 in generation 0.
            clock = 100L + CachingCatalogProvider.LIST_TTL_MS
            val rev2 = cache.section("trending", 1)
            assertEquals("Rev-2", rev2.items.single().title)

            // Generation is invalidated before the observer resumes to process Rev-2.
            cache.invalidateAll()
            observerScheduler.advanceUntilIdle()

            assertEquals(
                "observer from invalidated generation must not receive deferred Rev-2",
                listOf("Rev-1"),
                trendingSeen.map { it.value?.items?.single()?.title },
            )
        } finally {
            trendingJob.cancel()
            observerScope.cancel()
        }
    }

    @Test
    fun `active observer does not receive already queued broadcast snapshot after invalidateAll`() = runTest {
        var revision = 0
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails = error("unused")
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                revision++
                return Page(
                    listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, revision.toLong()), "Rev-$revision", null, 2026, null, emptyList(), null, Artwork(null, null))),
                    page, 1,
                )
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            nowMs = { clock },
        )

        clock = 100L
        cache.section("trending", 1)

        val sawRev1 = CompletableDeferred<Unit>()
        val releaseCollector = CompletableDeferred<Unit>()
        val trendingSeen = mutableListOf<CatalogEntryState<Page<MediaSummary>>>()
        val trendingJob = launch {
            cache.observeSection("trending", 1).collect { state ->
                trendingSeen += state
                if (state.value?.items?.single()?.title == "Rev-1") {
                    sawRev1.complete(Unit)
                    releaseCollector.await()
                }
            }
        }
        runCurrent()
        assertTrue("collector must pause on Rev-1", sawRev1.isCompleted)

        // TTL expires; a separate reader refreshes to Rev-2 and pushes it into transformLatest's buffer while collector is paused.
        clock = 100L + CachingCatalogProvider.LIST_TTL_MS
        val rev2 = cache.section("trending", 1)
        assertEquals("Rev-2", rev2.items.single().title)
        runCurrent()

        // Invalidate the generation while Rev-2 is already buffered, then release the collector.
        cache.invalidateAll()
        releaseCollector.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            "observer must not receive buffered Rev-2 after invalidateAll",
            listOf("Rev-1"),
            trendingSeen.map { it.value?.items?.single()?.title },
        )

        trendingJob.cancel()
    }

    @Test
    fun `background loads do not evict foreground entries from LRU`() = runTest {
        var calls = 0
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails {
                calls++
                return MediaDetails(MediaSummary(id, "T-${id.value}", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList())
            }
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                calls++
                return Page(emptyList(), page, 1)
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            maxEntries = 3,
            nowMs = { clock },
        )

        // Fill 2 foreground entries (first screen sections).
        cache.section("trending", 1)
        cache.section("tv_on_air", 1)
        assertEquals(2, calls)

        // Heavy background traffic loads 5 different details: must never evict foreground sections.
        withContext(BackgroundCatalogLoad) {
            for (n in 1L..5L) {
                cache.details(MediaId.tmdb(MediaType.SERIES, n))
            }
        }
        assertEquals(7, calls)

        // Foreground sections must still be cached (0 new calls).
        cache.section("trending", 1)
        cache.section("tv_on_air", 1)
        assertEquals("foreground entries survived background flood", 7, calls)

        // Foreground hit promotes a background entry so later background loads cannot evict it either.
        cache.details(MediaId.tmdb(MediaType.SERIES, 5L))
        assertEquals("latest background entry fit in 3rd slot", 7, calls)
        withContext(BackgroundCatalogLoad) {
            cache.details(MediaId.tmdb(MediaType.SERIES, 6L))
            cache.details(MediaId.tmdb(MediaType.SERIES, 7L))
        }
        assertEquals(9, calls)
        cache.section("trending", 1)
        cache.section("tv_on_air", 1)
        cache.details(MediaId.tmdb(MediaType.SERIES, 5L))
        assertEquals("all 3 foreground entries survived full-LRU background flood", 9, calls)
    }

    @Test
    fun `background concurrency is bounded and yields to foreground without deadlock on promotion`() = runTest {
        var activeBg = 0
        var peakBg = 0
        val fgGate = CompletableDeferred<Unit>()
        val bgGates = (1L..4L).associateWith { CompletableDeferred<Unit>() }
        val started = mutableListOf<String>()
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails {
                val n = id.value.toLong()
                started += "bg-$n"
                activeBg++
                peakBg = maxOf(peakBg, activeBg)
                try {
                    bgGates.getValue(n).await()
                } finally {
                    activeBg--
                }
                return MediaDetails(MediaSummary(id, "S-$n", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList())
            }
            override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> {
                started += "fg-$sectionId"
                fgGate.await()
                return Page(emptyList(), page, 1)
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            maxBackgroundConcurrency = 2,
            nowMs = { clock },
        )

        // 1. Start a foreground request: background requests must wait while foreground is active.
        val fg = async { cache.section("trending", 1) }
        runCurrent()
        assertEquals(listOf("fg-trending"), started)

        val bg1 = async(BackgroundCatalogLoad) { cache.details(MediaId.tmdb(MediaType.SERIES, 1)) }
        val bg2 = async(BackgroundCatalogLoad) { cache.details(MediaId.tmdb(MediaType.SERIES, 2)) }
        val bg3 = async(BackgroundCatalogLoad) { cache.details(MediaId.tmdb(MediaType.SERIES, 3)) }
        runCurrent()
        assertEquals("background waits while foreground is active", listOf("fg-trending"), started)

        // 2. Foreground joins queued bg3: bg3 must be promoted immediately without waiting for fgGate!
        val fgJoin3 = async { cache.details(MediaId.tmdb(MediaType.SERIES, 3)) }
        runCurrent()
        assertTrue("promoted bg3 starts immediately", "bg-3" in started)
        bgGates.getValue(3L).complete(Unit)
        assertEquals("S-3", fgJoin3.await().summary.title)
        assertEquals("S-3", bg3.await().summary.title)

        // 3. Finish foreground: now bg1 and bg2 run, capped at maxBackgroundConcurrency = 2.
        val bg4 = async(BackgroundCatalogLoad) { cache.details(MediaId.tmdb(MediaType.SERIES, 4)) }
        fgGate.complete(Unit)
        fg.await()
        runCurrent()
        assertEquals("only 2 background loads run concurrently", 2, activeBg)
        assertEquals(2, peakBg)

        bgGates.getValue(1L).complete(Unit)
        bgGates.getValue(2L).complete(Unit)
        bgGates.getValue(4L).complete(Unit)
        assertEquals("S-1", bg1.await().summary.title)
        assertEquals("S-2", bg2.await().summary.title)
        assertEquals("S-4", bg4.await().summary.title)
    }

    @Test
    fun `nested details and collection under background load does not deadlock at concurrency 1`() = runTest {
        val movie = MediaId.tmdb(MediaType.MOVIE, 10)
        val delegate = object : DeferredCollectionCatalog {
            override suspend fun details(id: MediaId): MediaDetails = error("should use detailsWithoutCollection")
            override suspend fun detailsWithoutCollection(id: MediaId): MediaDetails =
                MediaDetails(MediaSummary(id, "M10", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList(),
                    collection = MediaCollection(55L, "Saga", emptyList()))
            override suspend fun collection(collectionId: Long): MediaCollection =
                MediaCollection(collectionId, "Saga", listOf(
                    MediaSummary(movie, "M10", null, 2020, null, emptyList(), null, Artwork(null, null)),
                ))
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            maxBackgroundConcurrency = 1,
            nowMs = { clock },
        )

        val d = withContext(BackgroundCatalogLoad) { cache.details(movie) }
        assertEquals(listOf(movie), d.collection?.parts?.map { it.id })
    }

    @Test
    fun `details with maxAgeMs reuses fresh entry refreshes expired and propagates errors without stale fallback`() = runTest {
        var rev = 0
        var fail = false
        val id = MediaId.tmdb(MediaType.SERIES, 7)
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails {
                if (fail) throw CatalogException(CatalogError.Unreachable)
                rev++
                return MediaDetails(MediaSummary(id, "Rev-$rev", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList())
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            nowMs = { clock },
        )
        val day = 24L * 60 * 60 * 1000

        clock = 1_000L
        assertEquals("Rev-1", cache.details(id).summary.title)

        // Within 24h: reuses cached Details without hitting delegate.
        clock = 1_000L + day / 2
        assertEquals("Rev-1", cache.details(id, maxAgeMs = day).summary.title)
        assertEquals(1, rev)

        // After 24h: expired for maxAgeMs -> must refresh; failure must throw (no stale fallback for Watch Next).
        clock = 1_000L + day + 1
        fail = true
        try {
            cache.details(id, maxAgeMs = day)
            fail("must throw CatalogException when expired and offline")
        } catch (e: CatalogException) {
            assertEquals(CatalogError.Unreachable, e.error)
        }

        // When network recovers: refreshes to Rev-2 and updates shared cache.
        fail = false
        assertEquals("Rev-2", cache.details(id, maxAgeMs = day).summary.title)
        assertEquals("Rev-2", cache.details(id).summary.title)
        assertEquals(2, rev)
    }

    @Test
    fun `peekOrJoinDetails returns null when absent and reuses cached or in-flight details`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val id = MediaId.tmdb(MediaType.MOVIE, 42)
        val delegate = object : CatalogProvider {
            override suspend fun details(id: MediaId): MediaDetails {
                calls++
                gate.await()
                return MediaDetails(MediaSummary(id, "M42", null, null, null, emptyList(), null, Artwork(null, null)),
                    null, null, null, null, emptyList(), emptyList())
            }
            override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 1)
        }
        val cache = CachingCatalogProvider(
            delegate,
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            nowMs = { clock },
        )

        // Absent -> null without calling delegate.
        assertNull(cache.peekOrJoinDetails(id))
        assertEquals(0, calls)

        // In-flight -> joins without starting a second call.
        val load = async { cache.details(id) }
        runCurrent()
        val joined = async { cache.peekOrJoinDetails(id) }
        runCurrent()
        gate.complete(Unit)
        assertEquals("M42", load.await().summary.title)
        assertEquals("M42", joined.await()?.summary?.title)
        assertEquals(1, calls)

        // Cached -> returns immediately with 0 calls.
        assertEquals("M42", cache.peekOrJoinDetails(id)?.summary?.title)
        assertEquals(1, calls)
    }
}

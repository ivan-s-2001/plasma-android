package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.recommendations.RecommendationEngine
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.core.model.recommendations.TitleActivity
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RecoCalculatorTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val today = LocalDate.of(2026, 11, 24)

    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun title(id: MediaId, genres: List<String> = listOf("Драма")) =
        MediaSummary(id, "t${id.value}", null, 2020, null, genres, Rating("TMDB", 7.0, 500), Artwork("p", "b"))
    private fun watched(n: Long) = TitleActivity(movie(n), finished = true, bestFraction = 1f, lastEventMs = now - n * day)
    private fun inputs(anchors: Int) = RecoInputs((1L..anchors).map(::watched), (1L..anchors).map(::movie).toSet())

    private class CountingSource(val answer: (MediaId) -> List<MediaSummary>) : RelatedTitlesSource {
        val calls = mutableListOf<MediaId>()
        override suspend fun related(id: MediaId): List<MediaSummary> { synchronized(calls) { calls += id }; return answer(id) }
    }

    private fun calculator(store: RecoStore, source: RelatedTitlesSource, genreCalls: MutableList<MediaId> = mutableListOf(), clock: () -> Long = { now }) =
        RecoCalculator(store, source, { id -> genreCalls += id; listOf("Драма") }, clock)

    private fun compute(c: RecoCalculator, input: RecoInputs, known: Map<MediaId, List<String>> = emptyMap(), previous: StoredReco? = null) =
        runBlocking { c.compute(input, known, previous, today, "sig") }

    private val related: (MediaId) -> List<MediaSummary> = { a -> (1L..6L).map { title(movie(1000 * a.value.toLong() + it)) } }

    @Test fun `cold cache never needs more than ten requests`() {
        val source = CountingSource(related)
        val genreCalls = mutableListOf<MediaId>()
        val outcome = compute(calculator(MemoryRecoStore(), source, genreCalls), inputs(8))
        assertTrue(outcome is RecoOutcome.Computed)
        // Eight anchors: eight related requests, and the genre lookups share what is left of the ten.
        assertEquals(8, source.calls.size)
        assertEquals(2, genreCalls.size)
        assertEquals(10, source.calls.size + genreCalls.size)
    }

    @Test fun `warm cache needs no request at all`() {
        val store = MemoryRecoStore()
        compute(calculator(store, CountingSource(related)), inputs(3))
        val source = CountingSource(related)
        val genreCalls = mutableListOf<MediaId>()
        val previous = (compute(calculator(store, CountingSource(related)), inputs(3)) as RecoOutcome.Computed).result
        val outcome = compute(calculator(store, source, genreCalls), inputs(3), previous = previous)
        assertTrue(outcome is RecoOutcome.Computed)
        assertTrue(source.calls.isEmpty())
        assertTrue(genreCalls.isEmpty())
    }

    @Test fun `answers are reused for a day and asked again after it`() {
        val store = MemoryRecoStore()
        compute(calculator(store, CountingSource(related)), inputs(2))
        val within = CountingSource(related)
        compute(calculator(store, within) { now + 23 * day / 24 }, inputs(2))
        assertTrue(within.calls.isEmpty())
        val after = CountingSource(related)
        compute(calculator(store, after) { now + day + 1 }, inputs(2))
        assertEquals(2, after.calls.size)
    }

    @Test fun `known genres cost no request`() {
        val genreCalls = mutableListOf<MediaId>()
        compute(calculator(MemoryRecoStore(), CountingSource(related), genreCalls), inputs(3), known = (1L..3L).associate { movie(it) to listOf("Драма") })
        assertTrue(genreCalls.isEmpty())
    }

    @Test fun `network failure keeps the previous result`() {
        val store = MemoryRecoStore()
        val previous = (compute(calculator(store, CountingSource(related)), inputs(2)) as RecoOutcome.Computed).result
        val failing = CountingSource { throw IOException("down") }
        // A day later the cache is stale, the network is down: the old result stays.
        val outcome = compute(calculator(store, failing) { now + 2 * day }, inputs(2), previous = previous)
        assertSame(RecoOutcome.KeepPrevious, outcome)
    }

    @Test fun `failure without any earlier result gives no row and no error`() {
        val outcome = compute(calculator(MemoryRecoStore(), CountingSource { throw IOException("down") }), inputs(2))
        assertSame(RecoOutcome.Nothing, outcome)
    }

    @Test fun `stale answer is better than none when the network is down`() {
        val store = MemoryRecoStore()
        compute(calculator(store, CountingSource(related)), inputs(2))
        val outcome = compute(calculator(store, CountingSource { throw IOException("down") }) { now + 2 * day }, inputs(2))
        assertTrue(outcome is RecoOutcome.Computed)
    }

    @Test fun `no profile means no result and no request`() {
        val source = CountingSource(related)
        val weak = RecoInputs(listOf(TitleActivity(movie(1), bestFraction = 0.1f, started = true, lastEventMs = now)), setOf(movie(1)))
        assertSame(RecoOutcome.Nothing, compute(calculator(MemoryRecoStore(), source), weak))
        assertTrue(source.calls.isEmpty())
    }

    @Test fun `result excludes what was seen and stores the pool with the row`() {
        val result = (compute(calculator(MemoryRecoStore(), CountingSource(related)), inputs(2)) as RecoOutcome.Computed).result
        val restored = result.toRecommendations()
        assertTrue(restored.shown.isNotEmpty())
        assertTrue(restored.shown.none { it.id == movie(1) || it.id == movie(2) })
        assertTrue(restored.pool.map { it.summary.id }.containsAll(restored.shown.map { it.id }))
        assertEquals(RecoCalculator.ALGORITHM_VERSION, result.version)
        // The stored form survives a JSON round trip.
        val again = RecoJson.decode(RecoJson.encode(result))!!.toRecommendations()
        assertEquals(restored.shown.map { it.id }, again.shown.map { it.id })
        assertEquals(restored.genreProfile, again.genreProfile)
    }

    @Test fun `old cache entries are pruned`() {
        val store = MemoryRecoStore()
        store.data["related:tmdb:movie:99:ru"] = "[]" to now - 8 * day
        compute(calculator(store, CountingSource(related)), inputs(1))
        assertNull(store.data["related:tmdb:movie:99:ru"])
    }

    @Test fun `profile threshold is the engine's`() {
        assertEquals(0.6, RecommendationEngine.PROFILE_THRESHOLD, 0.0)
    }

    @Test fun `anchors of one collection cost one related request and the row shows the first parts`() {
        val source = CountingSource { a -> (1L..6L).map { title(movie(1000 * a.value.toLong() + it)).copy(year = 2010 + it.toInt()) } }
        // Films 1–3 are one franchise; the candidates 1001..1006 of film 1 too.
        val collection: (MediaId) -> Long? = { if (it.value.toLong() in 1L..3L || it.value.toLong() in 1001L..1006L) 7L else null }
        val outcome = runBlocking { calculator(MemoryRecoStore(), source).compute(inputs(3), emptyMap(), null, today, "sig", collection) } as RecoOutcome.Computed
        assertEquals(listOf(movie(1)), source.calls)
        val shown = outcome.result.toRecommendations().shown.map { it.id.value.toLong() }
        // Of six parts of the franchise only the two earliest stay.
        assertEquals(listOf(1001L, 1002L), shown)
    }

    @Test fun `late related response from stale generation is not written to Room store`() {
        val store = MemoryRecoStore()
        var current = true
        val calc = RecoCalculator(
            store = store,
            source = RelatedTitlesSource { id ->
                current = false // configuration generation changed while request was in flight
                related(id)
            },
            genresOf = { listOf("Драма") },
            clock = { now },
            language = "ru",
            isCurrentGeneration = { current },
        )
        var cancelled = false
        try {
            compute(calc, inputs(1))
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue("stale generation must cancel before writing", cancelled)
        assertTrue("store must remain untouched on stale generation", store.data.isEmpty())
    }
}

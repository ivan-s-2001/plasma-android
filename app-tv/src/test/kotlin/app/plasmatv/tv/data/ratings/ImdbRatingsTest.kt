package app.plasmatv.tv.data.ratings

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ImdbRatingsTest {
    private val movie = MediaId.tmdb(MediaType.MOVIE, 157336)

    @Test fun parsesCinemeta() {
        assertEquals(8.7, parseCinemetaRating("""{"meta":{"id":"tt0816692","imdbRating":"8.7","moviedb_id":157336}}""")!!, 0.0)
        assertNull(parseCinemetaRating("""{"meta":{"imdbRating":"N/A"}}"""))
        assertNull(parseCinemetaRating("""{"meta":{"imdbRating":"11"}}"""))
        assertNull(parseCinemetaRating("""{"meta":{}}"""))
        assertNull(parseCinemetaRating("""{}"""))
        assertNull(parseCinemetaRating("not json"))
    }

    @Test fun oneRequestPerTitleAndTheValueIsShared() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val ratings = ImdbRatings({ _, id -> calls++; assertEquals("tt0816692", id); gate.await(); 8.7 }, backgroundScope)
        repeat(3) { ratings.request(movie) { "tt0816692" } }
        runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(1, calls)
        assertEquals(8.7, ratings.values.value[movie.key]!!, 0.0)
        ratings.request(movie) { "tt0816692" }; runCurrent()
        assertEquals("a known value is not asked again", 1, calls)
    }

    @Test fun missingAndFailedAreNotAskedRightAway() = runTest {
        var now = 0L
        var calls = 0
        var fail = true
        val ratings = ImdbRatings({ _, _ -> calls++; if (fail) throw java.io.IOException("down") else null }, backgroundScope, { now })
        ratings.request(movie) { "tt0816692" }; runCurrent()
        ratings.request(movie) { "tt0816692" }; runCurrent()
        assertEquals(1, calls)
        now += ImdbRatings.RETRY_MS
        fail = false
        ratings.request(movie) { "tt0816692" }; runCurrent()
        assertEquals(2, calls)
        assertTrue(ratings.values.value.isEmpty())
        now += ImdbRatings.RETRY_MS
        ratings.request(movie) { "tt0816692" }; runCurrent()
        assertEquals("no rating: wait the miss TTL, not the retry delay", 2, calls)
    }

    @Test fun noImdbIdMeansNoNetwork() = runTest {
        var calls = 0
        val ratings = ImdbRatings({ _, _ -> calls++; 5.0 }, backgroundScope)
        ratings.request(movie) { null }
        ratings.request(MediaId.tmdb(MediaType.SERIES, 2)) { "javascript:alert(1)" }
        runCurrent()
        assertEquals(0, calls)
    }
}

package app.plasmatv.tv.remote

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.tv.data.TorrServerTarget
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A60-6 FIX (F3): wiring of release inspection — [inspectReleaseWithFlights], extracted from
 * RemoteBackendImpl.inspectRelease so it is JVM-testable. Verifies single-flight is actually used:
 * parallel identical inspections of one torrent share a single load, a changed engine target starts a
 * new load instead of joining a stale one, and a locator without an infohash is read on its own
 * (never joined). The caller always receives the loaded value.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InspectReleaseWiringTest {
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val engineA = TorrServerTarget("http://a/")
    private val engineB = TorrServerTarget("http://b/")

    private fun source(infoHash: InfoHash? = hash) = SourceCandidate(
        ProviderId("test"), "release-1", "Movie", listOf("test"),
        if (infoHash != null) TorrentLocator.Magnet("magnet:?xt=urn:btih:${infoHash.hex}", infoHash)
        else TorrentLocator.TorrentFile(SecretUrl("https://example.invalid/dl"), null),
        null, null, null, null, Instant.EPOCH, null, null, emptySet(), null, null,
        emptyList(), emptyList(), emptySet(), emptySet(), null,
    )

    @Test fun parallelIdenticalInspectionsShareOneLoad() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val first = async { inspectReleaseWithFlights(flights, source(), "media", engineA) { loads++; gate.await(); "metadata" } }
        runCurrent()
        val second = async { inspectReleaseWithFlights(flights, source(), "media", engineA) { loads++; "metadata" } }
        runCurrent()
        gate.complete(Unit)
        assertEquals("metadata", first.await())
        assertEquals("metadata", second.await())
        assertEquals("parallel identical inspections must share one load", 1, loads)
    }

    @Test fun aChangedEngineStartsANewLoad() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        val first = async { inspectReleaseWithFlights(flights, source(), "media", engineA) { loads++; "a" } }
        val second = async { inspectReleaseWithFlights(flights, source(), "media", engineB) { loads++; "b" } }
        assertEquals("a", first.await())
        assertEquals("b", second.await())
        assertEquals("a different engine must not join the first load", 2, loads)
    }

    @Test fun aLocatorWithoutInfoHashIsReadOnItsOwn() = runTest {
        val flights = InspectionFlights(backgroundScope)
        var loads = 0
        val first = async { inspectReleaseWithFlights(flights, source(null), "media", engineA) { loads++; "a" } }
        val second = async { inspectReleaseWithFlights(flights, source(null), "media", engineA) { loads++; "b" } }
        assertEquals("a", first.await())
        assertEquals("b", second.await())
        assertEquals("a locator without infohash is never joined", 2, loads)
    }
}
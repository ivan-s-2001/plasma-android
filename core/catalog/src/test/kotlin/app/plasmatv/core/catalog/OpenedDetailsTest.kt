package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OpenedDetailsTest {
    private fun details(id: MediaId, title: String = "Title") = MediaDetails(
        MediaSummary(id, title, null, null, null, emptyList(), null, Artwork(null, null)),
        null, null, null, null, emptyList(), emptyList())

    @Test fun baseIsImmediatelyVisibleBeforeOptionalNetworkCompletes() = runBlocking {
        val id = MediaId.tmdb(MediaType.MOVIE, 1)
        val base = details(id)
        val requested = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        val seen = CompletableDeferred<MediaDetails>()
        val updated = base.copy(studios = listOf("Studio"))
        val finished = async {
            flowOf(CatalogEntryState(value = base))
                .enrichOpenedDetails(id, enrich = { requested.complete(Unit); complete.await(); updated })
                .onEach { if (!seen.isCompleted) seen.complete(it.value!!) }.toList()
        }
        assertEquals(base, seen.await())
        requested.await()
        assertFalse(finished.isCompleted)
        complete.complete(Unit)
        assertEquals(listOf(base, updated), finished.await().map { it.value })
    }

    @Test fun optionalFailureKeepsBaseAndSeriesNeverUsesFallback() = runBlocking {
        val id = MediaId.tmdb(MediaType.SERIES, 1)
        val base = details(id)
        val seen = flowOf(CatalogEntryState(value = base))
            .enrichOpenedDetails(id, enrich = { throw CatalogException(CatalogError.Unauthorized) }).toList()
        assertEquals(listOf(base), seen.map { it.value })
        val error = CatalogEntryState<MediaDetails>(refreshError = CatalogError.Unreachable)
        assertEquals(listOf(error), flowOf(error).enrichOpenedDetails(id,
            enrich = { it }, fallback = { error("Series cannot use fallback") }).toList())
    }

    @Test fun movieFallbackKeepsRequestedIdentityAndTransientStatus() = runBlocking {
        val id = MediaId.tmdb(MediaType.MOVIE, 1)
        val base = details(id)
        val error = CatalogEntryState<MediaDetails>(refreshError = CatalogError.Unreachable)
        val seen = flowOf(error).enrichOpenedDetails(id, enrich = { it }, fallback = { base }).single()
        assertEquals(base, seen.value)
        assertEquals(CatalogError.Unreachable, seen.refreshError)
        assertEquals(error, flowOf(error).enrichOpenedDetails(id, enrich = { it },
            fallback = { details(MediaId.tmdb(MediaType.MOVIE, 2)) }).single())
    }
}

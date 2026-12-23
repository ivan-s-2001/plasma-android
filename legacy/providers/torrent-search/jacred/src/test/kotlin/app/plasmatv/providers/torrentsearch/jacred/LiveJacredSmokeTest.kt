package app.plasmatv.providers.torrentsearch.jacred

import app.plasmatv.core.torrentsearch.SearchEndpointConfig

import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.ReleaseKind
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchQuery
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Hits a real JacRed instance. Skipped unless `PLASMA_LIVE_JACRED_URL` is set, e.g.
 * `PLASMA_LIVE_JACRED_URL=https://jac-red.ru/ ./gradlew :providers:torrent-search:jacred:test --tests '*Live*'`.
 * Asserts structure only: live results change over time.
 */
class LiveJacredSmokeTest {
    private val baseUrl = System.getenv("PLASMA_LIVE_JACRED_URL")?.takeIf { it.isNotBlank() }

    private fun provider() = JacredSearchAdapters(OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build(), kotlinx.coroutines.Dispatchers.IO)
        .create(SearchEndpointConfig(ProviderId("live"), baseUrl!!.toHttpUrl()))

    @Test
    fun `probe and search movie and series`() = runBlocking {
        assumeTrue("PLASMA_LIVE_JACRED_URL not set", baseUrl != null)
        val p = provider()
        assertTrue(p.probe() is SearchProbeResult.Ok)

        val movies = p.search(TorrentSearchQuery("Интерстеллар", "Interstellar", 2014, TorrentSearchQuery.Kind.MOVIE))
        assertTrue(movies.isNotEmpty())
        assertEquals(movies.size, movies.map { it.sourceId }.toSet().size)
        assertTrue(movies.all { it.infoHash != null })

        val series = p.search(TorrentSearchQuery("Во все тяжкие", "Breaking Bad", 2008, TorrentSearchQuery.Kind.SERIES))
        assertTrue(series.any { ReleaseKind.SERIES in it.kinds && it.seasons.isNotEmpty() })

        println("live: movies=${movies.size} series=${series.size} " +
            "dv=${movies.count { app.plasmatv.core.model.source.DynamicRange.DOLBY_VISION in it.dynamicRange }} " +
            "noResolution=${movies.count { it.resolution == null }}")
    }

    @Test
    fun `search all seven built in JacRed servers`() = runBlocking {
        assumeTrue("PLASMA_LIVE_JACRED_URL not set", baseUrl != null)
        val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
        val query = TorrentSearchQuery("Интерстеллар", "Interstellar", 2014, TorrentSearchQuery.Kind.MOVIE)
        val successful = BuiltinSearchServers.all.count { server ->
            val provider = JacredSearchAdapters(client, kotlinx.coroutines.Dispatchers.IO)
                .create(SearchEndpointConfig(ProviderId(server.id.value), server.baseUrl.toHttpUrl()))
            val started = System.nanoTime()
            fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            try {
                val items = provider.search(query)
                println("${server.name}: ${elapsed()} ms, ${items.size} results")
                true
            } catch (e: TorrentSearchException) {
                println("${server.name}: ${elapsed()} ms, ${e.error::class.simpleName}")
                false
            }
        }
        assertTrue("No built-in server returned a search response", successful > 0)
    }
}

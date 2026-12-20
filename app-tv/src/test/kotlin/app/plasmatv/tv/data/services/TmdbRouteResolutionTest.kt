package app.plasmatv.tv.data.services

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.providers.catalog.tmdb.TmdbCatalogProvider
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.TmdbCustomSource
import app.plasmatv.tv.data.TmdbKind
import app.plasmatv.tv.data.TmdbSources
import app.plasmatv.tv.data.tmdbConfigFrom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 206: the settings card must finish «Проверяем…» without catalog requests. The resolver walks the
 * current candidates with the app's own race (AUTO) or probes the single host (DIRECT/CHOSEN), the
 * winner lands in the state the card observes, and the key never reaches an image host.
 */
class TmdbRouteResolutionTest {
    private val okBody = """{"images":{"base_url":"https://images.example/t/p/"}}"""

    @Test fun `auto enumeration finds the first answering host`() = runBlocking {
        MockWebServer().use { mock ->
            mock.start()
            mock.enqueue(MockResponse.Builder().code(200).body(okBody).build())
            val candidates = listOf("https://127.0.0.1:1/3/".toHttpUrl(), mock.url("/3/"))
            val winner = TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.DATA, candidates, failover = true,
                credential = "key", timeoutMs = 5_000)
            assertEquals(mock.url("/3/"), winner)
            assertEquals(1, mock.requestCount)
        }
    }

    @Test fun `direct mode probes only its single host`() = runBlocking {
        MockWebServer().use { chosen ->
            MockWebServer().use { other ->
                chosen.start(); other.start()
                chosen.enqueue(MockResponse.Builder().code(200).body(okBody).build())
                val winner = TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.DATA,
                    listOf(chosen.url("/3/"), other.url("/3/")), failover = false, credential = "key", timeoutMs = 5_000)
                assertEquals(chosen.url("/3/"), winner)
                assertEquals(1, chosen.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun `a hanging host ends the check within the timeout`() = runBlocking {
        MockWebServer().use { hanging ->
            hanging.start() // no response enqueued: the probe never answers
            val started = System.nanoTime()
            val single = TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.DATA, listOf(hanging.url("/3/")),
                failover = false, credential = "key", timeoutMs = 500)
            assertNull(single)
            val raced = TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.DATA, listOf(hanging.url("/3/")),
                failover = true, credential = "key", timeoutMs = 500)
            assertNull(raced)
            assertTrue("the timeout bounds the check", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
        }
    }

    @Test fun `cancellation propagates out of the resolver`() = runBlocking {
        MockWebServer().use { hanging ->
            hanging.start()
            var caught: Throwable? = null
            val job = launch {
                try {
                    TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.DATA, listOf(hanging.url("/3/")),
                        failover = true, credential = "key", timeoutMs = 10_000)
                } catch (e: Throwable) { caught = e }
            }
            delay(300)
            job.cancelAndJoin()
            assertTrue("leaving the screen must kill the probe, not swallow it", caught is CancellationException)
        }
    }

    @Test fun `the image probe never carries the key`() = runBlocking {
        MockWebServer().use { images ->
            images.start()
            images.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").build())
            val winner = TmdbRouteResolver.resolve(OkHttpClient(), TmdbKind.IMAGE, listOf(images.url("/t/p/")),
                failover = false, credential = "secretkey", timeoutMs = 5_000)
            assertEquals(images.url("/t/p/"), winner)
            val request = checkNotNull(images.takeRequest(5, TimeUnit.SECONDS))
            assertNull(request.url.queryParameter("api_key"))
            assertNull(request.headers["Authorization"])
        }
    }

    @Test fun `a cancelled probe surfaces cancellation, not Down`() = runBlocking {
        MockWebServer().use { hanging ->
            hanging.start() // no response: the probe stays in flight
            var caught: Throwable? = null
            val job = launch {
                try { TmdbProxyChecks.probe(OkHttpClient(), hanging.url("/3/"), "key") } catch (e: Throwable) { caught = e }
            }
            delay(300)
            job.cancelAndJoin()
            assertTrue("cancellation must not be swallowed as Down", caught is CancellationException)
        }
    }

    @Test fun `any probe failure ends the check with Down`() = runBlocking {
        val throwing = OkHttpClient.Builder().addInterceptor { throw IllegalStateException("boom") }.build()
        val base = "https://host.example/3/".toHttpUrl()
        assertEquals(ServerStatus.Down, TmdbProxyChecks.probe(throwing, base, "key"))
        assertEquals(ServerStatus.Down, TmdbProxyChecks.probeImage(throwing, "https://images.example/t/p/".toHttpUrl()))
    }

    @Test fun `a recreated routing state does not discard the observed image route`() {
        val config = TmdbSources()
        val candidates = listOf(TmdbConfig.DEFAULT_IMAGE)
        val first = TmdbImageRouting(candidates, candidates, failover = true, sources = config, generation = 0)
        val recreated = first.copy(generation = 1) // the same configuration, a new object
        val observed: Pair<TmdbImageRouting, okhttp3.HttpUrl>? = first to TmdbConfig.DEFAULT_IMAGE
        assertEquals(TmdbConfig.DEFAULT_IMAGE, tmdbImageRouteFrom(observed, recreated, config))
    }

    @Test fun `a changed configuration discards the stale observation`() {
        val candidates = listOf(TmdbConfig.DEFAULT_IMAGE)
        val changed = TmdbSources(mode = TmdbSourceMode.DIRECT)
        val old = TmdbImageRouting(candidates, candidates, failover = true, sources = TmdbSources(), generation = 0)
        val current = old.copy(sources = changed, generation = 1)
        val observed: Pair<TmdbImageRouting, okhttp3.HttpUrl>? = old to TmdbConfig.DEFAULT_IMAGE
        assertNull(tmdbImageRouteFrom(observed, current, changed))
    }

    @Test fun `the probed route lands in the state the card observes`() = runBlocking {
        val provider = TmdbCatalogProvider(TmdbConfig("key"), OkHttpClient())
        assertNull(provider.lastRequestedRoute.value)
        provider.recordProbedRoute(TmdbConfig.DEFAULT_API)
        assertEquals(TmdbConfig.DEFAULT_API, provider.lastRequestedRoute.value)
        val routing = TmdbImageRouting(listOf(TmdbConfig.DEFAULT_IMAGE), listOf(TmdbConfig.DEFAULT_IMAGE),
            failover = true, sources = TmdbSources())
        val images = TmdbImageFailover(OkHttpClient()) { routing }
        assertNull(images.lastRequestedRoute.value)
        images.recordProbedRoute(routing, TmdbConfig.DEFAULT_IMAGE)
        assertEquals(routing to TmdbConfig.DEFAULT_IMAGE, images.lastRequestedRoute.value)
    }

    private fun settings(mode: TmdbSourceMode, custom: List<TmdbCustomSource> = emptyList(),
                         selected: Map<TmdbKind, String> = emptyMap(), manifest: ServiceManifest? = null) =
        AppSettings("key", "tmdb", emptyMap(), "", "", "", "").copy(
            tmdbSources = TmdbSources(mode = mode, customSources = custom, selectedByKind = selected),
            serviceManifest = manifest)

    @Test fun `the mode decides the hosts the card probes`() {
        val manifest = ServiceManifest(0, listOf(ManifestHost("m", "https://mirror.example/3/")),
            listOf(ManifestHost("mi", "https://img-mirror.example/t/p/")), emptyList())
        val custom = listOf(
            TmdbCustomSource("own:d", TmdbKind.DATA, "https://custom.example/3/"),
            TmdbCustomSource("own:i", TmdbKind.IMAGE, "https://custom-img.example/t/p/"))
        val auto = tmdbConfigFrom(settings(TmdbSourceMode.AUTO, custom, emptyMap(), manifest), "key")
        assertEquals(listOf("https://custom.example/3/", "https://mirror.example/3/"),
            auto.apiCandidates.map { it.toString() })
        assertEquals(listOf("https://custom-img.example/t/p/", "https://img-mirror.example/t/p/"),
            auto.imageCandidates.map { it.toString() })
        val bare = tmdbConfigFrom(settings(TmdbSourceMode.AUTO), "key")
        assertEquals(listOf(TmdbConfig.DEFAULT_API), bare.apiCandidates)
        assertEquals(listOf(TmdbConfig.DEFAULT_IMAGE), bare.imageCandidates)
        val direct = tmdbConfigFrom(settings(TmdbSourceMode.DIRECT, emptyList(), emptyMap(), manifest), "key")
        assertEquals(listOf(TmdbConfig.DEFAULT_API), direct.apiCandidates)
        assertEquals(listOf(TmdbConfig.DEFAULT_IMAGE), direct.imageCandidates)
        val chosen = tmdbConfigFrom(settings(TmdbSourceMode.CHOSEN, custom,
            mapOf(TmdbKind.DATA to "own:d", TmdbKind.IMAGE to "own:i"), manifest), "key")
        assertEquals(listOf("https://custom.example/3/"), chosen.apiCandidates.map { it.toString() })
        assertEquals(listOf("https://custom-img.example/t/p/"), chosen.imageCandidates.map { it.toString() })
    }
}

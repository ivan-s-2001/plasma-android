package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.torrentsearch.SearchEndpointConfig

import app.plasmatv.core.torrentsearch.*

import app.plasmatv.core.model.source.*
import app.plasmatv.core.network.NetworkCounters
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CoordinatorCancellationTest {
    private val query = TorrentSearchQuery("Test media")
    private class Runtime : SearchRuntimeStore {
        var state = SearchRuntimeState()
        override suspend fun read() = state
        override suspend fun update(transform: (SearchRuntimeState) -> SearchRuntimeState) {
            state = transform(state)
        }
    }

    @Test fun `search metrics omit the text and key sent to Jackett`() = runBlocking {
        MockWebServer().use { mock ->
            mock.start()
            mock.enqueue(MockResponse.Builder().code(503).build())
            val secret = "fixture-credential"
            val search = TorrentSearchQuery("fixture private search")
            val server = BuiltinSearchServers.all.first()
            val config = SearchEndpointConfig(ProviderId(server.id.value), mock.url("/"), secret)
            val provider = JackettJsonSearchProvider(config, OkHttpClient(), PeersAreLeechers)
            val coordinator = DefaultSearchCoordinator({ listOf(SearchEndpoint(server, provider, provider::probe)) },
                Runtime(), { true }, requestScope = this)
            val logs = mutableListOf<String>()
            val counters = NetworkCounters.shared
            val oldLog = counters.log
            counters.log = { logs.add(it) }
            try {
                assertTrue(coordinator.search(search, SearchMode.Pinned(server.id)).last() is SearchState.PinnedFailed)
                val sent = checkNotNull(mock.takeRequest(5, TimeUnit.SECONDS))
                assertEquals(search.title, sent.url.queryParameter("Query"))
                assertEquals(secret, sent.url.queryParameter("apikey"))
                assertTrue(logs.single().matches(Regex("torrent_search error [0-9]+ms")))
            } finally {
                counters.log = oldLog
            }
        }
    }

    @Test fun `cancelling collection aborts started OkHttp calls and never opens another request`() = runTest {
        MockWebServer().use { mock ->
            mock.start()
            repeat(3) {
                mock.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            }
            val calls = LinkedBlockingQueue<Call>()
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { calls.offer(call) }
            }).build()
            val endpoints = BuiltinSearchServers.all.take(3).map { server ->
                val provider = JackettJsonSearchProvider(
                    SearchEndpointConfig(ProviderId(server.id.value), mock.url("/")), client, PeersAreLeechers)
                SearchEndpoint(server, provider, provider::probe)
            }
            val coordinator = DefaultSearchCoordinator({ endpoints }, Runtime(), { true },
                { testScheduler.currentTime }, { testScheduler.currentTime }, backgroundScope)
            val search = async { coordinator.search(query, SearchMode.Auto).collect() }
            runCurrent()
            assertNotNull(mock.takeRequest(5, TimeUnit.SECONDS))
            advanceTimeBy(4_000)
            runCurrent()
            assertNotNull(mock.takeRequest(5, TimeUnit.SECONDS))
            search.cancelAndJoin()
            advanceTimeBy(30_000)
            repeat(2) { assertTrue(calls.poll()?.isCanceled() == true) }
            assertEquals(2, mock.requestCount)
        }
    }

}

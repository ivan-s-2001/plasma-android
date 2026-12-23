package app.plasmatv.tv.remote

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.engine.torrserver.TorrServerConfig
import app.plasmatv.engine.torrserver.TorrServerEngine
import app.plasmatv.tv.playback.TorrentSessionHolder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A60-6 (пункт 1, замер): «телефон открывает раздачу из двух вкладок одновременно» — два параллельных
 * запроса file одной раздачи к TorrServer. До single-flight каждый запрос заново берёт lease и опрашивает
 * metadata; после — параллельные запросы присоединяются к одному обещанию. Счётчик — HTTP-действия фейка.
 */
class ReleaseInspectionMeasurementTest {
    private val infoHash = "08ada5a7a6183aae1e09d831df6748d566095a10"

    private class FakeTorrServer {
        val infoHash = "08ada5a7a6183aae1e09d831df6748d566095a10"
        val actions = ConcurrentLinkedQueue<String>()
        val metadataGets = AtomicInteger(0)
        @Volatile var metadataReady = false
        private val server = MockWebServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine: TorrServerEngine
        val sessions: TorrentSessionHolder

        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body?.utf8().orEmpty()
                    val action = if (body.isNotBlank())
                        Json.parseToJsonElement(body).jsonObject["action"]?.jsonPrimitive?.content else null
                    if (action != null) actions += action
                    return when (action) {
                        "list" -> json(200, "[]")
                        "add" -> json(200, "{}")
                        "drop" -> json(200, "{}")
                        "get" -> {
                            metadataGets.incrementAndGet()
                            json(200, if (metadataReady) fullTorrent() else emptyTorrent())
                        }
                        else -> json(400, "{}")
                    }
                }
            }
            server.start()
            engine = TorrServerEngine(TorrServerConfig(server.url("/")), OkHttpClient(),
                Dispatchers.IO, pollInterval = 200.milliseconds)
            sessions = TorrentSessionHolder(scope)
        }

        private fun json(code: Int, body: String) =
            MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

        private fun emptyTorrent() =
            """{"hash":"$infoHash","name":"infohash:$infoHash","stat":1,"file_stats":[]}"""

        private fun fullTorrent() =
            """{"hash":"$infoHash","name":"Sintel","stat":3,"file_stats":[{"id":1,"path":"Sintel.mkv","length":129302391}]}"""

        fun close() { server.close(); scope.cancel() }

        /** One phone `releases.files` inspection: lease, metadata wait, drop — mirrors RemoteBackendImpl. */
        suspend fun inspectOnce(infoHash: String): TorrentMetadata {
            val locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:$infoHash", InfoHash.parse(infoHash)!!)
            var owned: TorrentSession? = null
            try {
                owned = sessions.inspect(engine, locator)
                currentCoroutineContext().ensureActive()
                return owned.awaitMetadata(60.seconds)
            } finally {
                owned?.let { sessions.release(it).join() }
            }
        }
    }

    private suspend fun measure(singleFlight: Boolean): Pair<Int, Int> {
        val fake = FakeTorrServer()
        val flights = InspectionFlights(fake.scope)
        // Without single-flight two independent inspections each poll metadata; with it they share one.
        val firstPolls = if (singleFlight) 1 else 2
        try {
            kotlinx.coroutines.coroutineScope {
                val a = async { request(fake, flights, singleFlight) }
                val b = async { request(fake, flights, singleFlight) }
                withTimeout(30.seconds) { while (fake.metadataGets.get() < firstPolls) delay(5) }
                fake.metadataReady = true
                a.await(); b.await()
            }
            return fake.actions.size to fake.metadataGets.get()
        } finally {
            fake.close()
        }
    }

    private suspend fun request(fake: FakeTorrServer, flights: InspectionFlights, singleFlight: Boolean): TorrentMetadata {
        val work: suspend () -> TorrentMetadata = { fake.inspectOnce(fake.infoHash) }
        return if (singleFlight) flights.await("release") { work() } else work()
    }

    @Test fun twoTabsOpeningTheSameReleaseInspectOnce() = runBlocking {
        val (beforeTotal, beforeGets) = measure(singleFlight = false)
        val (afterTotal, afterGets) = measure(singleFlight = true)
        assertTrue("metadata polling must drop: before=$beforeGets after=$afterGets", afterGets < beforeGets)
        assertTrue("total TorrServer requests must drop: before=$beforeTotal after=$afterTotal", afterTotal < beforeTotal)
    }
}
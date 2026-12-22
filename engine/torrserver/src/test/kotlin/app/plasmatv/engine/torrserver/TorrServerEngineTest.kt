package app.plasmatv.engine.torrserver

import app.plasmatv.core.model.source.FetchedTorrent
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentFileFetcher
import app.plasmatv.core.model.source.TorrentMetainfo
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.core.model.torrent.TorrentFileId
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class TorrServerEngineTest {
    private val sintelHash = "08ada5a7a6183aae1e09d831df6748d566095a10"
    private val elephantsHash = "336b21fe1a888afb8afd48beef0f104b21a9b6a9"
    private val newHash = "24eb63979aa7260815d2e1f6f74c8439aadbb482"

    private lateinit var server: MockWebServer
    private val actions = ConcurrentLinkedQueue<String>()
    private val authHeaders = ConcurrentLinkedQueue<String>()
    private val uploads = ConcurrentLinkedQueue<String>()

    /** Responses per action; `get` may be a sequence (last one repeats). */
    private var listBody = fixture("list.json")
    private var getBodies: MutableList<Pair<Int, String>> = mutableListOf(200 to fixture("get-multi-file.json"))
    private var addCode = 200
    private var forcedCode: Int? = null
    private var echoBody = "MatriX.152"

    @Test fun `session namespace represents the server endpoint`() {
        val client = OkHttpClient()
        fun namespace(url: String) =
            TorrServerEngine(TorrServerConfig(url.toHttpUrl()), client).sessionNamespace
        assertEquals(namespace("http://localhost:8090/proxy"), namespace("http://localhost:8090/proxy/"))
        assertFalse(namespace("http://localhost:8090/proxy") == namespace("http://localhost:8090/other"))
        assertFalse(namespace("http://localhost:8090/proxy") == namespace("http://localhost:8091/proxy"))
    }

    private fun fixture(name: String) =
        requireNotNull(javaClass.classLoader.getResource("fixtures/torrserver/$name")).readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                request.headers["Authorization"]?.let(authHeaders::add)
                forcedCode?.let { return MockResponse.Builder().code(it).build() }
                if (request.url.encodedPath.endsWith("/echo")) return text(200, echoBody)
                if (request.url.encodedPath.endsWith("/torrent/upload")) {
                    uploads += request.body?.utf8().orEmpty()
                    return json(200, fixture("add.json"))
                }
                val body = request.body?.utf8().orEmpty()
                val action = Json.parseToJsonElement(body).jsonObject["action"]!!.jsonPrimitive.content
                actions += action
                return when (action) {
                    "list" -> json(200, listBody)
                    "add" -> json(addCode, if (addCode == 200) fixture("add.json") else "bad link")
                    "get" -> {
                        val (code, b) = if (getBodies.size > 1) getBodies.removeAt(0) else getBodies[0]
                        json(code, b)
                    }
                    "drop" -> json(200, "")
                    else -> json(400, "")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun text(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    private fun engine(user: String? = null, prefix: String = "/", fetcher: TorrentFileFetcher? = null) = TorrServerEngine(
        TorrServerConfig(server.url(prefix), user, user?.let { "pw" }),
        OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
        Dispatchers.IO,
        pollInterval = 20.milliseconds,
        torrentFiles = fetcher,
    )

    private val torrentBytes = "d4:infod6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee".toByteArray(Charsets.ISO_8859_1)
    private val fileLocator = TorrentLocator.TorrentFile(SecretUrl("https://jackett.example.invalid/dl?apikey=FIXTURE_API_KEY"), null)

    @Test
    fun `torrent file is uploaded without save and dropped on close`() = runBlocking {
        val metainfo = TorrentMetainfo.parse(torrentBytes)!!
        val session = engine(fetcher = { FetchedTorrent.Metainfo(metainfo) }).open(fileLocator)
        assertEquals(metainfo.infoHash, session.infoHash)
        assertEquals(1, uploads.size)
        assertTrue(uploads.first().contains("filename=\"${metainfo.infoHash.hex}.torrent\""))
        assertFalse(uploads.first().contains("name=\"save\""))
        assertFalse(actions.contains("add"))
        session.close()
        assertEquals(listOf("list", "drop"), actions.toList())
    }

    @Test
    fun `torrent link redirecting to a magnet is added as magnet, existing torrent untouched`() = runBlocking {
        val session = engine(fetcher = { FetchedTorrent.Redirect(magnet(newHash)) }).open(fileLocator)
        assertEquals(newHash, session.infoHash.hex)
        assertEquals(listOf("list", "add"), actions.toList())
        assertTrue(uploads.isEmpty())
        actions.clear()
        // Already active on the server (elephants in list.json): never added nor dropped.
        engine(fetcher = { FetchedTorrent.Redirect(magnet(elephantsHash)) }).open(fileLocator).close()
        assertFalse(actions.contains("add"))
        assertFalse(actions.contains("drop"))
    }

    @Test
    fun `unreachable torrent link is rejected`() = runBlocking {
        val error = expectError {
            engine(fetcher = { throw TorrentSearchException(TorrentSearchError.Unauthorized(403)) }).open(fileLocator)
        }
        assertEquals(TorrentEngineError.Rejected, error)
        assertTrue(actions.isEmpty())
    }

    private fun magnet(hash: String) = TorrentLocator.Magnet("magnet:?xt=urn:btih:$hash", InfoHash.parse(hash)!!)

    private suspend fun expectError(block: suspend () -> Unit): TorrentEngineError {
        try {
            block()
        } catch (e: TorrentEngineException) {
            return e.error
        }
        fail("expected TorrentEngineException")
        error("unreachable")
    }

    @Test fun restoreOnlyOnceAfterConfirmedServerLoss() = runBlocking {
        listBody = "[]"
        val body = fixture("get-multi-file.json").replace(sintelHash, newHash)
        getBodies = mutableListOf(200 to body, 404 to "", 200 to body, 404 to "")
        val session = engine().open(magnet(newHash))
        session.awaitMetadata(5.seconds)
        session.stats()
        assertEquals(TorrentEngineError.SessionClosed, expectError { session.stats() })
        assertEquals(listOf("list", "add", "get", "get", "list", "add", "get", "get"), actions.toList())
        session.close()
    }

    @Test
    fun `new torrent is added without saving to db and dropped on close`() = runBlocking {
        val session = engine().open(magnet(newHash))
        assertEquals(listOf("list", "add"), actions.toList())
        val addBody = server.takeRequest().let { server.takeRequest() }.body!!.utf8()
        assertTrue(addBody.contains("\"save_to_db\":false"))
        assertTrue(addBody.contains(newHash))

        session.close()
        session.close() // idempotent
        assertEquals(listOf("list", "add", "drop"), actions.toList())
    }

    @Test
    fun `torrent stored only in server db is not re-added and only deactivated on close`() = runBlocking {
        val session = engine().open(magnet(sintelHash)) // stat 5 in list.json
        session.close()
        assertEquals(listOf("list", "drop"), actions.toList())
    }

    @Test
    fun `torrent active on the server is left untouched on close`() = runBlocking {
        val session = engine().open(magnet(elephantsHash)) // stat 3 in list.json
        session.close()
        assertEquals(listOf("list"), actions.toList())
    }

    @Test
    fun `metadata is polled until files appear and keeps engine ids`() = runBlocking {
        getBodies = mutableListOf(
            200 to fixture("get-getting-info.json").replace(newHash, sintelHash),
            200 to fixture("get-getting-info.json").replace(newHash, sintelHash),
            200 to fixture("get-multi-file.json"),
        )
        val meta = engine().open(magnet(sintelHash)).awaitMetadata(5.seconds)
        assertEquals(11, meta.files.size)
        assertEquals("Sintel", meta.name)
        assertEquals(listOf(TorrentFileId(6)), meta.videoFiles.map { it.id })
        assertEquals("Sintel/Sintel.mp4", meta.videoFiles.single().path)
        assertEquals(3, actions.count { it == "get" })
    }

    @Test
    fun `placeholder name before metadata is not exposed`() = runBlocking {
        getBodies = mutableListOf(200 to fixture("get-no-video.json"))
        val meta = engine().open(magnet("832de964bd23bc899bdb057795abc29eaa7d992a")).awaitMetadata(1.seconds)
        assertTrue(meta.videoFiles.isEmpty())
        assertEquals(1, meta.files.size)
    }

    @Test
    fun `metadata timeout keeps session open`() = runBlocking {
        getBodies = mutableListOf(200 to fixture("get-getting-info.json"))
        val session = engine().open(magnet(newHash))
        assertEquals(TorrentEngineError.MetadataTimeout, expectError { session.awaitMetadata(150.milliseconds) })
        session.close()
        assertEquals("drop", actions.last())
    }

    @Test
    fun `torrent removed externally while waiting`() = runBlocking {
        getBodies = mutableListOf(404 to "")
        val session = engine().open(magnet(newHash))
        assertEquals(TorrentEngineError.SessionClosed, expectError { session.awaitMetadata(1.seconds) })
    }

    @Test
    fun `prepare builds stream url for a known file and rejects unknown ids`() = runBlocking {
        val session = engine(prefix = "/ts/").open(magnet(sintelHash))
        session.awaitMetadata(1.seconds)
        val handle = session.prepare(TorrentFileId(6))
        val url = handle.uri.toHttpUrl()
        assertEquals("/ts/stream/Sintel.mp4", url.encodedPath)
        assertEquals(sintelHash, url.queryParameter("link"))
        assertEquals("6", url.queryParameter("index"))
        assertTrue("play" in url.queryParameterNames)
        assertEquals(129241752L, handle.sizeBytes)
        assertEquals("video/mp4", handle.mimeType)
        assertTrue(handle.requestHeaders.isEmpty())

        val getsBefore = actions.count { it == "get" }
        assertEquals(TorrentEngineError.FileNotFound(TorrentFileId(99)), expectError { session.prepare(TorrentFileId(99)) })
        assertEquals(getsBefore, actions.count { it == "get" })
    }

    @Test
    fun `prepare without metadata fails instead of streaming a guessed file`() = runBlocking {
        getBodies = mutableListOf(200 to fixture("get-getting-info.json"))
        val session = engine().open(magnet(newHash))
        assertEquals(TorrentEngineError.FileNotFound(TorrentFileId(1)), expectError { session.prepare(TorrentFileId(1)) })
    }

    @Test
    fun `basic auth is sent on api calls and in stream headers`() = runBlocking {
        val session = engine(user = "tv").open(magnet(sintelHash))
        session.awaitMetadata(1.seconds)
        val handle = session.prepare(TorrentFileId(6))
        assertEquals("Basic dHY6cHc=", handle.requestHeaders["Authorization"])
        assertTrue(authHeaders.isNotEmpty() && authHeaders.all { it == "Basic dHY6cHc=" })
        assertFalse(handle.toString().contains("dHY6cHc"))
        assertFalse(TorrServerConfig(server.url("/"), "tv", "pw").toString().contains("pw"))
    }

    @Test
    fun `http failures map to typed errors`() = runBlocking {
        forcedCode = 401
        assertEquals(TorrentEngineError.Unauthorized(401), expectError { engine().open(magnet(newHash)) })
        forcedCode = 500
        assertEquals(TorrentEngineError.HttpError(500), expectError { engine().open(magnet(newHash)) })
        forcedCode = null
        addCode = 400
        assertEquals(TorrentEngineError.Rejected, expectError { engine().open(magnet(newHash)) })
        listBody = "<html>"
        assertTrue(expectError { engine().open(magnet(newHash)) } is TorrentEngineError.InvalidResponse)
    }

    @Test
    fun `credentialed torrent file locator is unsupported and makes no request`() = runBlocking {
        val locator = TorrentLocator.TorrentFile(SecretUrl("https://jackett.example.invalid/dl?apikey=FIXTURE_API_KEY"), null)
        assertEquals(TorrentEngineError.UnsupportedLocator, expectError { engine().open(locator) })
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `operations after close fail`() = runBlocking {
        val session = engine().open(magnet(sintelHash))
        session.close()
        assertEquals(TorrentEngineError.SessionClosed, expectError { session.stats() })
        assertEquals(TorrentEngineError.SessionClosed, expectError { session.awaitMetadata(1.seconds) })
    }

    @Test
    fun `cancelling metadata wait stops polling promptly`() = runBlocking {
        getBodies = mutableListOf(200 to fixture("get-getting-info.json"))
        val session = engine().open(magnet(newHash))
        val job = async(Dispatchers.IO) { session.awaitMetadata(30.seconds) }
        delay(100)
        job.cancel()
        try {
            job.await()
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        val gets = actions.count { it == "get" }
        delay(150)
        assertEquals(gets, actions.count { it == "get" })
    }

    @Test
    fun `probe returns server version and unreachable server is typed`() = runBlocking {
        assertEquals("MatriX.152", engine().probe())
        val url = server.url("/")
        server.close()
        val dead = TorrServerEngine(TorrServerConfig(url), OkHttpClient())
        assertEquals(TorrentEngineError.Unreachable, expectError { dead.probe() })
    }

    @Test
    fun `non MatriX servers are reported as unsupported`() = runBlocking {
        echoBody = "MatriX.136 (MonoServer 1.0.35)"
        assertEquals("MatriX.136 (MonoServer 1.0.35)", engine().probe())
        echoBody = "Silo.1.0"
        assertEquals(TorrentEngineError.UnsupportedVersion("Silo.1.0"), expectError { engine().probe() })
    }

    @Test
    fun `stats map state and peers`() = runBlocking {
        getBodies = mutableListOf(200 to fixture("get-single-file.json"))
        val stats = engine().open(magnet(elephantsHash)).stats()
        assertEquals(app.plasmatv.core.model.torrent.TorrentState.WORKING, stats.state)
        assertEquals(1, stats.connectedSeeders)
        assertEquals(2474632L, stats.preloadedBytes)
        assertNull(stats.downloadSpeedBytesPerSecond)
    }
}

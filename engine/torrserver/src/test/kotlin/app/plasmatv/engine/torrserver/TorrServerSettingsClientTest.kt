package app.plasmatv.engine.torrserver

import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class TorrServerSettingsClientTest {
    private lateinit var server: MockWebServer

    /** Requests seen by the server, in order. */
    private val requestBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val requestMethods = CopyOnWriteArrayList<String>()
    private val requestPaths = CopyOnWriteArrayList<String>()
    private val authHeaders = ConcurrentLinkedQueue<String>()

    /** Response settings for `POST /settings`. */
    private var settingsBody = fixture("settings-get.json")
    private var settingsCode = 200

    /**
     * When set, runs on the dispatcher thread right after the request is recorded (the
     * cancellation test uses it to signal arrival and to hold the response in flight).
     */
    @Volatile
    private var onRequestRecorded: (() -> Unit)? = null

    private fun fixture(name: String) =
        requireNotNull(javaClass.classLoader.getResource("fixtures/torrserver/$name")).readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                request.headers["Authorization"]?.let(authHeaders::add)
                requestMethods += request.method
                requestPaths += request.url.encodedPath
                requestBodies += request.body?.utf8().orEmpty()
                onRequestRecorded?.invoke()
                return MockResponse.Builder()
                    .code(settingsCode)
                    .addHeader("Content-Type", "application/json")
                    .body(settingsBody)
                    .build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun client(user: String? = null) = TorrServerSettingsClient(
        TorrServerConfig(server.url("/"), user, user?.let { "pw" }),
        OkHttpClient(),
        Dispatchers.IO,
    )

    @Test
    fun `get parses a real MatriX response into typed fields and keeps unknown ones`() = runBlocking {
        val settings = client().get()
        // Every typed value in the fixture differs from the model default, so this proves the
        // values are parsed from the response and not taken from defaults (review P2).
        assertEquals(33554432L, settings.cacheSizeBytes)
        assertEquals(42, settings.preloadCachePercent)
        assertEquals(90, settings.readerReadAheadPercent)
        assertEquals(true, settings.useDisk)
        assertEquals("/storage/torrserver", settings.torrentsSavePath)
        assertEquals(true, settings.removeCacheOnDrop)
        assertEquals(40, settings.connectionsLimit)
        assertEquals(512, settings.downloadRateLimitKbs)
        assertEquals(256, settings.uploadRateLimitKbs)
        assertEquals(true, settings.disableUpload)
        assertEquals(2, settings.retrackersMode)
        // Fields the model does not type are kept in the hidden raw JSON.
        val raw = requireNotNull(settings.raw)
        assertEquals("PlasmaTV", raw["FriendlyName"]!!.jsonPrimitive.content)
        assertEquals("https://api.themoviedb.org", raw["TMDBSettings"]!!.jsonObject["APIURL"]!!.jsonPrimitive.content)
    }

    @Test
    fun `get request body asks for the settings`() = runBlocking {
        client().get()
        val body = Json.parseToJsonElement(requestBodies.single()).jsonObject
        assertEquals("get", body["action"]!!.jsonPrimitive.content)
        assertFalse("sets" in body)
        assertEquals(1, requestBodies.size)
    }

    @Test
    fun `every call is a POST to the settings path`() = runBlocking {
        val client = client()
        val settings = client.get()
        client.set(settings.copy(connectionsLimit = 30))
        client.resetToDefaults()
        // The TorrServer API has a single endpoint; a wrong method or path would 404 in
        // production but silently pass a body-only check (review P2).
        assertEquals(4, requestMethods.size)
        assertTrue("methods: $requestMethods", requestMethods.all { it == "POST" })
        assertEquals(List(4) { "/settings" }, requestPaths)
    }

    @Test
    fun `set round-trips unknown fields unchanged and overwrites only the changed ones`() = runBlocking {
        val client = client()
        val settings = client.get()
        requestBodies.clear()
        client.set(settings.copy(connectionsLimit = 99, downloadRateLimitKbs = 1024))
        val body = Json.parseToJsonElement(requestBodies.single()).jsonObject
        assertEquals("set", body["action"]!!.jsonPrimitive.content)
        val sets = body["sets"]!!.jsonObject
        assertEquals(99, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
        assertEquals(1024, sets["DownloadRateLimit"]!!.jsonPrimitive.content.toInt())
        // Untouched typed fields keep their parsed values, unknown fields pass through unchanged.
        assertEquals(33554432L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
        assertEquals("PlasmaTV", sets["FriendlyName"]!!.jsonPrimitive.content)
        assertEquals("https://api.themoviedb.org", sets["TMDBSettings"]!!.jsonObject["APIURL"]!!.jsonPrimitive.content)
        assertEquals(requireNotNull(settings.raw).size, sets.size)
    }

    @Test
    fun `set and def request bodies carry the action and the full sets object`() = runBlocking {
        val client = client()
        val settings = client.get()
        client.set(settings.copy(readerReadAheadPercent = 40))
        // After def the server state differs from the pre-reset one: resetToDefaults must return
        // the response of its own get, not the settings fetched before the reset (review P2).
        settingsBody = fixture("settings-def.json")
        val defResult = client.resetToDefaults()
        val setBody = Json.parseToJsonElement(requestBodies[1]).jsonObject
        assertEquals("set", setBody["action"]!!.jsonPrimitive.content)
        assertEquals(40, setBody["sets"]!!.jsonObject["ReaderReadAHead"]!!.jsonPrimitive.content.toInt())
        assertEquals(requireNotNull(settings.raw).size, setBody["sets"]!!.jsonObject.size)
        val defBody = Json.parseToJsonElement(requestBodies[2]).jsonObject
        assertEquals("def", defBody["action"]!!.jsonPrimitive.content)
        assertFalse("sets" in defBody)
        // The returned model matches the second get response (settings-def.json), not the first.
        assertEquals(16777216L, defResult.cacheSizeBytes)
        assertEquals("/storage/defaults", defResult.torrentsSavePath)
        assertEquals(30, defResult.connectionsLimit)
        assertEquals(false, defResult.disableUpload)
        assertEquals(listOf("get", "set", "def", "get"), requestBodies.map { it.actionOf() })
    }

    private fun String.actionOf(): String = Json.parseToJsonElement(this).jsonObject["action"]!!.jsonPrimitive.content

    @Test
    fun `fields the server omitted stay out of set unless the user changes them`() = runBlocking {
        settingsBody = """{"PreloadCache": 30}""" // partial answer: CacheSize and others missing
        val client = client()
        val settings = client.get()
        assertEquals(TorrServerSettings.DEFAULT_CACHE_SIZE_BYTES, settings.cacheSizeBytes)
        requestBodies.clear()
        client.set(settings.copy()) // nothing changed: the omitted field is not written back
        var sets = Json.parseToJsonElement(requestBodies.single()).jsonObject["sets"]!!.jsonObject
        assertFalse("CacheSize" in sets)
        assertEquals(30, sets["PreloadCache"]!!.jsonPrimitive.content.toInt())
        client.set(settings.copy(cacheSizeBytes = 128L * 1024 * 1024))
        sets = Json.parseToJsonElement(requestBodies.last()).jsonObject["sets"]!!.jsonObject
        assertEquals(134217728L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
    }

    @Test
    fun `a field changed and changed back is not written`() = runBlocking {
        settingsBody = """{"PreloadCache": 30}""" // RemoveCacheOnDrop absent: default false
        val client = client()
        val settings = client.get()
        requestBodies.clear()
        // Toggled on and off across the copy chain: the final value equals the server state,
        // so nothing but the untouched PreloadCache may be written (review PILOT-Q1 P3).
        client.set(settings.copy(removeCacheOnDrop = true).copy(removeCacheOnDrop = false))
        var sets = Json.parseToJsonElement(requestBodies.single()).jsonObject["sets"]!!.jsonObject
        assertEquals(setOf("PreloadCache"), sets.keys)
        assertFalse("RemoveCacheOnDrop" in sets)
        // A field actually changed still goes through the same chain.
        client.set(settings.copy(removeCacheOnDrop = true).copy(removeCacheOnDrop = false, useDisk = !settings.useDisk))
        sets = Json.parseToJsonElement(requestBodies.last()).jsonObject["sets"]!!.jsonObject
        assertEquals(setOf("PreloadCache", "UseDisk"), sets.keys)
    }

    @Test
    fun `a field changed to its default value is still written because the server state differs`() = runBlocking {
        val client = client()
        val settings = client.get() // the fixture carries 32 MB; the model default is 64 MB
        assertEquals(33554432L, settings.cacheSizeBytes)
        requestBodies.clear()
        // The edit lands exactly on the model default. Comparing with the default instead of the
        // server snapshot would drop the field and keep the old 32 MB on the server silently
        // (review REV-PQ1 P2-6, mutation 9): the write must carry the new value.
        client.set(settings.copy(cacheSizeBytes = TorrServerSettings.DEFAULT_CACHE_SIZE_BYTES))
        val sets = Json.parseToJsonElement(requestBodies.single()).jsonObject["sets"]!!.jsonObject
        assertEquals(67108864L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
        assertEquals(requireNotNull(settings.raw).size, sets.size) // the full object, nothing dropped
    }

    @Test
    fun `invalid values fail validation before any request is sent`() = runBlocking {
        val client = client()
        val settings = client.get()
        val before = server.requestCount
        val invalid = listOf(
            settings.copy(preloadCachePercent = 101),
            settings.copy(readerReadAheadPercent = 101),
            settings.copy(cacheSizeBytes = -1),
            settings.copy(connectionsLimit = -1),
            settings.copy(downloadRateLimitKbs = -1),
            settings.copy(uploadRateLimitKbs = -1),
        )
        for (bad in invalid) {
            try {
                client.set(bad)
                fail("expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(before, server.requestCount)
        // Boundary values 0 and 100 pass and are sent.
        client.set(settings.copy(preloadCachePercent = 0, readerReadAheadPercent = 100))
        assertEquals(before + 1, server.requestCount)
    }

    @Test
    fun `set refuses a model without a server snapshot before any request`() = runBlocking {
        val client = client()
        val before = server.requestCount
        // Built without get(): even after copy() it carries no snapshot. The server applies the
        // whole object, so writing a partial one could wipe live settings (review P1).
        val forged = TorrServerSettings(cacheSizeBytes = 42).copy(useDisk = true)
        try {
            client.set(forged)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(before, server.requestCount)
        // A model from get() carries the snapshot and is written.
        val settings = client.get()
        client.set(settings.copy(useDisk = !settings.useDisk))
        assertEquals(before + 2, server.requestCount)
    }

    @Test
    fun `http and parse failures map to typed errors`() = runBlocking {
        val client = client()
        val settings = client.get()
        settingsCode = 401
        assertEquals(TorrentEngineError.Unauthorized(401), expectError { client.get() })
        assertEquals(TorrentEngineError.Unauthorized(401), expectError { client.resetToDefaults() })
        assertEquals(TorrentEngineError.Unauthorized(401), expectError { client.set(settings) })
        settingsCode = 500
        assertEquals(TorrentEngineError.HttpError(500), expectError { client.get() })
        assertEquals(TorrentEngineError.HttpError(500), expectError { client.set(settings) })
        settingsCode = 200
        settingsBody = "<html>not json</html>"
        assertTrue(expectError { client.get() } is TorrentEngineError.InvalidResponse)
        settingsBody = ""
        assertTrue(expectError { client.get() } is TorrentEngineError.InvalidResponse)
    }

    @Test
    fun `parse errors keep no fragment of the response in the exception chain`() = runBlocking {
        val marker = "SECRET-TMDB-KEY-MARKER"
        // Truncated JSON with a secret-like marker: the parse error message quotes the whole
        // input, so the original exception must not be kept anywhere in the chain.
        settingsBody = "{\"TMDBSettings\": {\"APIKey\": \"$marker\""
        val exception = try {
            client().get()
            fail("expected TorrentEngineException")
            error("unreachable")
        } catch (e: TorrentEngineException) {
            e
        }
        // stackTraceToString() prints the whole chain (cause and suppressed); no fragment of
        // the response may appear anywhere in it.
        val chain = exception.stackTraceToString()
        assertFalse(chain.contains(marker))
        assertFalse(chain.contains("APIKey"))
    }

    private suspend fun expectError(block: suspend () -> Unit): TorrentEngineError {
        try {
            block()
        } catch (e: TorrentEngineException) {
            return e.error
        }
        fail("expected TorrentEngineException")
        error("unreachable")
    }

    @Test
    fun `cancelling during a request surfaces as CancellationException`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Signal when the request reaches the server, then hold the response so the call is
        // still in flight when it is cancelled (no timing delays).
        onRequestRecorded = {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        var result: TorrServerSettings? = null
        var failure: Throwable? = null
        val job = launch(Dispatchers.IO) {
            try {
                result = client().get() // the outcome is fixed inside the calling coroutine
            } catch (e: Throwable) {
                failure = e
            }
        }
        try {
            assertTrue("the request did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
        } finally {
            release.countDown()
            onRequestRecorded = null
        }
        assertTrue("expected CancellationException, got $failure", failure is CancellationException)
        assertNull("a cancelled get() must not return settings", result)
    }

    @Test
    fun `basic auth is sent like the engine and credentials stay out of strings`() = runBlocking {
        client("tv").get()
        assertEquals("Basic dHY6cHc=", authHeaders.single())
        assertFalse(TorrServerConfig(server.url("/"), "tv", "pw").toString().contains("pw"))
        val settings = client().get()
        val text = settings.toString()
        assertFalse(text.contains("PlasmaTV")) // hidden raw JSON is not printed
        assertFalse(text.contains("TMDBSettings"))
        assertFalse(text.contains("pw"))
    }
}
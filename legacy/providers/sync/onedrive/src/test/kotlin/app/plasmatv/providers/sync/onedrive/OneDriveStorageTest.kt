package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class OneDriveStorageTest {
    private class Token(var value: String = "access-1") : AccessToken {
        val rejections = mutableListOf<Boolean>()
        var next = "access-2"
        override suspend fun current() = value
        override suspend fun rejected(token: String, terminal: Boolean): Boolean {
            rejections += terminal
            if (!terminal) value = next
            return !terminal
        }
    }
    private class Fixture(val server: MockWebServer, val graph: FakeGraph) {
        val token = Token()
        val waits = mutableListOf<Long>()
        var now = 0L
        val throttle = Throttle { now }
        fun storage(wait: suspend (Long) -> Unit = { waits += it; now += it }) =
            OneDriveStorage(OkHttpClient(), token, throttle, api = graph.api, wait = wait)
        val objects get() = storage().objects("plasma-test")
    }
    private fun graph(block: suspend CoroutineScope.(Fixture) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val graph = FakeGraph(server)
            server.dispatcher = graph
            block(Fixture(server, graph))
        }
    }
    private suspend fun error(block: suspend () -> Unit): SyncError = try {
        block(); throw AssertionError("expected a failure")
    } catch (e: SyncFailure) { e.reason }

    @Test fun lostUploadIsRetriedAtTheSameAddressAndChecksTheStoredBytes() = graph { f ->
        val storage = f.objects
        storage.put("warmup", byteArrayOf(0))
        for (corrupt in listOf(false, true)) {
            f.graph.requests.clear()
            f.graph.loseNextUpload = true
            f.graph.corruptLostUpload = corrupt
            val bytes = byteArrayOf(7)
            if (corrupt) {
                assertEquals(SyncError.INVALID_DATA, error { storage.put("publication", bytes) })
            } else {
                val id = storage.put("publication", bytes)
                assertArrayEquals(bytes, storage.get(id))
            }
            val uploads = f.graph.requests.filter { it.method == "PUT" }
            assertEquals(2, uploads.size)
            assertEquals(uploads[0].url.encodedPath, uploads[1].url.encodedPath)
            val lookup = f.graph.requests.single { it.method == "GET" && it.url.pathSegments.last().endsWith(".json") }
            assertEquals(uploads.first().url.pathSegments[6].removeSuffix(":"), lookup.url.pathSegments.last())
        }
    }

    @Test fun b2VerifiesTheSameNumberAfterALostUploadResponse() = graph { f ->
        val address = Address("favorites", "movie")
        val stamp = Stamp(1, "owner")
        val section = Stamp(Long.MIN_VALUE, "")
        val event = Event("event", "", address, section, stamp, value = kotlinx.serialization.json.JsonPrimitive("movie"))
        val record = CloudRegister(address, section, stamp, event)
        var verified = CloudWriterState()
        val port = object : CloudRegisterPort {
            override suspend fun merge(records: Collection<CloudRegister>) = Unit
            override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>) = listOf(record)
            override suspend fun writer() = verified
            override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long): Long {
                assertEquals(expected, verified)
                verified = verified.copy(reserved = maxOf(verified.reserved, visibleNumber) + 1)
                return verified.reserved
            }
            override suspend fun verify(expectedNumber: Long, state: CloudWriterState) {
                assertEquals(expectedNumber, verified.reserved)
                verified = state
            }
        }
        f.graph.loseNextUpload = true
        val objects = f.objects
        assertEquals(1, CloudPublications("group", "owner", objects, port).exchange().uploaded)
        assertEquals(1L, verified.verified)
        val file = objects.listNamed().single()
        assertEquals("tv-owner-1-full", ObjectFiles.logicalName(file.name))
        assertEquals(listOf(record), CloudFileWire.read(objects, file.id).records)
    }

    @Test fun checkedUploadRejectsDifferentDownloadedBytes() = graph { f ->
        var downloads = 0
        f.graph.intercept = { request ->
            if (request.url.pathSegments.first() == "download") {
                downloads++
                reply("wrong bytes")
            } else null
        }
        assertEquals(SyncError.INVALID_DATA, error {
            CloudFileWire.putChecked(f.objects, "tv-owner-1-full", byteArrayOf(7))
        })
        assertEquals(1, downloads)
    }

    @Test fun objectsLiveInTheAppFolderAndAreNeverOverwritten() = graph { f ->
        f.storage().prepare()
        assertTrue(f.objects.list().isEmpty())
        val first = f.objects.put("generation", byteArrayOf(0, 1, -1))
        val second = f.objects.put("generation", byteArrayOf(2))
        assertNotEquals(first, second)
        assertEquals(listOf(first, second), f.objects.list())
        assertArrayEquals(byteArrayOf(0, 1, -1), f.objects.get(first))
        assertEquals(2, f.graph.folders.getValue("plasma-test").map { it.name }.distinct().size)
        val upload = f.graph.requests.first { it.method == "PUT" }
        assertTrue(upload.url.encodedPath, upload.url.encodedPath.startsWith("/v1.0/me/drive/special/approot:/plasma-test/generation_"))
        assertTrue(upload.url.encodedPath.endsWith(".json:/content"))
        assertTrue(f.graph.requests.filter { it.url.pathSegments.first() == "v1.0" }.all { it.headers["Authorization"] == "Bearer access-1" })
        // The preauthenticated download link never receives the token.
        assertNull(f.graph.requests.last { it.url.pathSegments.first() == "download" }.headers["Authorization"])
    }

    @Test fun listingFollowsEveryNextLinkAndOrdersByCreationTime() = graph { f ->
        val ids = (1..5).map { f.objects.put("n$it", byteArrayOf(it.toByte())) }
        f.graph.requests.clear()
        assertEquals(ids, f.objects.list())
        assertEquals(3, f.graph.requests.size)
        assertEquals(listOf(null, "2", "4"), f.graph.requests.map { it.url.queryParameter("\$skiptoken") })
        assertEquals("200", f.graph.requests.first().url.queryParameter("\$top"))
    }

    @Test fun foreignOrRepeatingNextLinksAndForeignFilesAreNotTrusted() = graph { f ->
        fun page(next: String?, extra: String = "") =
            reply("""{"value":[$extra]${next?.let { ""","@odata.nextLink":"$it"""" }.orEmpty()}}""")
        f.graph.intercept = { page("https://example.com/v1.0/steal") }
        assertEquals(SyncError.INVALID_DATA, error { f.objects.list() })
        assertEquals(1, f.graph.requests.size)
        f.graph.intercept = { page(it.url.toString()) }
        assertEquals(SyncError.INVALID_DATA, error { f.objects.list() })
        // Something the user dropped into the folder, and a subfolder.
        f.graph.intercept = { page(null, """{"id":"A!1","name":"photo.jpg","createdDateTime":"2026-01-01T00:00:00Z","file":{}},
            {"id":"A!2","name":"x.json","createdDateTime":"2026-01-01T00:00:00Z","folder":{}}""") }
        assertTrue(f.objects.list().isEmpty())
        f.graph.intercept = { page(null, """{"id":"../../x","name":"x_00000000-0000-0000-0000-000000000000.json","createdDateTime":"2026-01-01T00:00:00Z","file":{}}""") }
        assertEquals(SyncError.INVALID_DATA, error { f.objects.list() })
    }

    @Test fun aJsonTheUserDroppedIntoTheFolderIsNotAnObject() = graph { f ->
        val ours = f.objects.put("generation", byteArrayOf(1))
        f.graph.folders.getValue("plasma-test").let { files ->
            listOf("notes.json", "generation_copy.json", "x_00000000-0000-0000-0000-000000000000 (1).json").forEachIndexed { i, name ->
                files += FakeGraph.Item("FOREIGN!$i", name, java.time.Instant.EPOCH, "{}".toByteArray())
            }
        }
        assertEquals(listOf(ours), f.objects.list())
    }

    @Test fun emptyIsConfirmedOnlyByAMissingFolderWhileTheAppFolderAnswers() = graph { f ->
        assertTrue(f.objects.list().isEmpty())
        assertEquals(listOf("children", "approot"), f.graph.requests.map { it.url.pathSegments.last() })
        // OneDrive not provisioned: never an empty storage that may be overwritten.
        f.graph.intercept = { reply(code = 404) }
        assertEquals(SyncError.AUTHORIZATION, error { f.objects.list() })
        // A listing that breaks off half way is not a short list.
        f.graph.intercept = { null }
        repeat(3) { f.objects.put("n$it", byteArrayOf(1)) }
        f.graph.intercept = { request -> reply(code = 404).takeIf { request.url.queryParameter("\$skiptoken") != null } }
        assertEquals(SyncError.BOOTSTRAP_REQUIRED, error { f.objects.list() })
    }

    @Test fun missingNamespaceFolderIsCreatedOnceOnUpload() = graph { f ->
        var refuse = true
        f.graph.intercept = { request -> reply(code = 404).takeIf { request.method == "PUT" && refuse.also { refuse = false } } }
        val id = f.objects.put("name", byteArrayOf(7))
        assertEquals(listOf("PUT", "GET", "POST", "PUT"), f.graph.requests.map { it.method })
        assertEquals(listOf(id), f.objects.list())
        assertTrue(f.graph.requests[2].body!!.utf8().contains("\"@microsoft.graph.conflictBehavior\":\"fail\""))
    }

    @Test fun unauthorizedRefreshesOnceThenGivesUp() = graph { f ->
        f.graph.acceptedToken = "access-2"
        f.storage().prepare()
        assertEquals(listOf(false), f.token.rejections)
        assertEquals(listOf("Bearer access-1", "Bearer access-2"), f.graph.requests.map { it.headers["Authorization"] })
        f.graph.acceptedToken = "never"
        f.token.rejections.clear(); f.graph.requests.clear()
        assertEquals(SyncError.AUTHORIZATION, error { f.storage().prepare() })
        assertEquals(listOf(false, true), f.token.rejections)
        assertEquals(2, f.graph.requests.size)
    }

    @Test fun shortRetryAfterIsWaitedOutAndRepeatsTheSameRequest() = graph { f ->
        for (status in listOf(429, 503)) {
            var left = 2
            f.waits.clear(); f.graph.requests.clear()
            f.graph.intercept = { reply(code = status, headers = arrayOf("Retry-After" to "3")).takeIf { left-- > 0 } }
            f.storage().prepare()
            assertEquals(listOf(3000L, 3000L), f.waits)
            assertEquals(3, f.graph.requests.size)
        }
        // The service keeps refusing: no endless loop.
        f.waits.clear(); f.graph.requests.clear()
        f.graph.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "1")) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        assertEquals(3, f.graph.requests.size)
    }

    @Test fun longRetryAfterStopsAllRequestsUntilItEnds() = graph { f ->
        f.graph.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "120")) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        assertTrue(f.waits.isEmpty())
        f.graph.intercept = { null }
        f.now = 99_999
        assertEquals(SyncError.QUOTA, error { f.storage().objects("plasma-test").list() })
        assertEquals("a paused storage sends nothing", 1, f.graph.requests.size)
        assertTrue(f.waits.isEmpty())
        // Once little is left the request waits for the end and goes out.
        f.now = 119_000
        f.storage().prepare()
        assertEquals(listOf(1000L), f.waits)
        assertEquals(2, f.graph.requests.size)
    }

    @Test fun cancelledShortPauseStillHoldsTheNextRequest() = graph { f ->
        f.graph.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "10")) }
        val waiting = CompletableDeferred<Unit>()
        val first = launch { f.storage { waiting.complete(Unit); awaitCancellation() }.prepare() }
        waiting.await()
        first.cancelAndJoin()
        f.graph.intercept = { null }
        f.now = 4_000
        val sentBeforeWait = mutableListOf<Int>()
        f.storage { sentBeforeWait += f.graph.requests.size; assertEquals(6_000L, it); f.now += it }.prepare()
        assertEquals("nothing leaves before the pause is over", listOf(1), sentBeforeWait)
        assertEquals(2, f.graph.requests.size)
    }

    @Test fun httpDateRetryAfterAndMissingHeader() = graph { f ->
        val later = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(10))
        f.graph.intercept = { reply(code = 503, headers = arrayOf("Retry-After" to later)) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        assertTrue(f.throttle.blocked)
        f.now = 700_000
        f.graph.intercept = { reply(code = 429) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        assertFalse(f.throttle.blocked)
        f.graph.intercept = { reply(code = 503) }
        assertEquals(SyncError.OFFLINE, error { f.storage().prepare() })
        assertTrue(f.waits.isEmpty())
    }

    @Test fun aPauseLengthenedByAnOverlappingRequestHoldsTheRepeat() = graph { f ->
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120")
                .headersDelay(500, TimeUnit.MILLISECONDS).build())
            val overlapping = async(Dispatchers.IO) {
                error { OneDriveStorage(OkHttpClient(), f.token, f.throttle, api = other.url("/v1.0/"), wait = {}).prepare() }
            }
            // It is on the wire before any pause is known.
            checkNotNull(other.takeRequest(5, TimeUnit.SECONDS))
            f.graph.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "10")) }
            val repeated = error {
                f.storage { short ->
                    assertEquals(SyncError.QUOTA, overlapping.await())
                    f.now += short
                    f.graph.intercept = { null }
                }.prepare()
            }
            assertEquals(SyncError.QUOTA, repeated)
            assertEquals("no repeat after the short pause", 1, f.graph.requests.size)
        }
    }

    @Test fun statusesMapToSyncErrors() = graph { f ->
        for ((status, body, expected) in listOf(
            Triple(403, """{"error":{"code":"accessDenied"}}""", SyncError.AUTHORIZATION),
            Triple(403, """{"error":{"code":"quotaLimitReached"}}""", SyncError.QUOTA),
            Triple(507, "{}", SyncError.QUOTA), Triple(504, "{}", SyncError.TIMEOUT),
            Triple(423, "{}", SyncError.TEMPORARY_FAILURE), Triple(400, "{}", SyncError.INVALID_DATA),
            Triple(500, "{}", SyncError.OFFLINE), Triple(200, "<html>", SyncError.INVALID_DATA))) {
            f.graph.intercept = { reply(body, status) }
            assertEquals("$status $body", expected, error { f.storage().prepare() })
        }
    }

    @Test fun downloadLinksMustBeSafeAndTheirExpiryIsNotASignOut() = graph { f ->
        val id = f.objects.put("n", byteArrayOf(1))
        for (location in listOf("http://example.com/file", "https://user:secret@example.com/file", "not a url")) {
            f.graph.intercept = { reply("", 302, "Location" to location) }
            assertEquals(location, SyncError.INVALID_DATA, error { f.objects.get(id) })
        }
        f.graph.intercept = { request ->
            if (request.url.pathSegments.first() == "download") reply(code = 401) else null
        }
        assertEquals(SyncError.OFFLINE, error { f.objects.get(id) })
        assertTrue(f.token.rejections.isEmpty())
    }

    @Test fun cancellationInterruptsAStalledUpload() = graph { f ->
        f.graph.intercept = { MockResponse.Builder().body("{}").headersDelay(30, TimeUnit.SECONDS).build() }
        val upload = launch(Dispatchers.IO) { f.objects.put("n", byteArrayOf(1)) }
        while (f.graph.requests.isEmpty()) delay(10)
        withTimeout(5_000) { upload.cancelAndJoin() }
        assertTrue(upload.isCancelled)
    }
}

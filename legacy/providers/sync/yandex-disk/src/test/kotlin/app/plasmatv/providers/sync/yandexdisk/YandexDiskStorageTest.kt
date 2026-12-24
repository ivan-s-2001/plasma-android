package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class YandexDiskStorageTest {
    private class Token(var value: String = "access-1") : AccessToken {
        val rejections = mutableListOf<Boolean>()
        override suspend fun current() = value
        override suspend fun rejected(token: String, terminal: Boolean): Boolean {
            rejections += terminal
            if (!terminal) value = "access-2"
            return !terminal
        }
    }
    private class Fixture(val server: MockWebServer, val disk: FakeDisk) {
        val token = Token()
        val waits = mutableListOf<Long>()
        var now = 0L
        val throttle = Throttle { now }
        var onWait: () -> Unit = {}
        fun storage(wait: suspend (Long) -> Unit = { waits += it; now += it; onWait() }) =
            YandexDiskStorage(OkHttpClient(), token, throttle, api = disk.api, wait = wait)
        val objects get() = storage().objects("plasma-test")
    }
    private fun disk(block: suspend CoroutineScope.(Fixture) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val disk = FakeDisk(server)
            server.dispatcher = disk
            block(Fixture(server, disk))
        }
    }
    private suspend fun error(block: suspend () -> Unit): SyncError = try {
        block(); throw AssertionError("expected a failure")
    } catch (e: SyncFailure) { e.reason }
    private val RecordedRequest.route get() = url.encodedPath
    private val RecordedRequest.auth get() = headers["Authorization"]

    @Test fun lostUploadIsRetriedAtTheSameAddressAndChecksTheStoredBytes() = disk { f ->
        val storage = f.objects
        storage.put("warmup", byteArrayOf(0))
        for (corrupt in listOf(false, true)) {
            f.disk.requests.clear()
            f.disk.loseNextUpload = true
            f.disk.corruptLostUpload = corrupt
            val bytes = byteArrayOf(7)
            if (corrupt) {
                assertEquals(SyncError.INVALID_DATA, error { storage.put("publication", bytes) })
            } else {
                val id = storage.put("publication", bytes)
                assertArrayEquals(bytes, storage.get(id))
            }
            val uploads = f.disk.requests.filter { it.route == "/v1/disk/resources/upload" }
            assertEquals(2, uploads.size)
            assertEquals(uploads[0].url.queryParameter("path"), uploads[1].url.queryParameter("path"))
        }
    }

    /** REV-CLOUD-FIX P3-1: a 409 whose body is not JSON (or empty) cannot be confirmed as "the file
      *  exists"; it is treated as a not-yet-stored conflict — the folder is created and the upload
      *  retried — never INVALID_DATA, as any 409 was before the fix. */
    @Test fun aConflictWithANonJsonBodyIsNotInvalidData() = disk { f ->
        var attempts = 0
        f.disk.intercept = { request ->
            if (request.route == "/v1/disk/resources/upload" && attempts++ == 0) reply("", 409)
            else null
        }
        val id = f.objects.put("generation", byteArrayOf(1))
        assertTrue("the folder was created for the retry",
            f.disk.requests.any { it.method == "PUT" && it.route == "/v1/disk/resources" })
        assertTrue("the upload succeeded after the retry",
            f.disk.folders.getValue("plasma-test").containsKey("$id.json"))
    }

    @Test fun checkedUploadRejectsDifferentDownloadedBytes() = disk { f ->
        var downloads = 0
        f.disk.intercept = { request ->
            if (request.route == "/storage") {
                downloads++
                reply("wrong bytes")
            } else null
        }
        assertEquals(SyncError.INVALID_DATA, error {
            CloudFileWire.putChecked(f.objects, "tv-owner-1-full", byteArrayOf(7))
        })
        assertEquals(1, downloads)
    }

    @Test fun objectsLiveInTheAppFolderAndMoveThroughLinks() = disk { f ->
        f.storage().prepare()
        assertEquals("app:/", f.disk.requests.last().url.queryParameter("path"))
        assertTrue(f.objects.list().isEmpty())
        f.disk.requests.clear()
        val first = f.objects.put("generation", byteArrayOf(0, 1, -1))
        // The folder did not exist: refused, created, asked again, then the bytes go to the link without a token.
        assertEquals(listOf("GET", "PUT", "GET", "PUT"), f.disk.requests.map { it.method })
        assertEquals(listOf("/v1/disk/resources/upload", "/v1/disk/resources", "/v1/disk/resources/upload", "/upload"),
            f.disk.requests.map { it.route })
        assertEquals("app:/plasma-test", f.disk.requests[1].url.queryParameter("path"))
        assertTrue(f.disk.requests[0].url.queryParameter("path")!!.matches(Regex("app:/plasma-test/generation_[0-9a-f-]{36}\\.json")))
        assertEquals(listOf("OAuth access-1", "OAuth access-1", "OAuth access-1", null), f.disk.requests.map { it.auth })
        val second = f.objects.put("generation", byteArrayOf(2))
        assertNotEquals(first, second)
        assertEquals(listOf(first, second), f.objects.list())
        f.disk.requests.clear()
        assertArrayEquals(byteArrayOf(0, 1, -1), f.objects.get(first))
        // The download link takes the token, the storage host it redirects to does not.
        assertEquals(listOf("/v1/disk/resources/download", "/file", "/storage"), f.disk.requests.map { it.route })
        assertEquals(listOf("OAuth access-1", "OAuth access-1", null), f.disk.requests.map { it.auth })
    }

    @Test fun listingPagesByOffsetAndOrdersByCreationTime() = disk { f ->
        val ids = listOf("e", "d", "c", "b", "a").map { f.objects.put(it, byteArrayOf(1)) }
        f.disk.requests.clear()
        assertEquals(ids, f.objects.list())
        assertEquals(listOf("0", "2", "4"), f.disk.requests.map { it.url.queryParameter("offset") })
        assertTrue(f.disk.requests.all { it.url.queryParameter("sort") == "name" && it.url.queryParameter("limit") == "200" })
    }

    @Test fun aListThatDoesNotAddUpIsNotAShorterList() = disk { f ->
        repeat(3) { f.objects.put("n$it", byteArrayOf(1)) }
        // The second page comes back empty although the folder says it has more.
        f.disk.intercept = { request ->
            reply("""{"_embedded":{"total":3,"items":[]}}""").takeIf { request.url.queryParameter("offset") == "2" }
        }
        assertEquals(SyncError.TEMPORARY_FAILURE, error { f.objects.list() })
        f.disk.intercept = { request -> reply(code = 404).takeIf { request.url.queryParameter("offset") == "2" } }
        assertEquals(SyncError.BOOTSTRAP_REQUIRED, error { f.objects.list() })
        // No app folder at all: never an empty storage that may be overwritten.
        f.disk.intercept = { reply(code = 404) }
        assertEquals(SyncError.AUTHORIZATION, error { f.objects.list() })
    }

    @Test fun onlyFilesTheAdapterNamedAreObjects() = disk { f ->
        val ours = "x_00000000-0000-0000-0000-000000000000.json"
        f.disk.intercept = { reply("""{"_embedded":{"total":5,"items":[
            {"name":"notes.json","type":"file","created":"2026-01-01T00:00:00+03:00"},
            {"name":"photo.jpg","type":"file","created":"2026-01-01T00:00:00+03:00"},
            {"name":"x_00000000-0000-0000-0000-000000000000 (1).json","type":"file","created":"2026-01-01T00:00:00+03:00"},
            {"name":"y_00000000-0000-0000-0000-000000000000.json","type":"dir","created":"2026-01-01T00:00:00+03:00"},
            {"name":"$ours","type":"file","created":"2026-01-01T00:00:00+03:00"}]}}""") }
        assertEquals(listOf(ours.removeSuffix(".json")), f.objects.list())
    }

    @Test fun linksOutsideYandexGetNeitherTokenNorData() = disk { f ->
        val id = f.objects.put("n", byteArrayOf(1))
        for (href in listOf("https://example.com/file", "https://yandex.net.example.com/f", "http://downloader.yandex.net/f",
            "https://user:secret@downloader.yandex.net/f", "not a url")) {
            f.disk.requests.clear()
            f.disk.intercept = { reply("""{"href":"$href","method":"GET","templated":false}""") }
            assertEquals(href, SyncError.INVALID_DATA, error { f.objects.get(id) })
            assertEquals(SyncError.INVALID_DATA, error { f.objects.put("n", byteArrayOf(1)) })
            assertEquals(2, f.disk.requests.size)
        }
        f.disk.intercept = { request -> reply("", 302, "Location" to "https://example.com/x").takeIf { request.route == "/file" } }
        assertEquals(SyncError.INVALID_DATA, error { f.objects.get(id) })
    }

    @Test fun expiredLinksAreNotASignOut() = disk { f ->
        val id = f.objects.put("n", byteArrayOf(1))
        for ((route, status) in listOf("/file" to 403, "/storage" to 401, "/upload" to 404)) {
            f.disk.intercept = { request -> reply(code = status).takeIf { request.route == route } }
            assertEquals(route, SyncError.OFFLINE, error { if (route == "/upload") f.objects.put("n", byteArrayOf(1)) else f.objects.get(id) })
        }
        assertTrue(f.token.rejections.isEmpty())
    }

    @Test fun acceptedUploadCountsOnlyOnceTheFileIsVisible() = disk { f ->
        f.objects.put("n", byteArrayOf(1))
        var pending: RecordedRequest? = null
        f.disk.intercept = { request -> if (request.route == "/upload") { pending = request; reply("", 202) } else null }
        f.onWait = {
            // The file appears on the Disk during the second pause.
            if (f.waits.size == 2) {
                val name = pending!!.url.queryParameter("p")!!.substringAfterLast('/')
                f.disk.folders.getValue("plasma-test")[name] = FakeDisk.Item(name, java.time.OffsetDateTime.now(), byteArrayOf(1))
            }
        }
        val id = f.objects.put("n", byteArrayOf(1))
        assertEquals(2, f.waits.size)
        assertTrue(f.disk.folders.getValue("plasma-test").containsKey("$id.json"))
        f.waits.clear(); f.onWait = {}
        assertEquals(SyncError.TEMPORARY_FAILURE, error { f.objects.put("n", byteArrayOf(1)) })
        assertEquals(5, f.waits.size)
    }

    @Test fun unauthorizedRefreshesOnceThenGivesUp() = disk { f ->
        f.disk.acceptedToken = "access-2"
        f.storage().prepare()
        assertEquals(listOf("OAuth access-1", "OAuth access-2"), f.disk.requests.map { it.auth })
        f.disk.acceptedToken = "never"
        f.token.rejections.clear(); f.disk.requests.clear()
        assertEquals(SyncError.AUTHORIZATION, error { f.storage().prepare() })
        assertEquals(listOf(false, true), f.token.rejections)
        assertEquals(2, f.disk.requests.size)
    }

    @Test fun retryAfterIsWaitedOutOrStopsAllRequests() = disk { f ->
        for (status in listOf(429, 503)) {
            var left = 2
            f.waits.clear(); f.disk.requests.clear()
            f.disk.intercept = { reply(code = status, headers = arrayOf("Retry-After" to "3")).takeIf { left-- > 0 } }
            f.storage().prepare()
            assertEquals(listOf(3000L, 3000L), f.waits)
            assertEquals(3, f.disk.requests.size)
        }
        f.disk.requests.clear()
        f.disk.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "120")) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        f.disk.intercept = { null }
        val refusedAt = f.now
        f.now = refusedAt + 99_999
        assertEquals(SyncError.QUOTA, error { f.objects.list() })
        assertEquals(1, f.disk.requests.size)
        f.now = refusedAt + 120_000
        f.storage().prepare()
        f.disk.intercept = { reply(code = 429) }
        assertEquals(SyncError.QUOTA, error { f.storage().prepare() })
        f.disk.intercept = { reply(code = 503) }
        assertEquals(SyncError.OFFLINE, error { f.storage().prepare() })
    }

    @Test fun cancelledShortPauseStillHoldsTheNextRequest() = disk { f ->
        f.disk.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "10")) }
        val waiting = CompletableDeferred<Unit>()
        val first = launch { f.storage { waiting.complete(Unit); awaitCancellation() }.prepare() }
        waiting.await()
        first.cancelAndJoin()
        f.disk.intercept = { null }
        f.now = 4_000
        val sentBeforeWait = mutableListOf<Int>()
        f.storage { sentBeforeWait += f.disk.requests.size; assertEquals(6_000L, it); f.now += it }.prepare()
        assertEquals("nothing leaves before the pause is over", listOf(1), sentBeforeWait)
        assertEquals(2, f.disk.requests.size)
    }

    @Test fun aPauseLengthenedByAnOverlappingRequestHoldsTheRepeat() = disk { f ->
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120")
                .headersDelay(500, TimeUnit.MILLISECONDS).build())
            val overlapping = async(Dispatchers.IO) {
                error { YandexDiskStorage(OkHttpClient(), f.token, f.throttle, api = other.url("/v1/disk/"), wait = {}).prepare() }
            }
            // It is on the wire before any pause is known.
            checkNotNull(other.takeRequest(5, TimeUnit.SECONDS))
            f.disk.intercept = { reply(code = 429, headers = arrayOf("Retry-After" to "10")) }
            val repeated = error {
                f.storage { short ->
                    assertEquals(SyncError.QUOTA, overlapping.await())
                    f.now += short
                    f.disk.intercept = { null }
                }.prepare()
            }
            assertEquals(SyncError.QUOTA, repeated)
            assertEquals("no repeat after the short pause", 1, f.disk.requests.size)
        }
    }

    @Test fun statusesMapToSyncErrors() = disk { f ->
        for ((status, body, expected) in listOf(
            Triple(403, """{"error":"ForbiddenError"}""", SyncError.AUTHORIZATION),
            Triple(403, """{"error":"DiskNotEnoughSpaceError"}""", SyncError.QUOTA),
            Triple(507, "{}", SyncError.QUOTA), Triple(413, "{}", SyncError.QUOTA), Triple(423, "{}", SyncError.QUOTA),
            Triple(504, "{}", SyncError.TIMEOUT), Triple(400, "{}", SyncError.INVALID_DATA),
            Triple(500, "{}", SyncError.OFFLINE), Triple(200, "<html>", SyncError.INVALID_DATA))) {
            f.disk.intercept = { reply(body, status) }
            assertEquals("$status $body", expected, error { f.storage().prepare() })
        }
    }

    @Test fun cancellationInterruptsAStalledRequest() = disk { f ->
        f.disk.intercept = { MockResponse.Builder().body("{}").headersDelay(30, TimeUnit.SECONDS).build() }
        val upload = launch(Dispatchers.IO) { f.objects.put("n", byteArrayOf(1)) }
        while (f.disk.requests.isEmpty()) delay(10)
        withTimeout(5_000) { upload.cancelAndJoin() }
        assertTrue(upload.isCancelled)
    }
}

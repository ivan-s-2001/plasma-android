package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.core.sync.*

import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import mockwebserver3.MockResponse
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class GoogleDriveTest {
    @Test fun visibleFolderPaginationReadUploadAndAuthorizationErrors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val drive = GoogleDriveStorage(OkHttpClient(), AccessToken { "test-access-value" }, api = server.url("/")).objects("group")
            val folder = MockResponse.Builder().body("""{"files":[{"id":"folder-id"}]}""").build()
            server.enqueue(folder)
            server.enqueue(MockResponse.Builder().body("""{"nextPageToken":"next","files":[{"id":"first"}]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"files":[{"id":"second"}]}""").build())
            assertEquals(listOf("first", "second"), drive.list())
            val discovery = server.takeRequest()
            assertTrue(discovery.url.queryParameter("q")!!.contains("key='plasmaRoot'"))
            val first = server.takeRequest()
            assertTrue(first.url.queryParameter("q")!!.contains("'folder-id' in parents"))
            assertEquals("drive", first.url.queryParameter("spaces"))
            assertEquals("Bearer test-access-value", first.headers["Authorization"])
            assertNull(first.url.queryParameter("access_token"))
            assertEquals("next", server.takeRequest().url.queryParameter("pageToken"))
            server.enqueue(MockResponse.Builder().body("encrypted-envelope").build())
            assertEquals("encrypted-envelope", drive.get("first").toString(Charsets.UTF_8))
            assertEquals("media", server.takeRequest().url.queryParameter("alt"))
            server.enqueue(MockResponse.Builder().body("""{"ids":["uploaded"]}""").build())
            server.enqueue(MockResponse.Builder().body("""{"id":"uploaded"}""").build())
            assertEquals("uploaded", drive.put("batch", "opaque-envelope".toByteArray()))
            assertEquals("/drive/v3/files/generateIds", server.takeRequest().url.encodedPath)
            val upload = server.takeRequest()
            assertEquals("multipart", upload.url.queryParameter("uploadType"))
            assertTrue(upload.body!!.utf8().contains("folder-id"))
            server.enqueue(MockResponse.Builder().code(401).build())
            try { drive.get("first"); fail() } catch (e: SyncFailure) { assertEquals(SyncError.AUTHORIZATION, e.reason) }
        }
    }
    @Test fun createsMarkedFolderOnlyOnPublicationAndOldestFolderWins() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val drive = GoogleDriveStorage(OkHttpClient(), AccessToken { "fixture" }, api = server.url("/"))
            val empty = MockResponse.Builder().body("""{"files":[]}""").build()
            server.enqueue(empty)
            assertTrue(drive.objects("dataset").list().isEmpty())
            server.takeRequest()
            server.enqueue(empty)
            server.enqueue(MockResponse.Builder().body("""{"id":"created"}""").build())
            // Two TVs created folders concurrently: Drive returns them oldest first and every device uses that one.
            server.enqueue(MockResponse.Builder().body("""{"files":[{"id":"created"},{"id":"fork"}]}""").build())
            drive.prepareFolder()
            server.takeRequest()
            val creation = server.takeRequest()
            assertEquals("POST", creation.method)
            val metadata = app.plasmatv.core.sync.syncJson.parseToJsonElement(creation.body!!.utf8()).jsonObject
            assertEquals("__plasma", metadata.getValue("name").jsonPrimitive.content)
            assertEquals("root", metadata.getValue("parents").jsonArray.single().jsonPrimitive.content)
            assertEquals("v1", metadata.getValue("appProperties").jsonObject.getValue("plasmaRoot").jsonPrimitive.content)
            val lookup = server.takeRequest() // visibility check after creation
            assertEquals("createdTime,name", lookup.url.queryParameter("orderBy"))
            server.enqueue(MockResponse.Builder().body("""{"files":[{"id":"manifest"}]}""").build())
            assertEquals(listOf("manifest"), drive.objects("dataset").list())
            assertTrue(server.takeRequest().url.queryParameter("q")!!.contains("'created' in parents"))
        }
    }
    @Test fun rejectedBearerRefreshesOnceAndForbiddenDistinguishesQuotaFromPermissions() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val first = java.util.UUID.randomUUID().toString(); val second = java.util.UUID.randomUUID().toString()
            var active = first; var renewals = 0
            val access = object : AccessToken {
                override suspend fun current() = active
                override suspend fun rejected(token: String, terminal: Boolean): Boolean {
                    if (terminal) return false
                    renewals++; active = second; return true
                }
            }
            val drive = GoogleDriveStorage(OkHttpClient(), access, api = server.url("/")).objects("group")
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(MockResponse.Builder().body("opaque").build())
            assertEquals("opaque", drive.get("file").toString(Charsets.UTF_8)); assertEquals(1, renewals)
            assertTrue(server.takeRequest().headers["Authorization"] == "Bearer $first")
            assertTrue(server.takeRequest().headers["Authorization"] == "Bearer $second")
            for ((reason, expected) in listOf("userRateLimitExceeded" to SyncError.QUOTA, "insufficientFilePermissions" to SyncError.AUTHORIZATION)) {
                server.enqueue(MockResponse.Builder().code(403).body("{\"error\":{\"errors\":[{\"reason\":\"$reason\"}]}}").build())
                try { drive.get("file"); fail() } catch (e: SyncFailure) { assertEquals(expected, e.reason) }
                server.takeRequest()
            }
            server.enqueue(MockResponse.Builder().code(401).build()); server.enqueue(MockResponse.Builder().code(401).build())
            try { drive.get("file"); fail() } catch (e: SyncFailure) { assertEquals(SyncError.AUTHORIZATION, e.reason) }
            assertEquals(2, renewals)
        }
    }

}

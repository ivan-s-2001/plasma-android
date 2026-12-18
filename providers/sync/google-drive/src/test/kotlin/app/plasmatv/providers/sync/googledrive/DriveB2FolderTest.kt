package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.providers.sync.objectstore.AccessToken
import app.plasmatv.providers.sync.objectstore.CloudFileWire
import app.plasmatv.providers.sync.objectstore.StoredObject
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DriveB2FolderTest {
    @Test fun retriesLostCreateWithTheSameDriveIdAndChecksTheStoredBytes() = runBlocking {
        for (corrupt in listOf(false, true)) {
            val calls = mutableListOf<Request>()
            val payloads = mutableListOf<String>()
            var stored: ByteArray? = null
            val bytes = byteArrayOf(7)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                calls += request
                val (code, body) = when (request.url.encodedPath) {
                    "/drive/v3/files" -> 200 to """{"files":[{"id":"plasma-root"}]}""".toResponseBody()
                    "/drive/v3/files/generateIds" -> 200 to """{"ids":["issued-id"]}""".toResponseBody()
                    "/upload/drive/v3/files" -> {
                        payloads += Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                        if (stored == null) {
                            stored = if (corrupt) byteArrayOf(8) else bytes
                            throw IOException("create committed, reply lost")
                        }
                        409 to "{}".toResponseBody()
                    }
                    "/drive/v3/files/issued-id" -> {
                        assertEquals("media", request.url.queryParameter("alt"))
                        200 to checkNotNull(stored).toResponseBody()
                    }
                    else -> error("Unexpected request ${request.url}")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                    .body(body).build()
            }.build()
            val storage = GoogleDriveStorage(client, AccessToken { "fictional" }).objects("group")
            if (corrupt) {
                try {
                    storage.put("tv-author-1-full", bytes)
                    fail("accepted mismatched data")
                } catch (failure: SyncFailure) {
                    assertEquals(SyncError.INVALID_DATA, failure.reason)
                }
            } else {
                assertEquals("issued-id", storage.put("tv-author-1-full", bytes))
            }
            assertEquals(listOf("/drive/v3/files", "/drive/v3/files/generateIds", "/upload/drive/v3/files",
                "/upload/drive/v3/files", "/drive/v3/files/issued-id"), calls.map { it.url.encodedPath })
            assertEquals(2, payloads.size)
            assertTrue(payloads.all { it.contains(""""id":"issued-id"""") })
            assertEquals(payloads[0], payloads[1])
        }
    }

    @Test fun checkedUploadVerifiesDriveChecksumOrFallsBackToTheStoredBytes() = runBlocking {
        val bytes = byteArrayOf(7)
        val matching = bytes.toByteString().sha256().hex()
        data class Case(val size: String?, val sha256: String?, val download: ByteArray?, val accepted: Boolean)
        val cases = listOf(
            Case("1", matching, null, true),
            Case("1", "0".repeat(64), null, false),
            Case("2", matching, null, false),
            Case("1", null, bytes, true),
            Case("1", null, byteArrayOf(8), false),
        )
        for ((size, sha256, download, accepted) in cases) {
            var downloads = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = when (request.url.encodedPath) {
                    "/drive/v3/files" -> """{"files":[{"id":"plasma-root"}]}""".toResponseBody()
                    "/drive/v3/files/generateIds" -> """{"ids":["issued-id"]}""".toResponseBody()
                    "/upload/drive/v3/files" -> {
                        assertEquals(setOf("id", "size", "sha256Checksum"),
                            request.url.queryParameter("fields")!!.split(",").toSet())
                        val json = buildJsonObject {
                            put("id", "issued-id")
                            if (size != null) put("size", size)
                            if (sha256 != null) put("sha256Checksum", sha256)
                        }
                        json.toString().toResponseBody()
                    }
                    "/drive/v3/files/issued-id" -> {
                        downloads++
                        assertEquals("media", request.url.queryParameter("alt"))
                        checkNotNull(download) { "Download despite a Drive checksum" }.toResponseBody()
                    }
                    else -> error("Unexpected request ${request.url}")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fake").body(body).build()
            }.build()
            val storage = GoogleDriveStorage(client, AccessToken { "fictional" }).objects("group")
            if (accepted) assertEquals("issued-id", CloudFileWire.putChecked(storage, "file", bytes))
            else try {
                CloudFileWire.putChecked(storage, "file", bytes)
                fail("accepted mismatched data")
            } catch (failure: SyncFailure) {
                assertEquals(SyncError.INVALID_DATA, failure.reason)
            }
            assertEquals(if (download == null) 0 else 1, downloads)
        }
    }

    @Test fun putUsesTheGroupFolderAndListFindsItsTaggedObjectsInOneRequest() = runBlocking {
        var folderMetadata: String? = null
        var upload: String? = null
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            val body = when {
                request.url.encodedPath == "/upload/drive/v3/files" -> {
                    upload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    """{"id":"snapshot"}"""
                }
                request.url.encodedPath == "/drive/v3/files/generateIds" -> """{"ids":["snapshot"]}"""
                request.method == "POST" -> {
                    folderMetadata = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    """{"id":"group-folder"}"""
                }
                "plasmaRoot" in query -> """{"files":[{"id":"plasma-root"}]}"""
                "plasmaGroup" in query && "'plasma-root' in parents" in query ->
                    if (folderMetadata == null) """{"files":[]}""" else """{"files":[{"id":"group-folder"}]}"""
                "key='plasma' and value='b2-group'" in query -> """{"files":[{"id":"snapshot","name":"tv-author-1-full"}]}"""
                else -> error("Unexpected list query")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val group = GoogleDriveStorage(client, AccessToken { "fictional" }).objects("b2-group")
        assertEquals("snapshot", group.put("tv-author-1-full", byteArrayOf(1, 2, 3)))
        assertTrue(folderMetadata.orEmpty().contains(""""parents":["plasma-root"]"""))
        assertTrue(folderMetadata.orEmpty().contains(""""plasmaGroup":"b2-group""""))
        assertTrue(upload.orEmpty().contains(""""parents":["group-folder"]"""))
        val beforeList = requests
        assertEquals(listOf(StoredObject("snapshot", "tv-author-1-full")), group.listNamed())
        assertEquals(1, requests - beforeList)
    }
}

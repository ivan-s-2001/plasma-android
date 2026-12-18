package app.plasmatv.tv.data.update

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class HttpApkTransportTest {
    private val asset = UpdateAsset("tv-universal.apk", 3,
        "https://github.com/plasma-media/plasma-android/releases/download/v0.2.0/tv-universal.apk")

    private fun transport(code: Int = 200, body: (Call) -> ResponseBody) = HttpApkTransport(
        OkHttpClient.Builder().addInterceptor(Interceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(code)
                .message("test").body(body(it.call())).build()
        }).build(),
    )

    private fun withDirectory(test: suspend CoroutineScope.(File) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("update-http").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }

    private suspend fun assertRejected(directory: File, transport: HttpApkTransport) {
        try { ApkDownloader(directory, transport).download(asset) {}; fail("Expected failure") }
        catch (_: UpdateDownloadException) { assertTrue(directory.listFiles()!!.isEmpty()) }
    }

    @Test fun copiesWholeApkAndReportsProgress() = withDirectory { directory ->
        var reported = 0L
        val file = ApkDownloader(directory, transport { "abc".toResponseBody() }).download(asset) { reported = it }
        assertEquals("abc", file.readText())
        assertEquals(3L, reported)
    }

    @Test fun nonSuccessStatusFails() = withDirectory { directory ->
        for (status in listOf(302, 403, 404, 500)) assertRejected(directory, transport(status) { "abc".toResponseBody() })
    }

    @Test fun oversizedBodyFails() = withDirectory { directory ->
        assertRejected(directory, transport { "abcd".toResponseBody() })
    }

    @Test fun redirectsStayOnHttps() {
        val client = transport { "abc".toResponseBody() }.client
        assertTrue(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }

    @Test fun cancellationInterruptsBlockedRead() = withDirectory { directory ->
        val reading = CompletableDeferred<Unit>()
        // RealCall.cancel() reports itself here synchronously; a real body unblocks because that
        // closes its socket, this synthetic one waits for the report and then fails the same way.
        val cancelled = CountDownLatch(1)
        val blocked = HttpApkTransport(
            OkHttpClient.Builder()
                .eventListener(object : EventListener() {
                    override fun canceled(call: Call) { cancelled.countDown() }
                })
                .addInterceptor(Interceptor {
                    Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200)
                        .message("test").body(object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                reading.complete(Unit)
                                // The bound only releases the thread when cancellation is broken;
                                // the timeouts below fail the test long before it expires.
                                check(cancelled.await(15, TimeUnit.SECONDS)) { "read was never unblocked" }
                                throw IOException("Canceled")
                            }
                            override fun timeout() = Timeout.NONE
                            override fun close() = Unit
                        }.buffer().asResponseBody()).build()
                }).build(),
        )
        val downloader = ApkDownloader(directory, blocked)
        val task = launch(Dispatchers.Default) { downloader.download(asset) {} }
        withTimeout(10_000) { reading.await() }
        withTimeout(10_000) { task.cancelAndJoin() }
        assertTrue(task.isCancelled)
        assertTrue(directory.listFiles()!!.isEmpty())
    }
}

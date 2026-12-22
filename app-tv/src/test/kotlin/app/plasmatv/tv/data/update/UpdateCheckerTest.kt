package app.plasmatv.tv.data.update

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UpdateCheckerTest {
    private fun asset(name: String = "tv-universal.apk", size: Long = 3) = UpdateAsset(name, size,
        "https://github.com/ivan-s-2001/plasma-android/releases/download/v0.2.0/$name")

    @Test fun cinemaChecksReleaseDigestAndOrigin() = runBlocking {
        val hash = "b".repeat(64)
        val body = """{"tag_name":"v2.0.2","assets":[{"name":"tv-universal.apk","size":3,
            "browser_download_url":"${asset().url}","digest":"sha256:$hash"}]}"""
        val checker = UpdateChecker { body }
        assertEquals(hash, checker.check("2.0.1", "arm64-v8a")?.update?.asset?.sha256)
        assertNull(checker.check("2.0.2", "arm64-v8a")?.update)
        assertFalse(safeAssetUrl(asset().url.replace(PROJECT_REPOSITORY, "plasma-media/plasma-android")))
        assertNull(UpdateChecker { body.replace(hash, "bad") }.check("2.0.1", "arm64-v8a"))
    }

    @Test fun versions() {
        assertTrue(Version.parse("0.1.9")!! < Version.parse("0.2.0")!!)
        assertTrue(Version.parse("0.2.0")!! < Version.parse("0.10.0")!!)
        assertEquals(Version.parse("0.2.0"), Version.parse("v0.2.0"))
        listOf("x", "0.2", "1.2.3-rc1", "1.2.3.4", "01.2.3", "999999999999.0.0").forEach { assertNull(Version.parse(it)) }
    }

    @Test fun assetSelection() {
        val arm64 = asset("tv-arm64-v8a.apk")
        val arm = asset("tv-armeabi-v7a.apk")
        val universal = asset()
        assertEquals(arm64, selectAsset(listOf(universal, arm, arm64), "arm64-v8a"))
        assertEquals(arm, selectAsset(listOf(arm64, arm), "armeabi-v7a"))
        assertEquals(universal, selectAsset(listOf(arm64, universal), "x86"))
        assertNull(selectAsset(listOf(arm), "x86"))
        assertNull(selectAsset(listOf(universal.copy(url = universal.url + "?token=secret")), "x86"))
        assertNull(selectAsset(listOf(universal.copy(url = universal.url.replace("ivan-s-2001/plasma-android", "plasma-tv/tv"))), "x86"))
        assertNull(selectAsset(listOf(asset("tv-universal.apk.sha256")), "x86"))
    }

    @Test fun bullets() {
        assertEquals(listOf("Первое", "Второе", "Третье"), changeBullets("# Изменения\n- Первое\nтекст\n* Второе\n- Третье\n- Четвёртое"))
        assertTrue(changeBullets("").isEmpty())
    }

    @Test fun httpFailuresAreSilent() = runBlocking {
        for (status in listOf(403, 404, 500, 503)) {
            val client = OkHttpClient.Builder().addInterceptor {
                if (it.request().url.host == "api.github.com") {
                    assertEquals("https://api.github.com/repos/ivan-s-2001/plasma-android/releases/latest", it.request().url.toString())
                    assertEquals("application/vnd.github+json", it.request().header("Accept"))
                } else {
                    assertEquals("https://github.com/ivan-s-2001/plasma-android/releases/latest", it.request().url.toString())
                    assertEquals("HEAD", it.request().method)
                }
                Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(status)
                    .message("failure").body("failure".toResponseBody()).build()
            }.build()
            assertNull(UpdateChecker(GithubReleaseTransport(client)).check("0.1.0", "x86"))
        }
    }

    @Test fun releaseParsingAndComparison() = runBlocking {
        suspend fun check(tag: String) = UpdateChecker { """{"tag_name":"$tag","body":null,"extra":true}""" }.check("0.2.0", "x86")
        assertEquals(UpdateCheck(null), check("0.2.0"))
        assertEquals(UpdateCheck(null), check("0.1.0"))
        assertNull(check("garbage"))
        assertEquals(Version(0, 10, 0), check("v0.10.0")?.update?.version)
        assertNull(check("v0.10.0")?.update?.asset)
        assertNull(UpdateChecker { throw java.io.IOException() }.check("0.1.0", "x86"))
        assertNull(UpdateChecker { "malformed" }.check("0.1.0", "x86"))
    }

    @Test fun partialFileCountsAsAlreadyStored() = runBlocking {
        val directory = Files.createTempDirectory("update-test").toFile()
        try {
            // 10-byte APK, 4 bytes written, then the network drops with [free] bytes left on disk.
            suspend fun noSpace(free: Long): Boolean {
                var written = false
                val downloader = ApkDownloader(directory, ApkTransport { _, file, _ ->
                    file.writeText("abcd")
                    written = true
                    throw java.io.IOException("reset")
                }, usableSpace = { if (written) free else 100 })
                return try { downloader.download(asset(size = 10)) {}; fail("Expected failure"); false }
                catch (e: java.io.IOException) { (e as? UpdateDownloadException)?.noSpace == true }
            }
            assertFalse(noSpace(free = 6))
            assertFalse(noSpace(free = 9))
            assertTrue(noSpace(free = 5))
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun notEnoughSpaceBeforeDownload() = runBlocking {
        val directory = Files.createTempDirectory("update-test").toFile()
        try {
            val downloader = ApkDownloader(directory, ApkTransport { _, _, _ -> fail("Must not start") }, usableSpace = { 2 })
            try { downloader.download(asset()) {}; fail("Expected no space") }
            catch (e: UpdateDownloadException) { assertTrue(e.noSpace) }
        } finally { directory.deleteRecursively() }
    }

    @Test fun cancelledDownloadDeletesPartialFile() = runBlocking {
        val directory = Files.createTempDirectory("update-test").toFile()
        try {
            val wrote = CompletableDeferred<Unit>()
            val downloader = ApkDownloader(directory, ApkTransport { _, file, _ ->
                file.writeText("x")
                wrote.complete(Unit)
                awaitCancellation()
            })
            val task = launch { downloader.download(asset()) {} }
            wrote.await()
            task.cancelAndJoin()
            assertFalse(File(directory, "update.apk").exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun sizeMismatchDeletesFileAndRetrySucceeds() = runBlocking {
        val directory = Files.createTempDirectory("update-test").toFile()
        try {
            val downloader = ApkDownloader(directory, ApkTransport { _, file, _ -> file.writeText("abc") })
            try { downloader.download(asset(size = 4)) {}; fail("Expected size error") }
            catch (_: UpdateDownloadException) { assertFalse(File(directory, "update.apk").exists()) }
            assertEquals(3, downloader.download(asset()) {}.length().toInt())
            downloader.clearStale()
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun digestMismatchDeletesFullSizeFileAndMatchingDownloadSucceeds() = runBlocking {
        val directory = Files.createTempDirectory("update-test").toFile()
        try {
            val downloader = ApkDownloader(directory, ApkTransport { _, file, _ -> file.writeText("abc") })
            val expected = asset().copy(sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            try {
                downloader.download(expected.copy(sha256 = "0".repeat(64))) {}
                fail("Expected checksum error")
            } catch (e: UpdateDownloadException) {
                assertTrue(e.checksumMismatch)
                assertFalse(e.noSpace)
            }
            assertFalse(File(directory, "update.apk").exists())
            assertEquals("abc", downloader.download(expected) {}.readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun releaseDescriptionIsShownWithoutMarkdown() {
        val body = "<!-- draft -->\r\n## Новое\r\n\r\n- **Плеер**: исправлен `seek`\r\n* Подробнее в [описании](https://example.com/a_b)\r\n" +
            "  - вложенный 2 * 2\r\n![снимок](https://example.com/1.png)\r\n\r\n\r\nСпасибо"
        assertEquals(
            "Новое\n\n• Плеер: исправлен seek\n• Подробнее в описании\n  • вложенный 2 * 2\n\nСпасибо",
            plainNotes(body),
        )
        assertEquals(listOf("Плеер: исправлен seek", "Подробнее в описании", "вложенный 2 * 2"), changeBullets(body))
        assertEquals("", plainNotes(""))
    }
}

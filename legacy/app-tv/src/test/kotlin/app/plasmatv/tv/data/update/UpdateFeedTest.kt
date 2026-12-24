package app.plasmatv.tv.data.update

import app.plasmatv.tv.data.services.CachedManifest
import app.plasmatv.tv.data.services.ManifestCache
import app.plasmatv.tv.data.services.PagesFirstManifestFetcher
import app.plasmatv.tv.data.services.TestManifests
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UpdateFeedTest {
    private val key = TestManifests.keyPair()
    private val cache = Cache()
    private val requests = mutableListOf<String>()

    private fun manifest(version: String = "2.0.0", issued: String = "2026-12-20T10:00:00Z") = """
        {"version":"$version","tag":"v$version","date":"2026-12-20T10:00:00Z","notes":"- Update",
         "issued":"$issued","apks":[{"abi":"x86","name":"test.apk","size":3,"sha256":"$DIGEST",
         "url":"https://github.com/plasma-media/plasma-android/releases/download/v$version/test.apk"}]}
    """.trimIndent()

    private fun signature(text: String) = Base64.getEncoder().encodeToString(TestManifests.sign(text.toByteArray(), key))

    private fun checker(respond: (String) -> Pair<Int, String>): UpdateChecker {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val address = request.url.host + request.url.encodedPath
            requests += address
            val (code, text) = respond(address)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
                .header("Location", "https://wrong.example/update.json").body(text.toResponseBody()).build()
        }.build()
        return UpdateChecker(GithubReleaseTransport(client), UpdateFeed(
            PagesFirstManifestFetcher(client, manifestFile = UPDATE_MANIFEST_FILE),
            cache, TestManifests.rawPublicKey(key),
        ))
    }

    @Test fun pagesWinsAndUsesExplicitAbiAndDigest() = runBlocking {
        val feed = manifest()
        val checker = checker { address ->
            when (address) {
                PAGES -> 200 to feed
                "$PAGES.sig" -> 200 to signature(feed)
                else -> error("unexpected source: $address")
            }
        }
        val candidate = checkNotNull(checker.check("1.1.1", "x86")?.update)
        assertEquals(Version(2, 0, 0), candidate.version)
        assertEquals(DIGEST, candidate.asset?.sha256)
        assertEquals(listOf(PAGES, "$PAGES.sig"), requests)
    }

    @Test fun pagesForbiddenHtmlRedirectAndTamperedSignatureFallThroughToCdn() = runBlocking {
        val feed = manifest()
        for ((status, body) in listOf(403 to "", 200 to "<html>outage</html>", 302 to "", 200 to (feed + "\n"))) {
            requests.clear()
            val checker = checker { address ->
                when (address) {
                    PAGES -> status to body
                    CDN -> 200 to feed
                    "$PAGES.sig" -> 200 to signature(if (body.startsWith("<html>")) body else feed)
                    "$CDN.sig" -> 200 to signature(feed)
                    else -> error("unexpected source: $address")
                }
            }
            assertEquals(DIGEST, checker.check("1.1.1", "x86")?.update?.asset?.sha256)
            assertEquals(
                if (status == 200) listOf(PAGES, "$PAGES.sig", CDN, "$CDN.sig") else listOf(PAGES, CDN, "$CDN.sig"),
                requests,
            )
        }
    }

    @Test fun rollbackAfterRestartRejectsBothCopiesAndUsesUnsignedApi() = runBlocking {
        val fresh = manifest("3.0.0", "2026-12-20T11:00:00Z")
        val stale = manifest("4.0.0")
        val initial = checker { address -> 200 to if (address.endsWith(".sig")) signature(fresh) else fresh }
        assertEquals(Version(3, 0, 0), initial.check("1.1.1", "x86")?.update?.version)
        requests.clear()
        val legacy = """{"tag_name":"v5.0.0","assets":[{"name":"tv-universal.apk","size":3,
            "browser_download_url":"https://github.com/plasma-media/plasma-android/releases/download/v5.0.0/tv-universal.apk",
            "sha256":"$DIGEST"}]}"""
        val restarted = checker { address -> 200 to when {
            address == API -> legacy
            address.endsWith(".sig") -> signature(stale)
            else -> stale
        } }
        val candidate = checkNotNull(restarted.check("1.1.1", "x86")?.update)
        assertEquals(Version(5, 0, 0), candidate.version)
        assertNotNull(candidate.asset)
        assertNull(candidate.asset?.sha256)
        assertEquals(listOf(PAGES, "$PAGES.sig", CDN, "$CDN.sig", API), requests)
        assertArrayEquals(fresh.toByteArray(), cache.read()?.bytes)
    }

    @Test fun cancellingFeedDoesNotCallApiOrCacheResult() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val checker = UpdateChecker({ error("unexpected API fallback") }, UpdateFeed(
            { entered.complete(Unit); awaitCancellation() }, cache, TestManifests.rawPublicKey(key),
        ))
        val task = launch { checker.check("1.1.1", "x86") }
        entered.await()
        task.cancelAndJoin()
        assertNull(cache.read())
    }

    private class Cache : ManifestCache {
        private var value: CachedManifest? = null
        override suspend fun read() = value
        override suspend fun recordAttempt(atMs: Long) = Unit
        override suspend fun write(cached: CachedManifest) { value = cached }
    }

    private companion object {
        const val PAGES = "plasma-media.github.io/services/update.json"
        const val CDN = "cdn.jsdelivr.net/gh/plasma-media/services@main/update.json"
        const val API = "api.github.com/repos/plasma-media/plasma-android/releases/latest"
        const val DIGEST = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}

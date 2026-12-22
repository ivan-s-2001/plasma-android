package app.plasmatv.tv.data.update

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class GithubWebReleaseTest {
    private val hash = "b".repeat(64)
    private val repoPath = "/$PROJECT_REPOSITORY/releases"
    private val name = "Plasma-Cinema-universal.apk"
    private val apiUrl = "https://api.github.com/repos/$PROJECT_REPOSITORY/releases/latest"
    private val latestUrl = "https://github.com$repoPath/latest"
    private val tagUrl = "https://github.com$repoPath/tag/v2.0.9"
    private val downloadUrl = "https://github.com$repoPath/download/v2.0.9/"
    private val cdn = "https://release-assets.githubusercontent.com/fixture/"
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()

    private fun transport(
        api: Int = 403,
        apiBody: String = "",
        tag: String = tagUrl,
        checksumRedirect: String = cdn + "sums",
        sums: String = "$hash  $name\n",
        size: String = "58859221",
    ) = GithubReleaseTransport(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val url = request.url.toString()
        requests += request.method to url
        if (url == apiUrl && api == -1) throw IOException("API unavailable")
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
        when (url) {
            apiUrl -> response.code(api).body(apiBody.toResponseBody()).build()
            latestUrl -> response.code(302).header("Location", tag).body("".toResponseBody()).build()
            downloadUrl + "SHA256SUMS" -> response.code(302).header("Location", checksumRedirect).body("".toResponseBody()).build()
            cdn + "sums" -> response.code(200).body(sums.toResponseBody()).build()
            downloadUrl + name -> response.code(302).header("Location", cdn + "apk").body("".toResponseBody()).build()
            cdn + "apk" -> response.code(200).header("Content-Length", size).body("".toResponseBody()).build()
            else -> error("Unexpected URL: $url")
        }
    }.build())

    @Test fun githubApiBlockedWebsiteStillFindsVerifiedUpdate() = runBlocking {
        for (api in listOf(403, 429, 503, -1, 200)) {
            requests.clear()
            val found = UpdateChecker(transport(api)).check("2.0.6", "arm64-v8a")?.update
            assertEquals(Version(2, 0, 9), found?.version)
            assertEquals(hash, found?.asset?.sha256)
            assertEquals(58_859_221L, found?.asset?.size)
            assertEquals(downloadUrl + name, found?.asset?.url)
            assertTrue(requests.contains("HEAD" to latestUrl))
            assertTrue(requests.contains("HEAD" to cdn + "apk"))
            assertFalse(requests.contains("GET" to cdn + "apk"))
        }
    }

    @Test fun liveApiDoesNotNeedExtraWebsiteRequests() = runBlocking {
        val body = """{"tag_name":"v2.0.9","assets":[{"name":"$name","size":58859221,"browser_download_url":"$downloadUrl$name","digest":"sha256:$hash"}]}"""
        val found = UpdateChecker(transport(200, body)).check("2.0.6", "arm64-v8a")?.update
        assertEquals(hash, found?.asset?.sha256)
        assertEquals(listOf("GET" to apiUrl), requests)
    }

    @Test fun malformedOrForeignTagOrChecksumIsNotAnUpdate() = runBlocking {
        for (tag in listOf("https://evil.example/v2.0.9", tagUrl + "?x=1", tagUrl.replace("v2.0.9", "v2.0.9-beta"))) {
            assertNull(UpdateChecker(transport(tag = tag)).check("2.0.6", "x86"))
        }
        assertNull(UpdateChecker(transport(checksumRedirect = "https://evil.example/sums")).check("2.0.6", "x86"))
        assertNull(UpdateChecker(transport(sums = "$hash  ../$name")).check("2.0.6", "x86"))
        assertNull(UpdateChecker(transport(sums = "$hash  $name\n$hash  $name")).check("2.0.6", "x86"))
        assertNull(UpdateChecker(transport(size = "0")).check("2.0.6", "x86"))
        assertFalse(requests.any { it.second.startsWith("https://evil.example/") })
    }
}

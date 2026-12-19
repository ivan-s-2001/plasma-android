package app.plasmatv.tv.data.services

import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.ResponseBody
import okio.BufferedSource
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

/** The fetcher hands verification exact signature bytes, whatever the text file carries. */
class PagesFirstManifestFetcherTest {
    private val manifestJson = """{"schema":1,"issued":"2026-12-19T00:00:00Z","tmdbApi":[],"tmdbImage":[],"jacred":[]}"""
    private val manifest = manifestJson.toByteArray()
    private val pair = TestManifests.keyPair()

    @Test fun `fallback preserves exact json bytes and decodes only the signature text`() = runBlocking {
        val signature = TestManifests.sign(manifest, pair)
        val encoded = Base64.getEncoder().encodeToString(signature) + "\r\n"
        val visited = mutableListOf<String>()
        val fetcher = PagesFirstManifestFetcher(client { host, path ->
            visited += "$host$path"
            when {
                path.endsWith(".sig") -> encoded
                host == "pages.example" -> "$manifestJson\n"
                else -> manifestJson
            }
        }, pagesBase = "https://pages.example/", jsDelivrBase = "https://cdn.example/")
        val fetched = checkNotNull(fetcher.fetch { bytes, sig ->
            ServiceManifestParser.verify(bytes, sig, TestManifests.rawPublicKey(pair))
        })
        assertArrayEquals(manifest, fetched.first)
        assertArrayEquals(signature, fetched.second)
        assertEquals(listOf("pages.example/services.json", "pages.example/services.json.sig",
            "cdn.example/services.json", "cdn.example/services.json.sig"), visited)
    }

    @Test fun `cleartext is skipped and oversized response is rejected before requesting its signature`() = runBlocking {
        val paths = mutableListOf<String>()
        val fetcher = PagesFirstManifestFetcher(client(unknownLength = true) { _, path ->
            paths += path
            "x".repeat(PagesFirstManifestFetcher.MAX_BYTES.toInt() + 1)
        }, pagesBase = "http://pages.example/", jsDelivrBase = "https://cdn.example/")
        assertNull(fetcher.fetch { _, _ -> error("oversized body") })
        assertEquals(listOf("/services.json"), paths)
    }

    private fun client(unknownLength: Boolean = false, body: (String, String) -> String) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = body(request.url.host, request.url.encodedPath).toResponseBody()
            val responseBody = if (unknownLength) object : ResponseBody() {
                override fun contentLength(): Long = -1
                override fun contentType(): MediaType? = payload.contentType()
                override fun source(): BufferedSource = payload.source()
            } else payload
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(responseBody).build()
        }.build()
}

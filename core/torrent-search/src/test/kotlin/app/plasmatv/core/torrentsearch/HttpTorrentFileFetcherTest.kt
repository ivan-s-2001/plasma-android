package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.FetchedTorrent
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HttpTorrentFileFetcherTest {
    private lateinit var server: MockWebServer
    private val fetcher = HttpTorrentFileFetcher(OkHttpClient(), Dispatchers.IO)
    private val torrent = "d4:infod6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee".toByteArray(Charsets.ISO_8859_1)

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.close() }

    private fun url(path: String = "/dl/1?jackett_apikey=SECRET") = SecretUrl(server.url(path).toString())

    @Test fun `metainfo with info hash`() = runBlocking {
        server.enqueue(MockResponse.Builder().body(Buffer().write(torrent)).build())
        val result = fetcher.fetch(url()) as FetchedTorrent.Metainfo
        assertEquals(40, result.metainfo.infoHash.hex.length)
    }

    @Test fun `redirect to magnet`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "magnet:?xt=urn:btih:08ADA5A7A6183AAE1E09D831DF6748D566095A10&dn=x").build())
        val result = fetcher.fetch(url()) as FetchedTorrent.Redirect
        assertEquals("08ada5a7a6183aae1e09d831df6748d566095a10", result.magnet.infoHash.hex)
    }

    @Test fun `http redirect chain is followed`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(301).addHeader("Location", "/real.torrent").build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(torrent)).build())
        assertTrue(fetcher.fetch(url()) is FetchedTorrent.Metainfo)
        assertEquals("/real.torrent", server.takeRequest().let { server.takeRequest().url.encodedPath })
    }

    @Test fun `login page is invalid and the message has no url`() = runBlocking {
        server.enqueue(MockResponse.Builder().body("<html>login</html>").build())
        try { fetcher.fetch(url()); fail() } catch (e: TorrentSearchException) {
            assertTrue(e.error is TorrentSearchError.InvalidResponse)
            assertFalse(e.message.orEmpty().contains("SECRET"))
        }
    }

    @Test fun `unauthorized and endless redirects`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(403).build())
        try { fetcher.fetch(url()); fail() } catch (e: TorrentSearchException) { assertEquals(TorrentSearchError.Unauthorized(403), e.error) }
        repeat(7) { server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/loop").build()) }
        try { fetcher.fetch(url()); fail() } catch (e: TorrentSearchException) { assertTrue(e.error is TorrentSearchError.InvalidResponse) }
    }
}

package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.tv.ui.files.ExternalSubtitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class LazySubtitleTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun selectedSidecarIsFetchedOnceWithOwnHeaders() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("1\n00:00:00,000 --> 00:00:01,000\nПривет\n").build())
            val file = TorrentFile(TorrentFileId(7), "film.ru.srt", 100)
            val sub = ExternalSubtitle(file, StreamHandle(server.url("/sub").toString(), 100, null,
                requestHeaders = mapOf("X-Sub" to "test")), "ru", "Russian")
            val fetcher = SubtitleFetcher(OkHttpClient(), Dispatchers.IO, folder.root)
            assertEquals(0, server.requestCount)
            val loaded = requireNotNull(fetcher.fetchOne(sub, "test", 0))
            assertTrue(loaded.file.readText().contains("Привет"))
            assertEquals("test", requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).headers["X-Sub"])
            assertEquals(loaded.file, fetcher.fetchOne(sub, "test", 0)?.file)
            assertEquals(1, server.requestCount)
            fetcher.delete("test")
            assertFalse(loaded.file.exists())
        }
    }

    @Test fun fallbackPayloadsAreNonemptyAndMatchSubtitleFormat() {
        assertTrue(emptySubtitle("vtt").decodeToString().startsWith("WEBVTT"))
        assertTrue(emptySubtitle("ass").decodeToString().contains("[Events]"))
        assertTrue(emptySubtitle("ssa").decodeToString().contains("[Events]"))
        assertTrue(emptySubtitle("srt").decodeToString().contains("-->"))
    }
}

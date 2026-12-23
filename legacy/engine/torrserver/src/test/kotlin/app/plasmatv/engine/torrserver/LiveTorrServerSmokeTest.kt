package app.plasmatv.engine.torrserver

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.core.model.torrent.TorrentFileId
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs against a real TorrServer. Skipped unless `PLASMA_LIVE_TORRSERVER_URL` is set:
 * `PLASMA_LIVE_TORRSERVER_URL=http://host:8090/ ./gradlew :engine:torrserver:test --tests '*Live*'`.
 *
 * Uses only the freely licensed Sintel test torrent (Blender Foundation, CC-BY 3.0). Verifies that
 * torrents already present on the server are left exactly as they were.
 */
class LiveTorrServerSmokeTest {
    private val baseUrl = System.getenv("PLASMA_LIVE_TORRSERVER_URL")?.takeIf { it.isNotBlank() }
    private val sintel = "08ada5a7a6183aae1e09d831df6748d566095a10"
    private val magnet = "magnet:?xt=urn:btih:$sintel&dn=Sintel" +
        "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337&tr=wss%3A%2F%2Ftracker.webtorrent.dev" +
        "&ws=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2F"
    private val client = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()

    private fun listSnapshot(): String = client.newCall(
        Request.Builder().url(baseUrl!!.toHttpUrl().newBuilder().addPathSegment("torrents").build())
            .post("""{"action":"list"}""".toRequestBody("application/json".toMediaType())).build(),
    ).execute().use { r -> Regex(""""hash":"([0-9a-f]+)".*?"stat":(\d+)""").findAll(r.body.string()).map { it.groupValues[1] + ":" + it.groupValues[2] }.sorted().joinToString() }

    @Test
    fun `open stream range and close without touching other torrents`() = runBlocking {
        assumeTrue("PLASMA_LIVE_TORRSERVER_URL not set", baseUrl != null)
        val engine = TorrServerEngine(TorrServerConfig(baseUrl!!.toHttpUrl()), client)
        val version = engine.probe()

        val before = withContext(Dispatchers.IO) { listSnapshot() }
        assumeTrue("Sintel already on the server; skipping to avoid touching user data", sintel !in before)

        val session = engine.open(TorrentLocator.Magnet(magnet, InfoHash.parse(sintel)!!))
        try {
            val meta = session.awaitMetadata(60.seconds)
            val video = meta.videoFiles.single()
            assertEquals(TorrentFileId(6), video.id)
            assertTrue(meta.files.any { it.path.endsWith("Sintel.ru.srt") })

            val missing = runCatching { session.prepare(TorrentFileId(999)) }.exceptionOrNull()
            assertEquals(TorrentEngineError.FileNotFound(TorrentFileId(999)), (missing as TorrentEngineException).error)

            val handle = session.prepare(video.id)
            withContext(Dispatchers.IO) {
                fun range(spec: String) = client.newCall(Request.Builder().url(handle.uri).header("Range", spec).build()).execute()
                range("bytes=0-1023").use { r ->
                    assertEquals(206, r.code)
                    assertEquals("bytes 0-1023/${handle.sizeBytes}", r.header("Content-Range"))
                    assertEquals(1024, r.body.bytes().size)
                }
                range("bytes=${handle.sizeBytes - 4096}-").use { r ->
                    assertEquals(206, r.code)
                    assertEquals(4096, r.body.bytes().size)
                }
                range("bytes=${handle.sizeBytes + 10}-").use { r -> assertEquals(416, r.code) }
            }
            println("live: $version files=${meta.files.size} stats=${session.stats()}")
        } finally {
            session.close()
        }
        val after = withContext(Dispatchers.IO) { listSnapshot() }
        assertEquals("server torrent list must be unchanged", before, after)
    }
}

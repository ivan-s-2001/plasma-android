package app.plasmatv.providers.torrentsearch.jackett


import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.ReleaseAudioTrack
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.ReleaseKind
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.VideoResolution
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JackettResultNormalizerTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
    private val now = Instant.parse("2026-11-16T12:00:00Z")

    private fun load(path: String, kind: JackettDialect) =
        JackettResultNormalizer(ProviderId("test"), kind)
            .normalize(json.decodeFromString(JackettResponse.serializer(), fixture(path)), now)

    @Test
    fun `jacred movie fixture keeps every item and normalizes hashes`() {
        val items = load("jacred/v2-movie.json", PeersAreLeechers)
        assertEquals(12, items.size)
        items.forEach {
            val hash = it.infoHash!!.hex
            assertEquals(40, hash.length)
            assertEquals(hash.lowercase(), hash)
            assertEquals(hash, it.sourceId)
            assertTrue(it.locator is TorrentLocator.Magnet)
            assertEquals(now, it.observedAt)
        }
    }

    @Test
    fun `merged jacred trackers are split and leechers taken as is`() {
        val first = load("jacred/v2-movie.json", PeersAreLeechers).first()
        assertEquals(listOf("rutracker", "rutor", "kinozal"), first.trackers)
        assertEquals(415, first.seeders)
        assertEquals(39, first.peers)
        assertEquals(VideoResolution.UHD_4K, first.resolution!!.value)
        assertEquals(setOf(DynamicRange.HDR), first.dynamicRange)
        assertEquals(listOf("ukr", "rus", "eng"), first.audioLanguages)
        assertEquals(setOf(ReleaseKind.MOVIE), first.kinds)
        assertEquals(2014, first.releaseYear)
        assertEquals(LocalDate.of(2026, 4, 26), first.publishDate)
        assertTrue("Дубляж" in first.voices)
        assertTrue(first.title.startsWith("Интерстеллар / Interstellar (IMAX Edition)"))
    }

    @Test
    fun `title hdr overrides wrong provider sdr flag`() {
        val item = load("jacred/v2-movie.json", PeersAreLeechers)
            .single { it.title.contains("4K, HEVC, HDR / Blu-Ray EUR") }
        assertEquals(setOf(DynamicRange.HDR), item.dynamicRange)
        assertEquals(AttributeSource.TITLE, item.dynamicRangeSource)
    }

    @Test
    fun `provider resolution used when title has none`() {
        val item = load("jacred/v2-movie.json", PeersAreLeechers)
            .first { it.title.endsWith("BDRip] Dub") }
        assertEquals(VideoResolution.SD, item.resolution!!.value)
        assertEquals(AttributeSource.PROVIDER, item.resolution!!.source)
    }

    @Test
    fun `dolby vision comes only from titles`() {
        val dv = load("jacred/v2-movie.json", PeersAreLeechers).filter { DynamicRange.DOLBY_VISION in it.dynamicRange }
        assertEquals(3, dv.size)
        dv.forEach { assertEquals(AttributeSource.TITLE, it.dynamicRangeSource) }
    }

    @Test
    fun `series fixture exposes seasons and series kind`() {
        val items = load("jacred/v2-series.json", PeersAreLeechers)
        assertEquals(8, items.size)
        assertTrue(items.all { ReleaseKind.SERIES in it.kinds })
        assertEquals(setOf(1), items[0].seasons)
        assertEquals(setOf(1, 2, 3, 4, 5), items.first { it.title.contains("1-5 сезоны") }.seasons)
    }

    @Test
    fun `jacred stream probe keeps language and title without taking audio bitrate for video`() {
        val first = load("jacred/v2-series.json", PeersAreLeechers).first()
        assertEquals(listOf("rus", "rus"), first.audioTracks.map { it.language })
        assertTrue(first.audioTracks.first().title.orEmpty().contains("Дубляж"))
        assertNull(first.videoBitrateBps)
    }

    @Test
    fun `jackett fallback reads translation and explicit video bitrate while probe wins across duplicates`() {
        val response = json.decodeFromString(JackettResponse.serializer(), """
            {"Results":[
                {"Title":"Show S01E01 1080p | ПМ (Пифагор) | Video: 9,5 Mbps | Sub (Rus, Eng)",
                 "InfoHash":"0123456789abcdef0123456789abcdef01234567","Link":"https://example.invalid/a","Seeders":40},
                {"Title":"Show S01E01 1080p","InfoHash":"0123456789abcdef0123456789abcdef01234567",
                 "Link":"https://example.invalid/b","Seeders":10,
                 "ffprobe":{"streams":[
                     {"codec_type":"video","disposition":{"attached_pic":1},"bit_rate":"400000"},
                     {"codec_type":"video","bit_rate":4800000},
                     {"codec_type":"audio","tags":{"language":"EN","handler_name":"SoundHandler"},"disposition":{"original":1}},
                     {"codec_type":"subtitle","tags":{"language":"rus"}}
                 ]}},
                {"Title":"Movie 720p Netflix Original | Video: 800 kbps","Link":"https://example.invalid/c",
                 "ffprobe":"unavailable"}
            ]}
        """.trimIndent())
        val (merged, fallback) = JackettResultNormalizer(ProviderId("test"), StandardJackettDialect).normalize(response, now)
        assertTrue(merged.voices.containsAll(listOf("Пифагор", "ПМ", "Оригинал")))
        assertEquals(listOf("eng"), merged.audioLanguages)
        assertEquals(listOf(ReleaseAudioTrack("eng", null, original = true)), merged.audioTracks)
        assertEquals(Detected(4_800_000L, AttributeSource.PROVIDER), merged.videoBitrateBps)
        assertTrue(fallback.voices.isEmpty())
        assertEquals(Detected(800_000L, AttributeSource.TITLE), fallback.videoBitrateBps)
    }

    @Test
    fun `ffprobe tags BPS and BPS-lang supply video bitrate when bit_rate is absent`() {
        val response = json.decodeFromString(JackettResponse.serializer(), """
            {"Results":[
                {"Title":"Movie A 4K","InfoHash":"0000000000000000000000000000000000000011",
                 "Link":"https://example.invalid/a","ffprobe":[
                     {"codec_type":"video","disposition":{"attached_pic":1},"tags":{"BPS":"500000"}},
                     {"codec_type":"video","tags":{"BPS":"24500000"}},
                     {"codec_type":"audio","tags":{"BPS":"640000"}}
                 ]},
                {"Title":"Movie B 4K","InfoHash":"0000000000000000000000000000000000000012",
                 "Link":"https://example.invalid/b","ffprobe":{"streams":[
                     {"codec_type":"video","tags":{"BPS-eng":"14000000"}},
                     {"codec_type":"audio","tags":{"BPS-rus":"448000"}}
                 ]}},
                {"Title":"Movie C 4K","InfoHash":"0000000000000000000000000000000000000013",
                 "Link":"https://example.invalid/c","ffprobe":[
                     {"codec_type":"video","bit_rate":"30000000","tags":{"BPS":"20000000","BPS-eng":"10000000"}}
                 ]},
                {"Title":"Movie D 4K","InfoHash":"0000000000000000000000000000000000000014",
                 "Link":"https://example.invalid/d","ffprobe":[
                     {"codec_type":"audio","tags":{"BPS-eng":"1536000"}}
                 ]}
            ]}
        """.trimIndent())
        val items = JackettResultNormalizer(ProviderId("test"), PeersAreLeechers).normalize(response, now)
        assertEquals(Detected(24_500_000L, AttributeSource.PROVIDER), items[0].videoBitrateBps)
        assertEquals(Detected(14_000_000L, AttributeSource.PROVIDER), items[1].videoBitrateBps)
        assertEquals(Detected(30_000_000L, AttributeSource.PROVIDER), items[2].videoBitrateBps)
        assertNull(items[3].videoBitrateBps)
    }

    @Test
    fun `empty response gives empty list`() {
        assertTrue(load("jacred/v2-empty.json", PeersAreLeechers).isEmpty())
    }

    @Test
    fun `jackett duplicates merge by hash, peers become leechers, broken items dropped`() {
        val items = load("jackett/v2-synthetic.json", StandardJackettDialect)
        assertEquals(2, items.size)

        val merged = items[0]
        assertEquals("0123456789abcdef0123456789abcdef01234567", merged.sourceId)
        // First-seen order; the primary record is the higher-seeded duplicate.
        assertEquals(listOf("examplepublic", "otherpublic"), merged.trackers)
        assertEquals(80, merged.seeders)
        assertEquals(10, merged.peers)
        // Higher-seeded duplicate has no magnet, only an API-key link: stays a secret file locator.
        assertTrue(merged.locator is TorrentLocator.TorrentFile)
        assertNull(merged.publishDate)
        assertEquals(setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10), merged.dynamicRange)

        val noHash = items[1]
        assertTrue(noHash.sourceId.startsWith("nohash:"))
        assertNull(noHash.infoHash)
        assertEquals(setOf(ReleaseKind.SERIES), noHash.kinds)
        assertEquals(LocalDate.of(2023, 2, 3), noHash.publishDate)
    }

    @Test
    fun `api key never appears in candidate string form`() {
        val text = load("jackett/v2-synthetic.json", StandardJackettDialect).joinToString()
        assertFalse(text.contains("FIXTURE_API_KEY"))
    }
    @Test fun `the candidate contains only the cleaned magnet and retains the info hash`() {
        val raw = "magnet:?xt=urn:btih:0000000000000000000000000000000000000001&dn=Fixture%20Name" + "&tr=" + java.net.URLEncoder.encode("https://tracker.example/ann?passkey=0000&magnet", "UTF-8")
        val candidate = JackettResultNormalizer(ProviderId("fixture"), PeersAreLeechers).normalize(
            JackettResponse(listOf(JackettResult(title = "Fixture", magnetUri = raw))),
            Instant.EPOCH,
        ).single()
        assertEquals("magnet:?xt=urn:btih:0000000000000000000000000000000000000001&dn=Fixture%20Name" + "&tr=" + java.net.URLEncoder.encode("https://tracker.example/ann?magnet", "UTF-8"), (candidate.locator as TorrentLocator.Magnet).uri)
        assertEquals("0000000000000000000000000000000000000001", candidate.infoHash?.hex)
    }
}

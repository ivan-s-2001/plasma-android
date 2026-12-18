package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.playback.TorrentSessionHolder
import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchPickTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 1399)
    private val movie = MediaId.tmdb(MediaType.MOVIE, 157336)
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val tv = TvCapabilities(emptySet(), setOf(VideoCodec.H264, VideoCodec.HEVC))
    private val seasons = listOf(SeasonSummary(0, "Спецвыпуски", 2, null, null), SeasonSummary(1, "Сезон 1", 10, null, null),
        SeasonSummary(2, "Сезон 2", 8, null, null))
    private val details = MediaDetails(MediaSummary(movie, "Интерстеллар", "Interstellar", 2014, null, emptyList(), null,
        Artwork(null, null)), null, 169, null, null, emptyList(), emptyList())

    private fun release(n: Int, title: String = "Интерстеллар 1080p Дубляж", seeders: Int = 50, voices: List<String> = emptyList(),
                        languages: List<String> = emptyList(), size: Long? = 21_960_000_000L): SourceCandidate {
        val h = InfoHash.parse(n.toString(16).padStart(40, '0'))!!
        return SourceCandidate(ProviderId("test"), h.hex, title, listOf("rutracker"), TorrentLocator.Magnet("magnet:?xt=urn:btih:${h.hex}", h),
            null, size, seeders, 3, Instant.EPOCH, null, Detected(VideoResolution.FULL_HD, AttributeSource.TITLE), emptySet(), null, null,
            voices, languages, emptySet(), emptySet(), null)
    }

    private fun entry(ep: EpisodeRef, position: Long, duration: Long) =
        ContinueEntry(series, ep, SourceKey("btih:${hash.hex}/1"), "S01E01.mkv", position, duration, 0, null)

    @Test fun `series starts the first regular episode, the started one, or the one after a finished one`() {
        assertEquals(EpisodeRef(series, 1, 1), watchEpisode(series, seasons, null))
        assertEquals(EpisodeRef(series, 1, 3), watchEpisode(series, seasons, entry(EpisodeRef(series, 1, 3), 600_000, 3_000_000)))
        assertEquals(EpisodeRef(series, 1, 4), watchEpisode(series, seasons, entry(EpisodeRef(series, 1, 3), 2_990_000, 3_000_000)))
        // Last episode of a season → first of the next one.
        assertEquals(EpisodeRef(series, 2, 1), watchEpisode(series, seasons, entry(EpisodeRef(series, 1, 10), 2_990_000, 3_000_000)))
        assertNull(watchEpisode(movie, seasons, null))
    }

    @Test fun `summary shows only stated facts`() {
        val prefs = AutoPickPreferences()
        assertEquals("1080p · RU Дубляж (WinMedia) · 20,5 ГБ · 822 сида",
            pickSummary(release(1, seeders = 822, voices = listOf("Дубляж", "WinMedia"), languages = listOf("rus")), prefs, TestStrings.ru))
        // No reported language: no «RU»; the provider's studio name is shown, not used for the choice.
        assertEquals("1080p · Дубляж (HDRezka Studio) · 20,5 ГБ · 5 сидов",
            pickSummary(release(2, seeders = 5, voices = listOf("HDRezka Studio")), AutoPickPreferences(), TestStrings.ru))
        assertEquals("1080p · 31 сид", pickSummary(release(3, "Film 1080p", seeders = 31, size = null), AutoPickPreferences(), TestStrings.ru))
    }

    @Test fun `requested season year overrides title year and fallback summary shows actual resolution`() {
        val fhd = release(1)
        val uhd = release(2, "Сериал 2160p WEB-DL Дубляж")
            .copy(resolution = Detected(VideoResolution.UHD_4K, AttributeSource.TITLE))
        val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.UHD_4K))
        val d = details.copy(seasons = seasons.map {
            if (it.number == 2) it.copy(airDate = java.time.LocalDate.of(2015, 1, 1)) else it
        })
        fun pick(season: Int) = watchPickOf(listOf(uhd, fhd), prefs, tv, EpisodeRef(series, season, 1),
            autoPickContext(d, episode = 1, season = season)) as WatchPick.Picked
        assertEquals(fhd, pick(1).ranked.first())
        assertTrue(pickSummary(pick(1).ranked.first(), prefs, TestStrings.ru).startsWith("1080p ·"))
        assertEquals(uhd, pick(2).ranked.first())
        assertTrue(pickSummary(pick(2).ranked.first(), prefs, TestStrings.ru).startsWith("4K ·"))
    }

    @Test fun `failure reason reaches the card`() {
        val pick = watchPickOf(listOf(release(1, seeders = 2)), AutoPickPreferences(), tv, null) as WatchPick.Failed
        assertTrue(pick.reason, pick.reason.startsWith("Подходящие раздачи есть, но у них меньше 5 сидов"))
        assertEquals("Matching releases have fewer than 5 seeders (best: 2).", pick.localizedReason(TestStrings.en))
        assertFalse(pick.searchFailed)
        val unknownTv = watchPickOf(listOf(release(1)), AutoPickPreferences(), null, null) as WatchPick.Failed
        assertEquals("Could not check which video formats this TV supports.", unknownTv.localizedReason(TestStrings.en))
        val picked = watchPickOf((1..5).map { release(it) }, AutoPickPreferences(), tv, null) as WatchPick.Picked
        assertEquals(MAX_AUTO_ATTEMPTS, picked.ranked.size)
    }

    @Test fun `quality and audio mismatch text is localized and does not claim a single tier was searched`() {
        val uhd = release(1).copy(resolution = Detected(VideoResolution.UHD_4K, AttributeSource.TITLE))
        val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.HD, VideoResolution.FULL_HD))
        val quality = watchPickOf(listOf(uhd), prefs, tv, null) as WatchPick.Failed
        assertEquals("Нет раздач в 1080p или 720p. Доступные разрешения: 4K.", quality.localizedReason(TestStrings.ru))
        assertEquals("No releases in 1080p or 720p. Available resolutions: 4K.", quality.localizedReason(TestStrings.en))
        val voice = watchPickOf(listOf(release(2, title = "Film 1080p")), prefs, tv, null) as WatchPick.Failed
        assertTrue(voice.localizedReason(TestStrings.ru).startsWith("Нет раздач с выбранной озвучкой"))
        assertTrue(voice.localizedReason(TestStrings.en).startsWith("No releases with the selected audio"))
        assertFalse(voice.localizedReason(TestStrings.en).contains("1080p"))
    }

    @Test fun `file of a series release follows the episode, ambiguous names fall back to the list`() {
        val files = listOf(TorrentFile(TorrentFileId(1), "Show/S01E01.mkv", 10), TorrentFile(TorrentFileId(2), "Show/S01E02.mkv", 10),
            TorrentFile(TorrentFileId(3), "Show/Sample/sample.mkv", 1))
        val md = TorrentMetadata(hash, "Show", files)
        assertEquals(files[1], autoFile(md, series, EpisodeRef(series, 1, 2), emptyMap(), emptySet()))
        assertNull(autoFile(md, series, EpisodeRef(series, 1, 5), emptyMap(), emptySet()))
        // A mapping the user confirmed wins over the name.
        assertEquals(files[0], autoFile(md, series, EpisodeRef(series, 1, 2),
            mapOf(SourceKey.torrent(hash, TorrentFileId(1)) to EpisodeRef(series, 1, 2), SourceKey.torrent(hash, TorrentFileId(2)) to EpisodeRef(series, 1, 3)), emptySet()))
        val twins = TorrentMetadata(hash, "Show", listOf(TorrentFile(TorrentFileId(1), "a/S01E02.mkv", 10), TorrentFile(TorrentFileId(2), "b/S01E02.mkv", 10)))
        assertNull(autoFile(twins, series, EpisodeRef(series, 1, 2), emptyMap(), emptySet()))
    }

    @Test fun `auto file uses release context but leaves combined episodes for review`() {
        val target = EpisodeRef(series, 2, 3)
        val plain = TorrentFile(TorrentFileId(12), "03.mkv", 10)
        val next = TorrentFile(TorrentFileId(13), "04.mkv", 10)
        val metadata = TorrentMetadata(hash, "Show", listOf(plain, next))
        assertEquals(plain, autoFile(metadata, series, target, emptyMap(), emptySet(), "Show Season 2"))
        val combined = metadata.copy(files = listOf(plain.copy(path = "Show.S02E03-E04.x264.mkv")))
        assertNull(autoFile(combined, series, target, emptyMap(), emptySet()))
    }

    @Test fun `movie plays its only full video, several videos open the list`() {
        val one = TorrentMetadata(hash, "Film", listOf(TorrentFile(TorrentFileId(1), "Film.mkv", 10), TorrentFile(TorrentFileId(2), "sample.mkv", 1)))
        assertEquals(TorrentFileId(1), autoFile(one, null, null, emptyMap(), emptySet())?.id)
        val two = TorrentMetadata(hash, "Film", listOf(TorrentFile(TorrentFileId(1), "CD1.mkv", 10), TorrentFile(TorrentFileId(2), "CD2.mkv", 10)))
        assertNull(autoFile(two, null, null, emptyMap(), emptySet()))
    }

    @Test fun `leaving the card cancels the search and nothing is cached`() = runTest {
        var searches = 0
        var cancelled = false
        val answer = CompletableDeferred<List<SourceCandidate>>()
        val picker = WatchPickSearch({ _, _ -> searches++; try { answer.await() } catch (e: CancellationException) { cancelled = true; throw e } }, { tv })
        val card = launch { picker.run("jacred", true, AutoPickPreferences(), details, null) }
        runCurrent()
        assertEquals(WatchPick.Searching, picker.state.value)
        card.cancel(); runCurrent()
        assertTrue(cancelled)
        assertEquals(WatchPick.Searching, picker.state.value)
        // Reopened: a new search, which then is kept for preference changes.
        val again = CompletableDeferred(listOf(release(1)))
        val second = WatchPickSearch({ _, _ -> searches++; again.await() }, { tv })
        second.run("jacred", true, AutoPickPreferences(), details, null)
        assertTrue(second.state.value is WatchPick.Picked)
        second.run("jacred", true, AutoPickPreferences(minSeeders = 100), details, null)
        assertTrue(second.state.value is WatchPick.Failed)
        assertEquals(2, searches)
        // Another endpoint searches again; «not needed» (Продолжить / off) does not search.
        second.run("jackett", false, AutoPickPreferences(), details, null)
        assertEquals(WatchPick.Off, second.state.value)
        assertEquals(2, searches)
    }

    @Test fun `failed search is reported and retried next time`() = runTest {
        var calls = 0
        val picker = WatchPickSearch({ _, _ -> calls++; if (calls == 1) throw TorrentSearchException(TorrentSearchError.Timeout) else listOf(release(1)) }, { tv })
        picker.run("jacred", true, AutoPickPreferences(), details, null)
        assertTrue((picker.state.value as WatchPick.Failed).searchFailed)
        picker.run("jacred", true, AutoPickPreferences(), details, null)
        assertTrue(picker.state.value is WatchPick.Picked)
    }

    // ---- Session ownership in the auto flow (TorrentSelection with a file chooser) ----

    private inner class Session(val h: InfoHash, private val files: List<TorrentFile>) : TorrentSession {
        override val infoHash = h
        var closed = 0
        val prepared = mutableListOf<TorrentFileId>()
        var metadata: suspend () -> TorrentMetadata = { TorrentMetadata(h, "x", files) }
        override suspend fun awaitMetadata(timeout: Duration) = metadata()
        override suspend fun prepare(fileId: TorrentFileId): StreamHandle { prepared += fileId; return StreamHandle("http://example.test/s", 10, null) }
        override suspend fun close() { closed++ }
        override suspend fun stats() = TorrentStats(TorrentState.WORKING, null, null, null, null, null)
    }

    @Test fun `auto flow plays the chosen file, next release closes the stalled one, leaving closes the last`() = runTest {
        val files = listOf(TorrentFile(TorrentFileId(1), "S01E01.mkv", 10), TorrentFile(TorrentFileId(2), "S01E02.mkv", 10))
        val sessions = mutableListOf<Session>()
        val stalled = CompletableDeferred<TorrentMetadata>()
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) {
            object : TorrentEngine {
                override suspend fun probe() = "MatriX.test"
                override suspend fun open(locator: TorrentLocator): TorrentSession =
                    Session(locator.infoHash!!, files).also { if (sessions.isEmpty()) it.metadata = { stalled.await() }; sessions += it }
            }
        }
        val episode = EpisodeRef(series, 1, 2)
        val chooser: suspend (TorrentMetadata) -> TorrentFile? = { md -> autoFile(md, series, episode, emptyMap(), emptySet()) }
        selection.select(release(1), chooseFile = chooser); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Opening)
        // «Следующая раздача»: the first (no peers) session is released before the next is used.
        selection.select(release(2), chooseFile = chooser); runCurrent()
        assertEquals(1, sessions[0].closed)
        val ready = selection.state.value as TorrentSelectionState.Ready
        assertEquals(TorrentFileId(2), ready.file.id)
        assertEquals(listOf(TorrentFileId(2)), sessions[1].prepared)
        // Back to the card.
        selection.clear(); runCurrent()
        assertEquals(1, sessions[1].closed)
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
    }

    @Test fun `auto flow without a matching file shows the list and keeps the session`() = runTest {
        val files = listOf(TorrentFile(TorrentFileId(1), "a.mkv", 10), TorrentFile(TorrentFileId(2), "b.mkv", 10))
        val session = Session(hash, files)
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) {
            object : TorrentEngine {
                override suspend fun probe() = "MatriX.test"
                override suspend fun open(locator: TorrentLocator): TorrentSession = session
            }
        }
        selection.select(release(1), chooseFile = { md -> autoFile(md, series, EpisodeRef(series, 1, 1), emptyMap(), emptySet()) }); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        assertEquals(0, session.closed)
        selection.clear(); runCurrent()
        assertEquals(1, session.closed)
    }
}

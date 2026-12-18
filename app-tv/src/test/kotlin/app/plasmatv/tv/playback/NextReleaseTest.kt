package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.AutoPickContext
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.core.model.source.VideoCodec
import app.plasmatv.core.model.source.VideoResolution
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** «Следующая серия» из другой раздачи через автоподбор (решение 2026-12-16). */
class NextReleaseTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 1399)
    private val tv = TvCapabilities(emptySet(), setOf(VideoCodec.H264, VideoCodec.HEVC))

    private fun season(number: Int, episodes: Int) = SeasonSummary(number, "Сезон $number", episodes, null, null)

    private fun details(seasons: List<SeasonSummary>, lastAired: EpisodeRef?): MediaDetails =
        MediaDetails(MediaSummary(series, "Сериал", "Series", 2010, null, emptyList(), null, Artwork(null, null)),
            null, 50, null, null, emptyList(), seasons,
            lastAiredEpisode = lastAired?.let { EpisodeSummary(it, "Серия", null, null, 50, null) })

    private var counter = 0

    private fun release(
        title: String = "Сериал 1080p | Дубляж",
        voices: List<String> = emptyList(),
        seasons: Set<Int> = emptySet(),
        seeders: Int = 50,
    ): app.plasmatv.core.model.source.SourceCandidate {
        val hex = (++counter).toString(16).padStart(40, '0')
        return app.plasmatv.core.model.source.SourceCandidate(
            ProviderId("test"), hex, title, listOf("rutracker"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:$hex", InfoHash.parse(hex)!!), null, 21_960_000_000L, seeders, 3,
            Instant.EPOCH, null, Detected(VideoResolution.FULL_HD, AttributeSource.TITLE), emptySet(), null, null,
            voices, emptyList(), seasons, emptySet(), null,
        )
    }

    @Test
    fun `последняя серия сезона - следующая берётся из следующего`() {
        val d = details(listOf(season(3, 10), season(4, 8)), EpisodeRef(series, 4, 8))
        assertEquals(EpisodeRef(series, 4, 1), nextAiredEpisode(EpisodeRef(series, 3, 10), d))
    }

    @Test
    fun `неполная раздача - следующая серия того же сезона`() {
        val d = details(listOf(season(3, 10), season(4, 8)), EpisodeRef(series, 4, 8))
        assertEquals(EpisodeRef(series, 3, 7), nextAiredEpisode(EpisodeRef(series, 3, 6), d))
    }

    @Test
    fun `следующая серия ещё не вышла - карточки нет`() {
        val d = details(listOf(season(3, 10), season(4, 8)), EpisodeRef(series, 3, 10))
        assertNull(nextAiredEpisode(EpisodeRef(series, 3, 10), d))
    }

    @Test
    fun `нет последней вышедшей серии - карточки нет`() {
        val d = details(listOf(season(3, 10)), null)
        assertNull(nextAiredEpisode(EpisodeRef(series, 3, 10), d))
    }

    @Test
    fun `спецвыпуски сезона 0 не становятся следующим`() {
        val d = details(listOf(season(0, 2), season(1, 10)), EpisodeRef(series, 1, 10))
        assertNull(nextAiredEpisode(EpisodeRef(series, 1, 10), d))
    }

    @Test
    fun `та же студия озвучки - первыми, порядок внутри яруса сохраняется`() {
        val current = release(title = "Сериал 1080p", voices = listOf("LostFilm"))
        val a = release(title = "Сериал 1080p", voices = listOf("LostFilm"))
        val b = release(title = "Сериал 1080p | Дубляж", voices = listOf("Дубляж", "Студия X"))
        val c = release(title = "Сериал 1080p", voices = listOf("LostFilm"))
        assertEquals(listOf(a, c, b), preferSameVoice(listOf(a, b, c), current))
    }

    @Test
    fun `студия не совпала, вид перевода совпал - он первый`() {
        val current = release(title = "Сериал 1080p | MVO")
        val x = release(title = "Сериал 1080p")
        val y = release(title = "Сериал 1080p | MVO")
        val z = release(title = "Сериал 1080p | LostFilm")
        assertEquals(listOf(y, x, z), preferSameVoice(listOf(x, y, z), current))
    }

    @Test
    fun `у текущей раздачи нет ни студии, ни вида - порядок не меняется`() {
        val current = release(title = "Сериал 1080p")
        val a = release(title = "Сериал 1080p | MVO")
        val b = release(title = "Сериал 1080p | Дубляж")
        assertEquals(listOf(a, b), preferSameVoice(listOf(a, b), current))
    }

    @Test
    fun `текущая раздача не возвращается - берётся другая`() {
        val current = release(title = "Сериал 1080p | Дубляж", seasons = setOf(3, 4))
        val other = release(title = "Сериал 1080p | Дубляж", seasons = setOf(4))
        val result = pickNextRelease(listOf(current, other), current, EpisodeRef(series, 4, 1),
            AutoPickPreferences(), tv, AutoPickContext(episode = 1))
        assertEquals(other, result)
    }

    @Test
    fun `same studio upscale stays behind a regular release when the current release is excluded`() {
        val current = release(voices = listOf("LostFilm"), seasons = setOf(1))
            .copy(resolution = Detected(VideoResolution.UHD_4K, AttributeSource.TITLE))
        val upscale = release("Сериал 2160p Upscale Дубляж", voices = listOf("LostFilm"), seasons = setOf(1))
            .copy(resolution = current.resolution)
        val regular = release(voices = listOf("NewStudio"), seasons = setOf(1))
        val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.UHD_4K))
        assertEquals(regular, pickNextRelease(listOf(current, upscale, regular), current,
            EpisodeRef(series, 1, 2), prefs, tv, AutoPickContext(episode = 2)))
    }

    @Test
    fun `нет раздач с нужным сезоном`() {
        val current = release(title = "Сериал 1080p | Дубляж", seasons = setOf(3))
        val only3 = release(title = "Сериал 1080p | Дубляж", seasons = setOf(3))
        val result = pickNextRelease(listOf(only3), current, EpisodeRef(series, 4, 1),
            AutoPickPreferences(), tv, AutoPickContext(episode = 1))
        assertNull(result)
    }
}
package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import java.time.Instant
import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.*
import org.junit.Test

class ReleasePresentationTest {
    private val show = MediaId.tmdb(MediaType.SERIES, 1)
    private val details = MediaDetails(
        MediaSummary(show, "Под куполом", "Under the Dome", 2013, null, emptyList(), null, Artwork(null, null)),
        null, 42, null, null, emptyList(), (1..3).map { SeasonSummary(it, "Season $it", 13, null, null) },
        originalLanguage = "en",
    )
    private val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
    private fun release(title: String, bytes: Long? = 75_957_741_404L) = SourceCandidate(
        ProviderId("fixture"), hash.hex, title, emptyList(), TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
        null, bytes, 40, 70, Instant.EPOCH, null, null, emptySet(), null, null,
        emptyList(), emptyList(), setOf(1), emptySet(), null,
    )

    @Test fun `qxr pack uses all 39 episodes even when the provider reports season one`() {
        val candidate = release("Under the Dome (2013) S01-S03 (1080p BluRay x265 10bit EAC3 5.1 Celdra) [QxR]")
        assertEquals("Общий ≈ 6,2 Мбит/с", releasePresentation(candidate, details, TestStrings.ru).bitrate)
        assertTrue(releasePresentation(candidate, details, TestStrings.ru).audio.isEmpty())
    }

    @Test fun `explicit episode ranges use only included episodes`() {
        val bytes = 3L * 42 * 60 * 1_000_000
        for (title in listOf("Сезон 1: 3–5 серии из 13", "Show S02E01-E03", "Show 2x01-03")) {
            assertEquals(title, 8_000_000.0, estimatedReleaseBitrate(release(title, bytes), details)!!, 0.001)
        }
        assertEquals("Общий ≈ 2,4 Мбит/с",
            releasePresentation(release("Под куполом (1 сезон: 1–13 серии из 13) ПМ (Пифагор)", 9_771_000_000L), details, TestStrings.ru).bitrate)
        assertNull(estimatedReleaseBitrate(release("Show S01-S03 episodes 01-05"), details))
        val episodeSize = 42L * 60 * 500_000
        assertEquals(4_000_000.0, estimatedReleaseBitrate(release("Show S02E03", episodeSize), details)!!, 0.001)
        assertEquals(8_000_000.0, estimatedReleaseBitrate(release("Show S02", 13L * 42 * 60 * 1_000_000), details)!!, 0.001)
    }

    @Test fun `movie runtime and last known episode runtime can be used without more requests`() {
        val film = details.copy(summary = details.summary.copy(id = MediaId.tmdb(MediaType.MOVIE, 2)), runtimeMinutes = 100)
        assertEquals("Общий ≈ 8,0 Мбит/с", releasePresentation(release("Movie 1080p", 6_000_000_000L), film, TestStrings.ru).bitrate)
        val last = EpisodeSummary(EpisodeRef(show, 3, 13), "Last", null, null, 42, null)
        assertNotNull(estimatedReleaseBitrate(release("Show S02E03"), details.copy(runtimeMinutes = null, lastAiredEpisode = last)))
    }

    @Test fun `unknown coverage, duration or size has no estimate`() {
        assertNull(estimatedReleaseBitrate(release("Show 1080p"), details))
        assertNull(estimatedReleaseBitrate(release("Show S01-S04"), details))
        assertNull(estimatedReleaseBitrate(release("Show S02E03", bytes = null), details))
        assertNull(estimatedReleaseBitrate(release("Show S02E03"), details.copy(runtimeMinutes = null)))
    }

    @Test fun `one declared studio and voice type share a label and can both filter the list`() {
        val candidate = release("Show Season 1").copy(voices = listOf("Пифагор", "ПМ"), audioLanguages = listOf("rus"))
        val presentation = releasePresentation(candidate, details, TestStrings.ru)
        assertEquals(listOf("RU · ПМ (Пифагор)"), presentation.audio)
        assertEquals(setOf("Пифагор", "ПМ", "RU"), presentation.voiceFilters)
    }

    @Test fun `measured video bitrate takes priority and audio language alone does not assert original`() {
        val candidate = release("Show S01-S03").copy(
            videoBitrateBps = Detected(4_800_000L, AttributeSource.PROVIDER),
            audioLanguages = listOf("eng"),
            audioTracks = listOf(ReleaseAudioTrack("eng", null)),
        )
        val withoutOriginal = releasePresentation(candidate, details, TestStrings.ru)
        assertEquals("Видео 4,8 Мбит/с", withoutOriginal.bitrate)
        assertEquals(listOf("EN · язык оригинала"), withoutOriginal.audio)
        assertFalse("Оригинал" in withoutOriginal.voiceFilters)
        val withOriginal = releasePresentation(candidate.copy(
            audioTracks = listOf(ReleaseAudioTrack("eng", null, original = true)),
        ), details, TestStrings.ru)
        assertEquals(listOf("EN · Оригинал"), withOriginal.audio)
        assertTrue("Оригинал" in withOriginal.voiceFilters)
    }

    @Test fun `subtitle languages are extracted and marked with subtitle chip kind`() {
        val esub = release("The Odyssey (2026) 1080p BRRip x265 DDP 5.1 [Hin, Eng] ESub | 1337x")
        val esubPres = releasePresentation(esub, details, TestStrings.ru)
        assertEquals(listOf("EN"), esubPres.subtitles)

        val multiSub = release("Show 1080p [Sub: Rus, Eng]")
        val multiPres = releasePresentation(multiSub, details, TestStrings.ru)
        assertEquals(listOf("RU", "EN"), multiPres.subtitles)

        val chips = releaseChips(multiSub.copy(voices = listOf("Пифагор", "ПМ"), audioLanguages = listOf("rus")),
            releasePresentation(multiSub.copy(voices = listOf("Пифагор", "ПМ"), audioLanguages = listOf("rus")), details, TestStrings.ru),
            text = TestStrings.ru)
        assertTrue(chips.any { it.label == "RU · ПМ (Пифагор)" && it.kind == app.plasmatv.design.ReleaseTagKind.Audio })
        assertTrue(chips.any { it.label == "RU" && it.kind == app.plasmatv.design.ReleaseTagKind.Subtitles })
        assertTrue(chips.any { it.label == "EN" && it.kind == app.plasmatv.design.ReleaseTagKind.Subtitles })
    }
}

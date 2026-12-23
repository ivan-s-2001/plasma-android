package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import org.junit.Assert.*
import org.junit.Test

class EpisodeTagsTest {
    private fun t(path: String) = EpisodeTags.parse(path)

    @Test fun `transliterated sezon and serija`() {
        assertEquals(EpisodeTag(1, 1), t("Family Guy-Season. 1-3/Season.1/Griffini.1.sezon.01.serija.iz.07.1999.XviD.DVDRip.avi"))
        assertEquals(EpisodeTag(1, 5), t("Griffini.1.sezon.05.serija.iz.07.1999.XviD.DVDRip.avi"))
    }

    @Test fun `common patterns`() {
        assertEquals(EpisodeTag(2, 3), t("Show/Show.S02E03.1080p.WEB-DL.mkv"))
        assertEquals(EpisodeTag(1, 12), t("show.s1e12.mkv"))
        assertEquals(EpisodeTag(3, 7), t("Show 3x07 Title.mkv"))
        assertEquals(EpisodeTag(2, 5), t("Сезон 2/Серия 5.mkv"))
        assertEquals(EpisodeTag(1, 4), t("Season 1/04 серия.avi"))
        assertEquals(EpisodeTag(null, 8), t("Show.E08.mkv"))
        assertEquals(EpisodeTag(4, 2), t("S04/Show.Ep02.mkv"))
    }

    @Test fun `resolutions and years are not episodes`() {
        assertNull(t("Movie.2019.1920x1080.mkv"))
        assertNull(t("Movie (2004) BDRip 720p.mkv"))
        assertNull(t("Movie.2160p.HDR.mkv"))
    }

    @Test fun `localized labels and numeric files use their own season context`() {
        val cases = mapOf(
            "Show/Сезон 4/07.mkv" to EpisodeTag(4, 7),
            "Show/1-й сезон/03. Название.mkv" to EpisodeTag(1, 3),
            "Show/Season 2/Episode 5/video.mkv" to EpisodeTag(2, 5),
            "Show/Season 02 Episode 07.mkv" to EpisodeTag(2, 7),
            "Show/5-й сезон 09-я серия.mkv" to EpisodeTag(5, 9),
            "Show/2 сезон 24 серия.mkv" to EpisodeTag(2, 24),
            "Show/Сезон № 2 Сер. № 4.mkv" to EpisodeTag(2, 4),
            "Show/Season: 2/Show (04 из 10).mkv" to EpisodeTag(2, 4),
            "Show/Season 2/Show.5of9.mkv" to EpisodeTag(2, 5),
            "Show/Temporada 2 Capítulo 3.mkv" to EpisodeTag(2, 3),
            "Show\\S3\\09.mkv" to EpisodeTag(3, 9),
            "Show S001.E3v2.mkv" to EpisodeTag(1, 3),
            "Show.2x3.mkv" to EpisodeTag(2, 3),
            "Show.2x03.x264.mkv" to EpisodeTag(2, 3),
            "Show.S02E03.x265.mkv" to EpisodeTag(2, 3),
            "Show.S02E03-x264.mkv" to EpisodeTag(2, 3),
            "Show/Сезон: 2 Серія: 4.mkv" to EpisodeTag(2, 4),
            "Show.S02E03.Episode.3.mkv" to EpisodeTag(2, 3),
            "Show.С02Е03.mkv" to EpisodeTag(2, 3),
            "Show/Specials/E01.mkv" to EpisodeTag(0, 1),
            "Season 1/[Group] Show - 07v2 [1080p].mkv" to EpisodeTag(1, 7),
        )
        for ((path, expected) in cases) assertEquals(path, expected, t(path))
        assertEquals(EpisodeTag(1, 5), EpisodeTags.parse("Show.Part5.1080p.mkv", seasonHint = 1))
        assertEquals(EpisodeTag(2, 7), EpisodeTags.parse("07.mkv", seasonHint = 2))
        assertEquals(EpisodeTag(3, 7), EpisodeTags.parse("S03/07.mkv", seasonHint = 2))
    }

    @Test fun `packs and combined episodes do not yield a single identity`() {
        for (path in listOf("S01E01E02", "S01E01-E04", "S01E01-S01E02", "1x01x02", "1x01-1x02", "Ep01-02",
            "01-04 серии", "01-04", "Series 1-я серия и 2-я серия")) {
            assertNull(path, EpisodeTags.parse("$path.mkv", seasonHint = 1))
        }
        assertNull(t("Show S01-S04/E01.mkv")?.season)
        assertNull(t("Show 1-4 сезоны/E01.mkv")?.season)
        assertNull(EpisodeTags.season("Show [Сезон 1-4] WEB-DL"))
        assertNull(EpisodeTags.season("Show Season 1, Season 2"))
    }

    @Test fun `combined file advertises a consecutive range without a single episode identity`() {
        for (stem in listOf("S03E01-E02", "S03E01–02", "S03E01E02", "S03E01 - S03E02")) {
            val path = "Show S01-S03/Show S03/Show - $stem - Double episode (1080p x265).mkv"
            assertEquals(path, CombinedEpisodes(3, 1..2), EpisodeTags.combined(path))
            assertNull(EpisodeTags.parse(path))
        }
        assertNull(EpisodeTags.combined("S03E01E03.mkv"))
        assertNull(EpisodeTags.combined("S02E13-S03E01.mkv"))
        assertNull(EpisodeTags.combined("S03E01-E02-E05.mkv"))
    }

    @Test fun `weak numbers and technical tokens stay unassigned`() {
        assertNull(t("Show/07.mkv"))
        assertNull(EpisodeTags.parse("Show/Season 2/[Group] Show - 07v2.mkv"))
        for (path in listOf("1080", "720p", "960x540", "5.1.x264", "5 x265", "2024-03-06", "Extras/07", "NCOP 01")) {
            assertNull(path, EpisodeTags.parse("$path.mkv", seasonHint = 1))
        }
    }

    @Test fun `subtitles of a series match their episode`() {
        fun f(id: Int, path: String) = TorrentFile(TorrentFileId(id), path, 1)
        val files = listOf(
            f(1, "S01/Show.S01E01.mkv"), f(2, "S01/Show.S01E02.mkv"),
            f(3, "Subs/Rus/Show.S01E01.rus.srt"), f(4, "Subs/Rus/Show.S01E02.rus.srt"),
            f(5, "Subs/Eng/Show.S01E02.eng.ass"), f(6, "S01/Show.S01E02.forced.srt"), f(7, "Subs/Show.S01E02.sup"),
        )
        val matched = ExternalSubtitleMatcher.match(files[1], files)
        assertEquals(listOf(4, 5, 6), matched.map { it.file.id.value })
        assertEquals(listOf("ru", "en", null), matched.map { it.language })
        assertEquals("forced", matched.last().label)
    }

    @Test fun `single movie takes every supported subtitle`() {
        val files = listOf(TorrentFile(TorrentFileId(1), "Movie/Movie.mkv", 1), TorrentFile(TorrentFileId(2), "Movie/Subs/Russian.srt", 1),
            TorrentFile(TorrentFileId(3), "Movie/sample/sample.mkv", 1))
        val m = ExternalSubtitleMatcher.match(files[0], files)
        assertEquals(listOf(2), m.map { it.file.id.value })
        assertEquals("ru", m[0].language)
    }

    @Test fun `ambiguous language is unknown and labels are sanitized`() {
        assertNull(ExternalSubtitleMatcher.guessLanguage("Subs/rus+eng.srt"))
        assertEquals("a b", sanitizeLabel("a\u0000\n  b"))
        assertEquals(60, sanitizeLabel("x".repeat(200)).length)
    }
}

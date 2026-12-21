package app.plasmatv.tv.ui.files

import app.plasmatv.tv.R
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ManualEpisodeFile
import app.plasmatv.tv.data.history.SourceKey
import org.junit.Assert.*
import org.junit.Test

class EpisodePlanTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 1399)
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private fun f(id: Int, path: String) = TorrentFile(TorrentFileId(id), path, 1)
    private fun key(id: Int) = SourceKey.torrent(hash, TorrentFileId(id))
    private fun ep(s: Int, e: Int) = EpisodeRef(series, s, e)

    private val files = listOf(f(3, "Show/E03.mkv"), f(1, "Show/E01.mkv"), f(2, "Show/E02.mkv"), f(9, "Show/Extras/Making of.mkv"))

    @Test fun previousSkipsExtrasAndStopsAtStart() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), setOf(2))
        assertEquals(key(1), EpisodePlan.previous(rows, key(2))?.source)
        assertNull(EpisodePlan.previous(rows, key(1)))
        assertNull(EpisodePlan.previous(rows, key(9)))
        assertNull(EpisodePlan.previous(rows, key(42)))
        assertNull(EpisodePlan.previous(rows.filterNot { it.source == key(2) }, key(3)))
    }

    @Test fun previousRejectsAmbiguousAndDisplacedEpisodes() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), setOf(2))
        assertNull(EpisodePlan.previous(rows.map { if (it.source == key(1)) it.copy(conflicting = true) else it }, key(2)))
        assertNull(EpisodePlan.previous(rows.map { if (it.source == key(1)) it.copy(displaced = true) else it }, key(2)))
    }

    @Test fun previousUsesLastFileOfPriorSeasonAndHandlesCombinedFiles() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), setOf(2))
        val prior = rows[0].copy(manual = listOf(ep(1, 8), ep(1, 9)))
        val first = rows[1].copy(manual = listOf(ep(2, 1), ep(2, 2)))
        val both = listOf(prior, first, rows[2])
        assertEquals(prior, EpisodePlan.previous(both, first.source))
        assertEquals(first, EpisodePlan.previous(both, rows[2].source))
    }

    @Test fun `release season fills missing season and rows are ordered`() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), setOf(2))
        assertEquals(listOf(1, 2, 3, 9), rows.map { it.file.id.value })
        assertEquals(ep(2, 1), rows[0].suggested)
        assertNull(rows[3].suggested)
    }

    @Test fun `unknown season is not suggested`() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), setOf(1, 2))
        assertTrue(rows.all { it.suggested == null })
        assertEquals(EpisodeTag(null, 1), rows.single { it.source == key(1) }.tag)
    }

    @Test fun `confirmed wins and is not re-confirmed`() {
        val rows = EpisodePlan.rows(series, hash, files, mapOf(key(9) to ep(0, 1)), setOf(2))
        assertEquals(ep(0, 1), rows.first().effective) // specials sort first
        assertEquals(listOf(1, 2, 3), rows.drop(1).map { it.suggested?.episode })
    }

    @Test fun `duplicate suggestions are marked for review`() {
        val dup = listOf(f(1, "1080p/S01E01.mkv"), f(2, "720p/S01E01.mkv"), f(3, "1080p/S01E02.mkv"))
        val rows = EpisodePlan.rows(series, hash, dup, emptyMap(), emptySet())
        assertFalse(rows.single { it.file.id.value == 3 }.conflicting)
        assertTrue(rows.filter { it.file.id.value != 3 }.all { it.conflicting })
    }

    @Test fun `metadata title supplies the season when a provider returns none`() {
        val rows = EpisodePlan.rows(series, hash, listOf(f(8, "08.mkv"), f(3, "03.mkv")),
            emptyMap(), emptySet(), listOf("Example Show [Сезон 2] WEB-DL"))
        assertEquals(listOf(ep(2, 3), ep(2, 8)), rows.map { it.suggested })
    }

    @Test fun `only regular catalog season fills partial numbering`() {
        val rows = EpisodePlan.rows(series, hash, files, emptyMap(), emptySet(), listOf("Example"), catalogSeason = 1)
        assertEquals(listOf(ep(1, 1), ep(1, 2), ep(1, 3), null), rows.map { it.suggested })
    }

    @Test fun `manual association can expose a duplicate and is preferred for next episode`() {
        val list = listOf(f(1, "S02E01.mkv"), f(2, "S02E02.mkv"), f(3, "Unknown.mkv"))
        val rows = EpisodePlan.rows(series, hash, list, mapOf(key(3) to ep(2, 2)), emptySet())
        assertTrue(rows.single { it.source == key(2) }.conflicting)
        assertEquals(key(3), EpisodePlan.next(rows, key(1))?.source)
    }

    @Test fun `three season QxR pack accounts for all 39 episodes and separates featurettes`() {
        val root = "Under the Dome (2013) S01-S03 (1080p BluRay x265 10bit EAC3 5.1 Celdra)"
        val pack = (1..3).flatMap { season ->
            val folder = "$root/Under the Dome (2013) S0$season"
            val first = if (season == 3) 3 else 1
            val singles = (first..13).map { n ->
                f(100 * season + n, "$folder/Under the Dome (2013) - S0${season}E${n.toString().padStart(2, '0')} - Episode (1080p BluRay x265 Celdra).mkv")
            }
            val bonuses = (1..listOf(36, 12, 7)[season - 1]).map { n -> f(1000 + 100 * season + n, "$folder/Featurettes/Bonus $n.mkv") }
            singles + bonuses + if (season == 3) listOf(f(301, "$folder/Under the Dome (2013) - S03E01-E02 - Double episode.mkv")) else emptyList()
        }
        // The provider incorrectly reported season 1 for the entire release.
        val unknown = listOf(f(501, "$root/Specials/2x13 & 3x01 Special.mkv"), f(502, "$root/UTD.Final.Cut.mkv"))
        val rows = EpisodePlan.rows(series, hash, pack + unknown, emptyMap(), setOf(1), listOf(root))
        val tabs = EpisodePlan.tabs(rows)
        assertEquals(listOf(1, 2, 3, EpisodePlan.BONUS, EpisodePlan.UNRECOGNIZED), tabs.keys.toList())
        assertEquals(listOf(13, 13, 12, 55, 2), tabs.values.map { it.size })
        assertEquals(CombinedEpisodes(3, 1..2), tabs.getValue(3).first().combined)
        assertEquals(listOf(ep(3, 1), ep(3, 2)), tabs.getValue(3).first().episodeRefs)
        val unrecognized = tabs.getValue(EpisodePlan.UNRECOGNIZED)
        assertEquals(R.string.files_multiple_seasons, unrecognized[0].reason)
        assertEquals(listOf(ep(2, 13), ep(3, 1)), unrecognized[0].suggestions)
        assertEquals(R.string.files_no_number, unrecognized[1].reason)
        assertEquals(key(301), EpisodePlan.next(rows, key(213))?.source)
        assertEquals(key(303), EpisodePlan.next(rows, key(301))?.source)
    }

    @Test fun `path binding moves files and a newly occupied episode displaces the old file`() {
        val old = f(1, "Show/S02E13.mkv")
        val first = f(2, "Show/Featurettes/Interview.mkv")
        val newest = f(3, "Show/Cut.mkv")
        fun tabs(manual: Map<String, ManualEpisodeFile>) =
            EpisodePlan.tabs(EpisodePlan.rows(series, hash, listOf(old, first, newest), emptyMap(), emptySet(), manual = manual))
        val binding = ManualEpisodeFile(listOf(ep(2, 13), ep(3, 1)), 1)
        val moved = tabs(mapOf(first.path to binding))
        assertEquals(listOf(first), moved.getValue(2).map { it.file })
        assertEquals(listOf(old, newest).toSet(), moved.getValue(EpisodePlan.UNRECOGNIZED).map { it.file }.toSet())
        assertFalse(EpisodePlan.BONUS in moved)
        val overwritten = tabs(mapOf(first.path to binding, newest.path to ManualEpisodeFile(listOf(ep(3, 1)), 2)))
        assertEquals(newest, overwritten.getValue(3).single().file)
        assertEquals(setOf(first), overwritten.getValue(EpisodePlan.UNRECOGNIZED).map { it.file }.toSet())
        assertEquals(first, tabs(emptyMap()).getValue(EpisodePlan.BONUS).single().file)
        assertEquals(old, tabs(emptyMap()).getValue(2).single().file)
    }

    @Test fun `resume opens latest episode season across releases unless an episode was requested`() {
        val rows = EpisodePlan.rows(series, hash, listOf(f(1, "S01E01.mkv"), f(2, "S02E03.mkv"), f(3, "S02E04.mkv")),
            emptyMap(), setOf(1, 2))
        val latest = ContinueEntry(series, ep(2, 3), key(42), "", 60_000, 2_400_000, 10, null)
        assertEquals(key(2), EpisodePlan.openingRow(rows, null, latest)?.source)
        assertEquals(key(1), EpisodePlan.openingRow(rows, ep(1, 1), latest)?.source)
        assertEquals(key(3), EpisodePlan.openingRow(rows, null, latest.copy(positionMs = latest.durationMs))?.source)
    }

    @Test fun `ambiguous pack season cannot promote partial tags to provider season one`() {
        val rows = EpisodePlan.rows(series, hash, listOf(f(1, "E03.mkv"), f(2, "Season 2/04.Title.mkv")),
            emptyMap(), setOf(1), listOf("Show Season 1 - 3"))
        assertEquals(listOf(2, EpisodePlan.UNRECOGNIZED), EpisodePlan.tabs(rows).keys.toList())
        assertEquals(ep(2, 4), rows.first().effective)
        assertNull(rows.last().effective)
    }

    @Test fun `next episode, season boundary and end`() {
        val list = listOf(f(1, "S01E09.mkv"), f(2, "S01E10.mkv"), f(3, "S02E01.mkv"))
        val rows = EpisodePlan.rows(series, hash, list, emptyMap(), emptySet())
        assertEquals(2, EpisodePlan.next(rows, key(1))?.file?.id?.value)
        assertEquals(3, EpisodePlan.next(rows, key(2))?.file?.id?.value)
        assertNull(EpisodePlan.next(rows, key(3)))
    }
}

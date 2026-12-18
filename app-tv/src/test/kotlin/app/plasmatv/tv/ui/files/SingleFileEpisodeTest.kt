package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import org.junit.Assert.*
import org.junit.Test

class SingleFileEpisodeTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 1413)
    private fun file(id: Int, path: String) = TorrentFile(TorrentFileId(id), path, 1_000_000_000)

    @Test fun `full tag of the only file wins over the started episode`() {
        val got = singleFileEpisode(series, listOf(file(1, "American.Horror.Story.S13E11.1080p.X265.mkv")), EpisodeRef(series, 1, 1))
        assertEquals(EpisodeRef(series, 13, 11), got)
    }

    @Test fun `file without a season falls back to the started episode`() {
        val started = EpisodeRef(series, 2, 4)
        assertEquals(started, singleFileEpisode(series, listOf(file(1, "Серия 4.mkv")), started))
        assertEquals(started, singleFileEpisode(series, listOf(file(1, "movie.mkv")), started))
    }

    @Test fun `several videos are confirmed in the file list`() {
        assertNull(singleFileEpisode(series, listOf(file(1, "S01E01.mkv"), file(2, "S01E02.mkv")), null))
        assertNull(singleFileEpisode(series, listOf(file(1, "show.mkv")), null))
    }
}

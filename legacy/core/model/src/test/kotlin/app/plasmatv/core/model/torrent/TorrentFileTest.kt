package app.plasmatv.core.model.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentFileTest {
    @Test
    fun `classifies by extension case-insensitively`() {
        val video = TorrentFile(TorrentFileId(6), "Sintel/Sintel.MP4", 1)
        assertTrue(video.isVideo)
        assertEquals("Sintel.MP4", video.name)
        assertTrue(TorrentFile(TorrentFileId(1), "Sintel/Sintel.ru.srt", 1).isSubtitle)
        assertFalse(TorrentFile(TorrentFileId(2), "BIG_BUCK_BUNNY.iso", 1).isVideo)
        assertFalse(TorrentFile(TorrentFileId(3), "README", 1).isVideo)
    }

    @Test
    fun `stream handle hides header values`() {
        val h = StreamHandle("http://ts.local/stream", 10, null, mapOf("Authorization" to "Basic c2VjcmV0"))
        assertFalse(h.toString().contains("c2VjcmV0"))
    }
}

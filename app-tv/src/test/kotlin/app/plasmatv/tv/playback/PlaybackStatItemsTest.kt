package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A59-P5(3): engine label in player top bar and torrent speed/seeders/peers visibility. */
class PlaybackStatItemsTest {
    @Test fun `engine label matches embedded vs external mode`() {
        assertEquals("Встроенный", playbackEngineLabel("embedded", TestStrings.ru))
        assertEquals("Built-in", playbackEngineLabel("embedded", TestStrings.en))
        assertEquals("TorrServer", playbackEngineLabel("external", TestStrings.ru))
        assertEquals("TorrServer", playbackEngineLabel("external", TestStrings.en))
    }

    @Test fun `stats include speed, seeders and peers when reported`() {
        val stats = TorrentStats(
            state = app.plasmatv.core.model.torrent.TorrentState.WORKING,
            totalPeers = 12,
            activePeers = 4,
            connectedSeeders = 0,
            downloadSpeedBytesPerSecond = 2_500_000.0,
            preloadedBytes = 0L,
        )
        val items = playbackStatItems(bufferAheadMs = 5_000L, stats = stats, text = app.plasmatv.tv.ui.TestStrings.ru).map { it.text }
        assertTrue("Expected speed in $items", items.any { "МБ/с" in it || "MB/s" in it })
        assertTrue("Expected seeders in $items", items.any { "сид" in it })
        assertTrue("Expected peers in $items", items.any { "пир" in it })
    }
}

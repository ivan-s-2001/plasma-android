package app.plasmatv.core.model.torrent

import org.junit.Assert.*
import org.junit.Test

class PlaybackMemoryTest {
    @Test fun physicalRamOverridesMissingLowRamFlag() {
        val gib = 1024L * 1024 * 1024
        assertTrue(constrainedPlaybackMemory(gib, false))
        assertTrue(constrainedPlaybackMemory(2 * gib, false))
        assertTrue(constrainedPlaybackMemory(4 * gib, true))
        assertTrue(constrainedPlaybackMemory(0, false))
        assertFalse(constrainedPlaybackMemory(3 * gib, false))
    }
}

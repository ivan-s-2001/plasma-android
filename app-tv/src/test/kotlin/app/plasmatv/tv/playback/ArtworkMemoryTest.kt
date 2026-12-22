package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class ArtworkMemoryTest {
    @Test fun weakTvUsesSmallerArtworkWithoutChangingVideo() {
        assertEquals(1280, artworkWidth(3840, true))
        assertEquals(1920, artworkWidth(3840, false))
        assertEquals(720, artworkWidth(720, true))
        assertEquals(16L * MIB, artworkMemoryBudgetBytes(192L * MIB, true))
        assertEquals(24L * MIB, artworkMemoryBudgetBytes(512L * MIB, true))
        assertEquals(64L * MIB, artworkMemoryBudgetBytes(512L * MIB, false))
    }
}

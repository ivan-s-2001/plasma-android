package app.plasmatv.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A59-P5(6): locale-aware speed label («×1,25» in Russian) and focus-safe padding in player panels. */
class PlaybackPanelFormatTest {
    @Test fun `speed label uses comma for Russian and dot for English`() {
        assertEquals("×0,75", formatPlaybackSpeed(0.75f, "ru-RU"))
        assertEquals("×1,25", formatPlaybackSpeed(1.25f, "ru-RU"))
        assertEquals("×1,5", formatPlaybackSpeed(1.5f, "ru-RU"))
        assertEquals("×2", formatPlaybackSpeed(2f, "ru-RU"))
        assertEquals("×1.25", formatPlaybackSpeed(1.25f, "en-US"))
    }

    @Test fun `tracks panel scroll columns pad top and bottom for focus frames`() {
        val code = listOf(
            "src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt",
            "app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt",
        ).map(::File).first(File::exists).readText()
        assertTrue(
            "TracksPanel scrollable columns should pad vertical = PlasmaSpace.x1",
            ".verticalScroll(rememberScrollState()).padding(vertical = PlasmaSpace.x1)" in code,
        )
    }
}

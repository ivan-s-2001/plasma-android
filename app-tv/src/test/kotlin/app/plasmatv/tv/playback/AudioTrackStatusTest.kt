package app.plasmatv.tv.playback

import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.*
import org.junit.Test

class AudioTrackStatusTest {
    private val unsupported = AudioTrackInfo("audio/ac3", null, 6, false, false)
    private val supported = AudioTrackInfo("audio/mp4a-latm", null, 2, true, true)

    @Test fun `unknown tracks do not claim audio is missing`() {
        assertNull(audioTrackStatus(false, emptyList(), TestStrings.ru))
    }
    @Test fun `video without an audio track is reported`() {
        assertTrue(audioTrackStatus(true, emptyList(), TestStrings.ru)!!.contains("не найдена аудиодорожка"))
    }
    @Test fun `unsupported audio is reported while video continues`() {
        val status = audioTrackStatus(true, listOf(unsupported), TestStrings.ru)!!
        assertTrue(status.contains("Звук недоступен"))
        assertTrue(status.contains("AC-3"))
    }
    @Test fun `supported selected alternative avoids unsupported audio warning`() {
        assertEquals("Аудио: AAC · 2 кан.", audioTrackStatus(true, listOf(unsupported, supported), TestStrings.ru))
    }
    @Test fun `unselected supported track is not called unsupported`() {
        val status = audioTrackStatus(true, listOf(supported.copy(selected = false)), TestStrings.ru)!!
        assertTrue(status.contains("не выбрана"))
        assertFalse(status.contains("не поддерживает"))
    }
}

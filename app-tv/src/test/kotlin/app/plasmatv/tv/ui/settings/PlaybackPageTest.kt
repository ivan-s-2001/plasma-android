package app.plasmatv.tv.ui.settings

import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.tv.R
import app.plasmatv.tv.data.SubtitleDefault
import app.plasmatv.tv.data.subtitleName
import app.plasmatv.tv.data.voiceLongName
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackPageTest {
    private val words = AutoPickWords(on = "Включён", off = "Выключен", anyQuality = "любое качество", anyVoice = "любая озвучка",
        quality = { if (it == VideoResolution.FULL_HD) "1080p" else it.name }, voice = { it.label })

    @Test fun `the row sums up the rules in the order they are applied`() {
        assertEquals("Включён · 1080p · Дубляж, ПМ", autoPickSummary(AutoPickPreferences(), words))
    }

    @Test fun `off says only that`() {
        assertEquals("Выключен", autoPickSummary(AutoPickPreferences(enabled = false), words))
    }

    @Test fun `any quality and any voice are named`() {
        assertEquals("Включён · любое качество · любая озвучка",
            autoPickSummary(AutoPickPreferences(qualities = emptySet(), voices = emptySet()), words))
    }

    @Test fun `a long list of voices is cut after three`() {
        val all = AutoPickPreferences(voices = VoiceKind.entries.toSet())
        assertEquals("Включён · 1080p · Дубляж, ПМ, ПД +4", autoPickSummary(all, words))
    }

    @Test fun `a missing subtitle choice shows the one the playback uses`() {
        assertEquals(SubtitleDefault.IF_AUDIO_DIFFERS, effectiveSubtitles(null))
        assertEquals(SubtitleDefault.OFF, effectiveSubtitles(SubtitleDefault.OFF))
    }

    @Test fun `every subtitle choice has its own text`() {
        assertEquals(listOf(R.string.profile_onb_subtitles_off, R.string.profile_onb_subtitles_audio, R.string.profile_onb_subtitles_always),
            SubtitleDefault.entries.map(::subtitleName))
    }

    @Test fun `every voice kind has a short and a long name`() {
        assertEquals(VoiceKind.entries.size, VoiceKind.entries.map(::voiceShortName).toSet().size)
        assertEquals(VoiceKind.entries.size, VoiceKind.entries.map(::voiceLongName).toSet().size)
    }

    @Test fun `opening the page owes nothing, Back closes it and returns the focus to the row`() {
        val opened = AutoPickNav().show()
        assertEquals(AutoPickNav(open = true, focusRow = false), opened)
        val closed = opened.back()
        assertEquals(false, closed.open)
        assertEquals(true, closed.focusRow)
        assertEquals(AutoPickNav(), closed.focused())
    }

    @Test fun `another section forgets the page and the focus owed`() {
        assertEquals(AutoPickNav(), AutoPickNav().show().otherSection())
        assertEquals(AutoPickNav(), AutoPickNav().show().back().otherSection())
    }

    @Test fun `the Back key on the open page closes it and owes the row its focus`() {
        assertEquals(AutoPickNav(open = false, focusRow = true), backFromAutoPick(AutoPickNav().show()))
    }
}

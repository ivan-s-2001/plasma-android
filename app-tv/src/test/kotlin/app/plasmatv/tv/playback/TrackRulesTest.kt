package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class TrackRulesTest {
    private fun a(g: Int, lang: String?, label: String? = null, selected: Boolean = false, supported: Boolean = true) =
        TrackOption(TrackKind.AUDIO, g, 0, lang, label, "audio/ac3", 6, selected, supported, false, false)
    private fun s(g: Int, lang: String?, label: String? = null, forced: Boolean = false, selected: Boolean = false) =
        TrackOption(TrackKind.TEXT, g, 0, lang, label, "application/x-subrip", 0, selected, true, forced, false)

    private val dubs = listOf(a(0, "ru", "Дубляж", selected = true), a(1, "ru", "LostFilm"), a(2, "en", "Original"))

    @Test fun `remembered dub is matched by label, not by index`() {
        val pref = TrackPreference("ru", "LostFilm", null, null, false)
        assertEquals(1, TrackRules.pickAudio(dubs, pref)?.group)
        // Another release orders tracks differently.
        assertEquals(0, TrackRules.pickAudio(listOf(a(0, "ru", "LostFilm"), a(1, "ru", "Дубляж")), pref)?.group)
    }

    @Test fun `missing label falls back to language`() {
        val pref = TrackPreference("en", "Commentary", null, null, false)
        assertEquals(2, TrackRules.pickAudio(dubs, pref)?.group)
    }

    @Test fun `no preference keeps player audio`() {
        assertNull(TrackRules.pickAudio(dubs, null))
        assertNull(TrackRules.pickAudio(dubs, TrackPreference(null, null, null, null, true)))
    }

    @Test fun `unsupported audio is never picked`() {
        assertNull(TrackRules.pickAudio(listOf(a(0, "en", supported = false)), TrackPreference("en", null, null, null, false)))
    }

    @Test fun `foreign audio turns on russian full subtitles`() {
        val subs = listOf(s(3, "ru", "forced", forced = true), s(4, "ru", "full"), s(5, "en"))
        assertEquals(TextChoice.Select(subs[1]), TrackRules.pickText(subs, null, a(2, "en", selected = true)))
    }

    @Test fun `russian audio keeps player default subtitles`() {
        assertEquals(TextChoice.Keep, TrackRules.pickText(listOf(s(4, "ru")), null, a(0, "ru")))
    }

    @Test fun `remembered off wins`() {
        assertEquals(TextChoice.Off, TrackRules.pickText(listOf(s(4, "ru")), TrackPreference(null, null, null, null, true), a(2, "en")))
    }

    @Test fun `remembered subtitle by label`() {
        val subs = listOf(s(4, "ru", "Полные"), s(5, "ru", "Надписи", forced = true))
        assertEquals(TextChoice.Select(subs[1]), TrackRules.pickText(subs, TrackPreference("ru", null, "ru", "Надписи", false), a(0, "ru")))
    }

    @Test fun `display names`() {
        assertEquals("Русский · LostFilm · AC-3 5.1", TrackRules.displayName(dubs[1]))
        assertEquals("Язык не указан · SRT", TrackRules.displayName(s(1, "und")))
        assertEquals("ru", TrackRules.lang("rus"))
        assertEquals("Русский · SRT, внешние", TrackRules.displayName(s(1, "ru", "Rus").copy(external = true)))
    }

    @Test fun `short names and details for the player`() {
        assertEquals("RU · LostFilm", TrackRules.shortName(dubs[1]))
        assertEquals("EN · Оригинал", TrackRules.shortName(dubs[2]))
        assertEquals("RU", TrackRules.shortName(a(0, "rus", "Russian")))
        assertEquals("Язык не указан", TrackRules.shortName(s(1, "und")))
        assertEquals("RU · Форсированные", TrackRules.shortName(s(1, "ru", forced = true)))
        assertEquals("AC-3 · 5.1", TrackRules.details(dubs[1]))
        assertEquals("AC-3 · 5.1 · 48 кГц", TrackRules.details(dubs[1].copy(sampleRate = 48_000)))
        assertEquals("AC-3 · 5.1 · 44,1 кГц", TrackRules.details(dubs[1].copy(sampleRate = 44_100)))
        assertEquals("AC-3 · 5.1 · не поддерживается этим устройством", TrackRules.details(a(3, "en", supported = false)))
        assertEquals("SRT · внешние", TrackRules.details(s(1, "ru").copy(external = true)))
    }

    @Test fun `preference from selection`() {
        val p = TrackRules.preferenceFrom(dubs[1], null, textOff = true)
        assertEquals(TrackPreference("ru", "LostFilm", null, null, true), p)
    }

    @Test fun `video label classes scope 4K by width and marks HDR`() {
        val pq = androidx.media3.common.C.COLOR_TRANSFER_ST2084
        assertEquals("2160p Dolby Vision", TrackRules.videoLabel(3832, 1600, "video/dolby-vision", pq))
        assertEquals("2160p HEVC HDR10", TrackRules.videoLabel(3840, 2160, "video/hevc", pq))
        assertEquals("1080p H.264", TrackRules.videoLabel(1920, 800, "video/avc", null))
        assertEquals("720p HEVC", TrackRules.videoLabel(1280, 536, "video/hevc", androidx.media3.common.C.COLOR_TRANSFER_SDR))
        assertNull(TrackRules.videoLabel(0, 0, null, null))
    }
}

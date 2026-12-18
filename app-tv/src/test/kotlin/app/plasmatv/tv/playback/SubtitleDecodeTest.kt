package app.plasmatv.tv.playback

import org.junit.Assert.*
import org.junit.Test

class SubtitleDecodeTest {
    private val text = "1\n00:00:01,000 --> 00:00:02,000\nПривет, мир\n"

    @Test fun `utf8 with and without bom`() {
        assertEquals(text, decodeSubtitle(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, decodeSubtitle(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)))
    }

    @Test fun `windows-1251 is detected`() {
        assertEquals(text, decodeSubtitle(text.toByteArray(charset("windows-1251"))))
    }

    @Test fun `utf16 with bom`() {
        assertEquals(text, decodeSubtitle(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)))
    }

    @Test fun `subtitle mime by extension`() {
        assertEquals("application/x-subrip", subtitleMime("SRT"))
        assertEquals("text/x-ssa", subtitleMime("ass"))
        assertEquals("text/vtt", subtitleMime("vtt"))
    }
}

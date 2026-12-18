package app.plasmatv.core.model.source

import java.security.MessageDigest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class TorrentMetainfoTest {
    private val info = "d6:lengthi1024e4:name8:test.mkv12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaae"

    @Test fun `info hash is sha1 of the raw info value`() {
        val torrent = "d8:announce22:http://tracker.test/an10:created by4:test4:info${info}e".toByteArray(Charsets.ISO_8859_1)
        val expected = MessageDigest.getInstance("SHA-1").digest(info.toByteArray(Charsets.ISO_8859_1)).joinToString("") { "%02x".format(it) }
        assertEquals(expected, TorrentMetainfo.parse(torrent)?.infoHash?.hex)
    }

    @Test fun `nested lists and integers before info are skipped`() {
        val torrent = "d13:announce-listll3:abcel3:defee7:comment0:4:info${info}e".toByteArray(Charsets.ISO_8859_1)
        assertEquals(TorrentMetainfo.parse("d4:info${info}e".toByteArray(Charsets.ISO_8859_1))?.infoHash, TorrentMetainfo.parse(torrent)?.infoHash)
    }

    @Test fun `garbage and html are rejected`() {
        assertNull(TorrentMetainfo.parse("<html>login</html>".toByteArray()))
        assertNull(TorrentMetainfo.parse("d4:infoi1ee".toByteArray()))
        assertNull(TorrentMetainfo.parse("d4:info".toByteArray()))
        assertNull(TorrentMetainfo.parse(ByteArray(0)))
    }
}

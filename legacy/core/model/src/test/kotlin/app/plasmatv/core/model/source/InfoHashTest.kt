package app.plasmatv.core.model.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InfoHashTest {
    private val hex = "635bff6c13ade0eff7e474f1bc96f7dc77cf941e"

    @Test
    fun `upper and lower hex normalize to the same hash`() {
        assertEquals(InfoHash.parse(hex), InfoHash.parse(hex.uppercase()))
        assertEquals(hex, InfoHash.parse(hex.uppercase())!!.hex)
    }

    @Test
    fun `base32 form converts to hex`() {
        // Base32 of the 20 bytes above.
        assertEquals(hex, InfoHash.parse("MNN763ATVXQO757EOTY3ZFXX3R347FA6")!!.hex)
        assertEquals(hex, InfoHash.parse("mnn763atvxqo757eoty3zfxx3r347fa6")!!.hex)
    }

    @Test
    fun `rejects malformed values`() {
        assertNull(InfoHash.parse(""))
        assertNull(InfoHash.parse(hex.dropLast(1)))
        assertNull(InfoHash.parse(hex.dropLast(1) + "g"))
    }

    @Test
    fun `extracts from magnet regardless of parameter order`() {
        assertEquals(hex, InfoHash.fromMagnet("magnet:?xt=urn:btih:${hex.uppercase()}&dn=x")!!.hex)
        assertEquals(hex, InfoHash.fromMagnet("magnet:?dn=x&tr=udp%3A%2F%2Fa&xt=urn:btih:$hex")!!.hex)
        assertEquals(hex, InfoHash.fromMagnet("MAGNET:?XT=URN:BTIH:$hex")!!.hex)
    }

    @Test
    fun `non magnet or missing btih gives null`() {
        assertNull(InfoHash.fromMagnet("https://example.invalid/?xt=urn:btih:$hex"))
        assertNull(InfoHash.fromMagnet("magnet:?dn=only-name"))
    }

    @Test
    fun `secret url is redacted in toString`() {
        val url = SecretUrl("https://jackett.example.invalid/dl/x?apikey=FIXTURE_API_KEY")
        assertEquals("SecretUrl(<redacted>)", url.toString())
        assertEquals("SecretUrl(<redacted>)", TorrentLocator.TorrentFile(url, null).url.toString())
    }
}

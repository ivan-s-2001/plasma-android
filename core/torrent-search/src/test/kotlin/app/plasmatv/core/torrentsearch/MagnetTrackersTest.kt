package app.plasmatv.core.torrentsearch

import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Test

class MagnetTrackersTest {
    private val base = "magnet:?xt=urn:btih:0000000000000000000000000000000000000001&dn=Fixture%20Name"

    private fun tracker(address: String) = "&tr=${URLEncoder.encode(address, "UTF-8")}"

    @Test fun `removes recognized query credentials and retains public parameters and public trackers`() {
        val public = tracker("udp://tracker.example:1234/announce")
        val announce = "https://tracker.example/ann"
        listOf("passkey", "uk", "authkey", "pk", "key", "api_key", "auth-token").forEach { key ->
            val original = base + tracker("$announce?$key=0000&magnet&label=a%20b") + public
            val expected = base + tracker("$announce?magnet&label=a%20b") + public
            assertEquals(expected, stripTrackerCredentials(original))
        }
    }

    @Test fun `removes hex path keys and leaves similar ordinary paths intact`() {
        val key = "0".repeat(32)
        val host = "https://tracker.example"
        val public = tracker("$host/${key.take(31)}/announce")
        assertEquals(base + tracker("$host/ann") + tracker("$host/announce.php") + public,
            stripTrackerCredentials(base + tracker("$host/ann/$key") + tracker("$host/$key/announce.php") + public))
    }

    @Test fun `preserves public and trackerless magnets verbatim`() {
        val ordinary = "$base&tr=https%3a%2f%2ftracker.example%2fann%3fmagnet"
        assertEquals(ordinary, stripTrackerCredentials(ordinary))
        assertEquals(base, stripTrackerCredentials(base))
    }

}

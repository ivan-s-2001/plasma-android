package app.plasmatv.tv.remote

import org.junit.Assert.*
import org.junit.Test

class RedactionTest {
    @Test fun credentialUrlsAndExceptionDetailsNeverReachTheWire() {
        val marker = "private-marker"
        assertNull(safeArtwork("https://user:$marker@host/image"))
        assertNull(safeArtwork("https://host/image?key=$marker"))
        assertNull(safeArtwork("file:///private/image"))
        assertFalse(remoteError(IllegalStateException("server https://host/?key=$marker")).toString().contains(marker))
    }
}

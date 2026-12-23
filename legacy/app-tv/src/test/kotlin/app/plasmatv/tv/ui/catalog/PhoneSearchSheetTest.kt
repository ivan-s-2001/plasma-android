package app.plasmatv.tv.ui.catalog

import app.plasmatv.tv.remote.RemoteServerStatus
import app.plasmatv.tv.ui.settings.PairingView
import app.plasmatv.tv.ui.settings.RemoteSectionView
import org.junit.Assert.*
import org.junit.Test

class PhoneSearchSheetTest {
    private val address = "http://192.168.1.50:8095"
    private fun view(status: RemoteServerStatus, address: String? = null, pairing: PairingView? = null) =
        RemoteSectionView(status, address, pairing, emptyList(), emptySet())

    @Test fun `qr opens the search of the web app with the token only in the fragment`() {
        val url = phoneSearchUrl(address, "Ab-_9")
        assertEquals("$address/search#pair=Ab-_9", url)
        val parsed = java.net.URI(url)
        assertEquals("/search", parsed.path)
        assertEquals("pair=Ab-_9", parsed.fragment)
        assertNull(parsed.query)
        assertEquals(url, phoneSearchUrl("$address/", "Ab-_9"))
    }

    @Test fun `closed pairing leaves the bare search address`() {
        assertEquals("$address/search", phoneSearchUrl(address, null))
    }

    @Test fun `switched off remote offers to turn it on whatever the controller says`() {
        for (status in RemoteServerStatus.entries - RemoteServerStatus.StorageError) {
            assertEquals(PhoneSheetState.Off, phoneSheetState(false, view(status, address)))
        }
    }

    @Test fun `storage error is shown with the switch off too`() {
        for (on in listOf(true, false)) {
            assertEquals(PhoneSheetState.StorageError, phoneSheetState(on, view(RemoteServerStatus.StorageError)))
        }
    }

    @Test fun `only a listening server with an address gives a QR`() {
        assertEquals(PhoneSheetState.NoNetwork, phoneSheetState(true, view(RemoteServerStatus.NoNetwork)))
        assertEquals(PhoneSheetState.BindError, phoneSheetState(true, view(RemoteServerStatus.BindError)))
        // The stored switch is already on, the controller has not caught up yet.
        assertEquals(PhoneSheetState.Starting, phoneSheetState(true, view(RemoteServerStatus.Disabled)))
        assertEquals(PhoneSheetState.Starting, phoneSheetState(true, view(RemoteServerStatus.Starting)))
        assertEquals(PhoneSheetState.Starting, phoneSheetState(true, view(RemoteServerStatus.Listening)))
        val pairing = PairingView("token", "472913")
        assertEquals(PhoneSheetState.Ready(address, pairing),
            phoneSheetState(true, view(RemoteServerStatus.Listening, address, pairing)))
        assertEquals(PhoneSheetState.Ready(address, null),
            phoneSheetState(true, view(RemoteServerStatus.Listening, address)))
    }

    @Test fun `focus leaves a button only when the buttons change`() {
        val closed = PhoneSheetState.Ready(address, null)
        val open = PhoneSheetState.Ready(address, PairingView("token", "472913"))
        // Another address under the same «Обновить код» keeps the focus on it.
        assertTrue(closed.sameButtons(PhoneSheetState.Ready("http://10.0.0.2:8095", null)))
        assertTrue(PhoneSheetState.BindError.sameButtons(PhoneSheetState.BindError))
        assertFalse(closed.sameButtons(open))
        assertFalse(closed.sameButtons(PhoneSheetState.NoNetwork))
        assertFalse(PhoneSheetState.BindError.sameButtons(PhoneSheetState.StorageError))
    }

    @Test fun `no string form of the sheet state holds the code or token`() {
        val printed = PhoneSheetState.Ready(address, PairingView("secret-token", "472913")).toString()
        assertFalse(printed.contains("secret-token"))
        assertFalse(printed.contains("472913"))
    }
}

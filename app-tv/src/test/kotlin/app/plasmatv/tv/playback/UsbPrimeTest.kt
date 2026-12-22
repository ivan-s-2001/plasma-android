package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.StreamHandle
import org.junit.Assert.*
import org.junit.Test

class UsbPrimeTest {
    private fun handle(size: Long = 1L shl 30, usb: Int = 10, uri: String = "http://127.0.0.1:12345/stream/abc") =
        StreamHandle(uri, size, null, embedded = true, usbCacheGiB = usb)

    @Test fun `USB settings are opt-in and device scoped`() {
        val key = app.plasmatv.tv.data.SettingKeys.ENGINE_USB_CACHE
        assertEquals(app.plasmatv.tv.data.SettingScope.DEVICE, key.scope)
        assertFalse(key.remoteWritable)
        assertEquals(0, app.plasmatv.tv.data.EngineSettings.read { "" }.options(1, true).usbCacheGiB)
        assertEquals(10, app.plasmatv.tv.data.EngineSettings.read { if (it == key) "10" else "" }.options(1, true).usbCacheGiB)
    }

    @Test fun `only USB new starts prime bounded data`() {
        assertEquals(512L * 1024 * 1024, usbPrimeBytes(handle(), 0, false))
        assertEquals(100L, usbPrimeBytes(handle(100), 0, false))
        assertEquals(0L, usbPrimeBytes(handle(), 1, false))
        assertEquals(0L, usbPrimeBytes(handle(), 0, true))
        assertEquals(0L, usbPrimeBytes(handle(usb = 0), 0, false))
        assertEquals(0L, usbPrimeBytes(handle(uri = "http://example.test/stream/abc"), 0, false))
        assertEquals(0L, usbPrimeBytes(handle(uri = "https://127.0.0.1/stream/abc"), 0, false))
    }
}

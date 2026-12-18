package app.plasmatv.tv.data

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class TorrServerDiscoveryTest {
    @Test fun `urls from announcements`() {
        assertEquals("http://192.168.1.5:8090/", TorrServerDiscovery.serverUrl(InetAddress.getByName("192.168.1.5"), 8090, "/"))
        assertEquals("http://192.168.1.5:8090/ts/", TorrServerDiscovery.serverUrl(InetAddress.getByName("192.168.1.5"), 8090, "/ts"))
        assertEquals("http://[fe80:0:0:0:0:0:0:1]:8090/", TorrServerDiscovery.serverUrl(InetAddress.getByName("fe80::1"), 8090, null))
        // Odd TXT path is dropped rather than injected into the URL.
        assertEquals("http://10.0.0.2:8090/", TorrServerDiscovery.serverUrl(InetAddress.getByName("10.0.0.2"), 8090, "/x?a=1#y"))
        assertNull(TorrServerDiscovery.serverUrl(InetAddress.getByName("127.0.0.1"), 8090, "/"))
        assertNull(TorrServerDiscovery.serverUrl(InetAddress.getByName("10.0.0.2"), 0, "/"))
    }
}

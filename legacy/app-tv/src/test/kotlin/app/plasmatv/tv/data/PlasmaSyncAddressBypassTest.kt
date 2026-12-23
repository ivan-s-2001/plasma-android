package app.plasmatv.tv.data

import app.plasmatv.providers.sync.plasmasync.PlasmaSyncClient
import java.net.InetAddress
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

/** REV-SEC-PS-HTTP: the two ways an address enters the app (mDNS and manual/phone entry). */
class PlasmaSyncAddressBypassTest {
    @Test fun announcedTxtPathCannotRedirectToAnotherHost() {
        val host = InetAddress.getByName("192.168.1.5")
        val hostile = listOf("@8.8.8.8/", "//8.8.8.8/", "\\\\8.8.8.8", ":80@8.8.8.8", "http://8.8.8.8/",
            "%2F%2F8.8.8.8", "?u=http://8.8.8.8", "#@8.8.8.8", "../../..", "８。８", "a\n/b", " 8.8.8.8 ")
        for (path in hostile) {
            val url = requireNotNull(PlasmaSyncDiscovery.serverUrl(host, 8090, path)).toHttpUrl()
            assertEquals(path, "192.168.1.5", url.host)
            assertEquals(path, 8090, url.port)
            assertEquals(path, "http", url.scheme)
            assertEquals(path, "", url.username)
            assertNull(path, url.query)
            assertNull(path, url.fragment)
            assertEquals(path, "192.168.1.5", PlasmaSyncClient.httpConnectionUrl(url).host)
        }
    }

    @Test fun announcedPublicAddressesAreDropped() {
        for (ip in listOf("8.8.8.8", "::ffff:8.8.8.8", "2002:808:808::1", "64:ff9b::808:808", "2001:db8::1", "0.0.0.0",
            "100.63.255.255", "100.128.0.0"))
            assertNull(ip, PlasmaSyncDiscovery.serverUrl(InetAddress.getByName(ip), 8090, null))
    }

    @Test fun typedPublicHttpLiteralsAreRejected() {
        for (address in listOf("http://134744072", "http://0x08080808", "http://010.010.010.010", "http://8.8.2056",
            "http://8.8.8.8.", "HTTP://8.8.8.8", "http://[::ffff:808:808]", "http://[64:ff9b::808:808]",
            "http://[2002:808:808::1]", "http://10.0.0.1@8.8.8.8", "http://100.63.255.255", "http://100.128.0.0",
            "http://8.8.8.8\\@10.0.0.1", "http://８.８.８.８"))
            assertNull(address, cleanPlasmaSyncAddress(address))
    }

    @Test fun typedAndAnnouncedSharedSpaceAddressesAreAccepted() {
        for (ip in listOf("100.64.0.1", "100.127.255.254")) {
            val url = "http://$ip:8090/"
            assertEquals(url, cleanPlasmaSyncAddress(url))
            assertEquals(url, PlasmaSyncDiscovery.serverUrl(InetAddress.getByName(ip), 8090, null))
        }
    }
}

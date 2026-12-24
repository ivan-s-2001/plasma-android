package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * REV-SEC-PS-HTTP: attempts to bypass the plain-HTTP gate. Every `Socket.connect` is recorded and
 * redirected to a loopback server, so "blocked" means no socket was opened at all.
 */
class PlasmaSyncHttpBypassTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val public = InetAddress.getByName("8.8.8.8")
    private val connects = Collections.synchronizedList(mutableListOf<InetSocketAddress>())
    private val lookups = Collections.synchronizedList(mutableListOf<String>())

    private val sockets = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                val target = endpoint as InetSocketAddress
                connects += target
                super.connect(InetSocketAddress(loopback, serverPort), timeout)
            }
        }
        override fun createSocket(host: String, port: Int): Socket = error("unexpected")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("unexpected")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("unexpected")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("unexpected")
    }
    private var serverPort = 0

    /** DNS answers every name with a public address: any socket for a name is a bypass. */
    private fun publicDns() = OkHttpClient.Builder().socketFactory(sockets)
        .dns { lookups += it; listOf(public) }.build()

    private fun withServer(block: suspend (MockWebServer) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start(loopback, 0)
            serverPort = server.port
            block(server)
        }
    }

    private suspend fun outcome(http: OkHttpClient, address: String): String = try {
        PlasmaSyncClient(http, address).request("info", authenticated = false)
        "SENT"
    } catch (e: SyncFailure) {
        e.reason.name
    }

    @Test fun publicDestinationsInAnySpellingNeverOpenASocket() = withServer { server ->
        val vectors = listOf(
            // IPv4: decimal, hex, octal, short, mixed, trailing dot
            "http://134744072/", "http://0x08080808/", "http://0X8.0x8.0X8.0x8/", "http://010.010.010.010/",
            "http://01002004010/", "http://8.526344/", "http://8.8.2056/", "http://0x8.8.8.8./", "http://134744072./",
            "http://8.8.8.8./",
            // Addresses just outside the shared address space
            "http://100.63.255.255/", "http://100.128.0.0/",
            // IPv4 hidden behind percent-encoding, fullwidth digits and ideographic dots
            "http://%38.8.8.8/", "http://８.８.８.８/", "http://8。8。8。8/", "http://0x８.8.8.8/",
            // IPv6: mapped (dotted and hex), compatible, translated, 6to4, NAT64, Teredo, zones
            "http://[::ffff:8.8.8.8]/", "http://[::ffff:0808:0808]/", "http://[0:0:0:0:0:FFFF:808:808]/",
            "http://[::8.8.8.8]/", "http://[::ffff:0:808:808]/", "http://[2002:808:808::1]/", "http://[2002:a00:1::1]/",
            "http://[64:ff9b::808:808]/", "http://[64:ff9b::8.8.8.8]/", "http://[64:ff9b:1::808:808]/",
            "http://[2001::1]/", "http://[2001:db8::1%25eth0]/", "http://[ff02::1]/",
            // userinfo, backslash, fragment and query smuggling
            "http://10.0.0.1@8.8.8.8/", "http://10.0.0.1:80@8.8.8.8/", "http://8.8.8.8\\@10.0.0.1/",
            "http://@8.8.8.8/", "http://8.8.8.8#@10.0.0.1/", "http://8.8.8.8?@10.0.0.1",
            // port and scheme case
            "http://8.8.8.8:443/", "http://8.8.8.8:1/", "HTTP://8.8.8.8/", "HtTp://134744072:8090/", " http://8.8.8.8/ ",
            // names, IDN and punycode, with the DNS answer public
            "http://sync.example/", "http://sync.example./", "http://xn--e1afmkfd.xn--p1ai/", "http://пример.рф/",
            "http://localhost.example/", "http://10.0.0.1.nip.example/", "http://0x8.example/",
        )
        val report = StringBuilder()
        val http = publicDns()
        for (address in vectors) {
            connects.clear(); lookups.clear()
            server.reply("{}")
            val result = outcome(http, address)
            report.appendLine("$address -> $result lookups=$lookups connects=$connects")
            assertTrue("$address opened a socket: $connects\n$report", connects.isEmpty())
            assertNotEquals("$address\n$report", "SENT", result)
        }
        assertEquals(0, server.requestCount)
        println(report)
    }

    @Test fun malformedNumericHostsAreRejectedBeforeRouting() = withServer { server ->
        val http = publicDns()
        for (host in listOf("08.8.8.8", "8.8.8.8..", "8.8.8.8.8", "4294967296")) {
            server.reply("{}")
            assertEquals(host, "INVALID_DATA", outcome(http, "http://$host/"))
            assertTrue(host, lookups.isEmpty())
            assertTrue(host, connects.isEmpty())
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun randomHostSpellingsNeverReachAPublicAddress() = withServer {
        val random = Random(20261207)
        val pieces = listOf("0", "1", "7", "8", "9", "10", "127", "192", "168", "255", "256", "0x", "0X", "a", "f",
            ".", ".", ".", ".", ":", ":", "[", "]", "%", "%25", "-", "_", "８", "。", "::ffff:", "@", "/")
        val numbers = listOf("0", "1", "8", "10", "010", "0x7f", "0x8", "127", "0177", "100", "168", "192",
            "255", "256", "2130706433", "134744072", "0x08080808", "８")
        var opened = 0
        repeat(60_000) {
            // Half of the inputs are arbitrary garbage, half look like inet_aton spellings.
            val host = if (random.nextBoolean())
                buildString { repeat(1 + random.nextInt(8)) { append(pieces.random(random)) } }
            else List(1 + random.nextInt(4)) { numbers.random(random) }.joinToString(".") +
                listOf("", "", ".", "..").random(random)
            val url = try { PlasmaSyncClient.httpConnectionUrl(PlasmaSyncClient.cleanAddress("http://$host/")) }
                catch (_: SyncFailure) { return@repeat }
            // Only hosts that pass the literal gate can reach OkHttp. A literal must allow HTTP by an
            // independent check; anything else must go through Dns.lookup (OkHttp 5.5.1 skips it for
            // digit-and-dot hosts and hosts with a colon).
            if (':' in url.host || url.host.all { c -> c.isDigit() || c == '.' }) {
                val address = InetAddress.getByName(url.host)
                assertTrue("$host -> ${url.host}", independentlyAllowsHttp(address))
                opened++
            }
        }
        assertTrue("fuzz exercised no allowed literal", opened > 100)
    }

    private fun independentlyAllowsHttp(a: InetAddress): Boolean {
        val b = a.address.map { it.toInt() and 0xff }
        return if (b.size == 4) b[0] == 127 || b[0] == 10 || (b[0] == 172 && b[1] in 16..31) ||
            (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] and 0xc0 == 0x40)
        else a.isLoopbackAddress || b[0] and 0xfe == 0xfc || (b[0] == 0xfe && b[1] and 0xc0 == 0x80)
    }

    @Test fun redirectsToPublicTargetsAreNeverFollowed() = withServer { server ->
        val targets = listOf("http://8.8.8.8/v1/login", "https://8.8.8.8/v1/login", "http://sync.example/v1/login")
        val http = publicDns().newBuilder().followRedirects(true).followSslRedirects(true).build()
        var requests = 0
        for (code in listOf(300, 301, 302, 303, 307, 308)) for (location in targets) {
            connects.clear(); lookups.clear()
            server.enqueue(MockResponse.Builder().code(code).addHeader("Location", location).body("{}").build())
            val client = PlasmaSyncClient(http, "http://192.168.0.2:8090/")
            expectFailure(SyncError.INVALID_DATA) {
                client.request("login", "POST", """{"password":"${UUID.randomUUID()}"}""".toByteArray(), authenticated = false)
            }
            requests++
            assertEquals("$code $location", requests, server.requestCount)
            assertEquals("$code $location", listOf("192.168.0.2"), connects.map { it.address.hostAddress })
            assertTrue(lookups.isEmpty())
        }
    }

    @Test fun inheritedProxyIsNeverUsed() = withServer { server ->
        server.reply("{}")
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(public, 3128))
        val http = OkHttpClient.Builder().socketFactory(sockets).proxy(proxy).build()
        assertEquals("SENT", outcome(http, "http://192.168.0.2:8090/"))
        assertEquals(listOf("192.168.0.2:8090"), connects.map { "${it.address.hostAddress}:${it.port}" })
    }

    /** Control for the test above: the same client without the provider does go through the proxy. */
    @Test fun inheritedProxyProbeIsSensitive() = withServer { server ->
        server.reply("{}")
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(public, 3128))
        val http = OkHttpClient.Builder().socketFactory(sockets).proxy(proxy).build()
        http.newCall(okhttp3.Request.Builder().url("http://192.168.0.2:8090/").build()).execute().close()
        assertEquals(listOf("8.8.8.8:3128"), connects.map { "${it.address.hostAddress}:${it.port}" })
    }

    /** The connection goes to the very answer that was checked: one lookup, no second resolution. */
    @Test fun rebindingCannotSwapTheAddressBetweenCheckAndConnect() = withServer { server ->
        server.reply("{}")
        val calls = AtomicInteger()
        val private = InetAddress.getByName("192.168.0.2")
        val http = OkHttpClient.Builder().socketFactory(sockets)
            .dns { if (calls.getAndIncrement() == 0) listOf(private) else listOf(public) }.build()
        assertEquals("SENT", outcome(http, "http://sync.example:8090/"))
        assertEquals(1, calls.get())
        assertEquals(listOf("192.168.0.2"), connects.map { it.address.hostAddress })
    }

    @Test fun httpAllowsDnsAnswersInsideSharedAddressSpace() = withServer { server ->
        for (ip in listOf("100.64.0.1", "100.127.255.254", "100.63.255.255", "100.128.0.0")) {
            val target = InetAddress.getByName(ip)
            val http = OkHttpClient.Builder().socketFactory(sockets).dns { listOf(target) }.build()
            connects.clear()
            server.reply("{}")
            val allowed = ip == "100.64.0.1" || ip == "100.127.255.254"
            assertEquals(ip, if (allowed) "SENT" else "HTTPS_REQUIRED", outcome(http, "http://sync.example/"))
            assertEquals(ip, if (allowed) listOf(target) else emptyList(), connects.map { it.address })
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun rangeBoundaries() {
        fun accepted(ip: String) = PlasmaSyncClient.privateAddress(InetAddress.getByName(ip))
        for (ip in listOf("10.0.0.0", "10.255.255.255", "172.16.0.0", "172.31.255.255", "192.168.0.0",
            "192.168.255.255", "169.254.0.0", "169.254.255.255", "127.255.255.255", "100.64.0.0", "100.127.255.255",
            "fc00::", "fdff::1", "fe80::", "febf::1"))
            assertTrue(ip, accepted(ip))
        for (ip in listOf("9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.255.255", "192.169.0.0",
            "169.253.255.255", "169.255.0.0", "100.63.255.255", "100.128.0.0", "0.0.0.0",
            "224.0.0.1", "255.255.255.255", "fbff::1", "fe00::1", "fec0::1", "ff02::1", "::"))
            assertFalse(ip, accepted(ip))
    }

    @Test fun acceptedPlainHttpDestinations() = withServer { server ->
        val http = OkHttpClient.Builder().socketFactory(sockets).dns { error("literal") }.build()
        val expected = mapOf(
            "http://2130706433/" to "127.0.0.1", "http://0x7f.1/" to "127.0.0.1", "http://127.1/" to "127.0.0.1",
            "http://[::ffff:10.0.0.1]/" to "10.0.0.1", "HTTP://192.168.0.2./" to "192.168.0.2",
            "http://100.64.0.1/" to "100.64.0.1", "http://100.127.255.254/" to "100.127.255.254",
            "http://1681915905/" to "100.64.0.1", "http://0x64400001/" to "100.64.0.1",
            "http://0144.0100.0.1/" to "100.64.0.1", "http://100.4194305/" to "100.64.0.1",
            "http://100.64.1/" to "100.64.0.1", "http://100.64.0.1./" to "100.64.0.1",
            "http://[::ffff:100.64.0.1]/" to "100.64.0.1", "http://[::ffff:6440:1]/" to "100.64.0.1",
            // Leading zeros are read as octal: the typed .010 becomes .8
            "http://192.168.1.010/" to "192.168.1.8",
        )
        for ((address, target) in expected) {
            connects.clear()
            server.reply("{}")
            assertEquals(address, "SENT", outcome(http, address))
            assertEquals(address, listOf(InetAddress.getByName(target)), connects.map { it.address })
        }
    }
}

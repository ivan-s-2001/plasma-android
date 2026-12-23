package app.plasmatv.tv.data

import androidx.datastore.preferences.core.*
import app.plasmatv.engine.torrserver.*
import app.plasmatv.providers.torrentsearch.jackett.JackettSearchAdapters
import app.plasmatv.core.model.source.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.ServerSocket
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class OriginSecretsTest {
    private val key = stringPreferencesKey("fixture.secret")
    @Test fun `canonical origin includes scheme host port but excludes path`() {
        val p = mutablePreferencesOf()
        OriginSecrets.write(p, key, "fictional-value", "https://EXAMPLE.org/old")
        assertEquals("fictional-value", OriginSecrets.read(p, key, "https://example.org:443/new", { it }))
        for (url in listOf("http://example.org/", "https://other.example/", "https://example.org:444/")) {
            assertEquals("", OriginSecrets.read(p, key, url, { error("Must not decrypt for a different origin") }))
            assertTrue(OriginSecrets.needsReentry(p, key, url))
        }
    }

    @Test fun `invalidation is persistent even after returning to old origin and legacy values fail closed`() {
        val p = mutablePreferencesOf(key to "legacy-ciphertext")
        assertEquals("", OriginSecrets.read(p, key, "https://example.org/", { error("Unbound") }))
        OriginSecrets.write(p, key, "fictional-value", "https://example.org/")
        OriginSecrets.invalidate(p, key, "https://other.example/")
        assertEquals("", OriginSecrets.read(p, key, "https://example.org/", { error("Invalidated") }))
        OriginSecrets.write(p, key, "replacement", "https://other.example/")
        assertEquals("replacement", OriginSecrets.read(p, key, "https://other.example/", { it }))
    }

    /** Real HTTP requests; the local receiver returns 401 so no extra metadata calls are needed. */
    @Test fun `new host receives neither old TorrServer authorization nor old Jackett key`() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { socket ->
            socket.soTimeout = 5000
            val destination = "http://127.0.0.1:${socket.localPort}/"
            val p = mutablePreferencesOf()
            OriginSecrets.write(p, key, "fictional-secret", "http://old.example:8090/")
            val secret = OriginSecrets.read(p, key, destination, { it })
            val receiver = async(Dispatchers.IO) {
                (1..2).map {
                    socket.accept().use { peer ->
                        val reader = peer.getInputStream().bufferedReader()
                        val lines = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                        peer.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        lines.joinToString("\n")
                    }
                }
            }
            val client = OkHttpClient()
            val user = "fixture-user".takeUnless { OriginSecrets.needsReentry(p, key, destination) }
            try { TorrServerEngine(TorrServerConfig(destination.toHttpUrl(), user, secret.ifEmpty { null }), client, Dispatchers.IO).probe() }
            catch (_: app.plasmatv.core.model.torrent.TorrentEngineException) { }
            val server = ownServer(SearchServerId.own(), destination, SearchServerType.JACKETT)
            val endpoint = app.plasmatv.core.torrentsearch.SearchServerAdapters(listOf(JackettSearchAdapters(client, Dispatchers.IO)))
            endpoint.open(server, secret).probe()
            val requests = receiver.await()
            assertFalse(requests[0].contains("Authorization:", ignoreCase = true))
            assertFalse(requests[1].contains("apikey=", ignoreCase = true))
            requests.forEach { assertFalse(it.contains("fictional-secret")) }
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}

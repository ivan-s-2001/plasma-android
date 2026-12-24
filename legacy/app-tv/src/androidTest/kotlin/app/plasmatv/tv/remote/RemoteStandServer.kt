package app.plasmatv.tv.remote

import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Loopback stand for the real app: the TMDB proxy, a Jackett search server and TorrServer MatriX,
 * limited to the requests a launch needs. Every release holds the same file 1: a generated WAV, or
 * [video] when a probe needs a picture on the surface.
 */
class RemoteStandServer(val movie: Long, val hashes: List<String>, private val video: ByteArray? = null) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"
    private val torrents: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val added = ConcurrentHashMap<String, Int>()
    val dropped = ConcurrentHashMap<String, Int>()
    val streamed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val media = video ?: wav(seconds = 180)

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    override fun close() = socket.close()

    private fun serve(client: Socket) {
        val input = client.getInputStream()
        val request = input.line().split(' ')
        val headers = generateSequence { input.line().takeIf(String::isNotEmpty) }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var read = 0
        while (read < body.size) read += input.read(body, read, body.size - read).also { check(it > 0) }
        val path = request[1].substringBefore('?')
        val query = request[1].substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        when {
            path == "/echo" -> client.reply(200, "text/plain", "MatriX.152".toByteArray())
            path == "/torrents" -> torrents(client, body.decodeToString())
            path.startsWith("/stream/") -> stream(client, query.getValue("link"), headers["range"])
            path == "/3/movie/$movie" -> client.json("""{"id":$movie,"title":"Проба замены","release_date":"2025-01-01","runtime":3}""")
            path.endsWith("/api/v2.0/indexers/all/results") -> client.json(hashes.mapIndexed { index, hash ->
                """{"Title":"Проба замены ${index + 1} (2025) 1080p","MagnetUri":"magnet:?xt=urn:btih:$hash","Size":${media.size},"Seeders":${10 - index},"Category":[2000]}"""
            }.joinToString(",", """{"Results":[""", "]}"))
            else -> client.reply(404, "application/json", "{}".toByteArray())
        }
    }

    private fun torrents(client: Socket, body: String) {
        fun field(name: String) = Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        fun torrent(hash: String) = """{"hash":"$hash","name":"Probe","stat":3,"file_stats":[""" +
            """{"id":1,"path":"Probe/probe.mkv","length":${media.size}},{"id":2,"path":"Probe/readme.txt","length":10}]}"""
        when (field("action")) {
            "list" -> client.json(torrents.joinToString(",", "[", "]", transform = ::torrent))
            "add" -> {
                val hash = field("link").orEmpty().substringAfter("btih:").take(40).lowercase()
                torrents += hash
                added.merge(hash, 1, Int::plus)
                client.json("{}")
            }
            "get" -> field("hash")?.takeIf { it in torrents }?.let { client.json(torrent(it)) }
                ?: client.reply(404, "application/json", "{}".toByteArray())
            "drop" -> {
                val hash = field("hash").orEmpty()
                torrents -= hash
                dropped.merge(hash, 1, Int::plus)
                client.json("{}")
            }
            else -> client.reply(400, "application/json", "{}".toByteArray())
        }
    }

    /** A dropped torrent stops streaming, so a wrong drop breaks the playback under test. */
    private fun stream(client: Socket, hash: String, range: String?) {
        if (hash !in torrents) return client.reply(404, "text/plain", ByteArray(0))
        streamed += hash
        val from = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
        val to = range?.substringAfter('-')?.toIntOrNull()?.coerceAtMost(media.size - 1) ?: (media.size - 1)
        client.reply(if (range == null) 200 else 206, if (video == null) "audio/wav" else "video/x-matroska", media, from, to - from + 1,
            if (range == null) "" else "Content-Range: bytes $from-$to/${media.size}\r\n")
    }

    private fun Socket.json(text: String) = reply(200, "application/json", text.toByteArray())

    private fun Socket.reply(code: Int, type: String, body: ByteArray, offset: Int = 0, length: Int = body.size, extra: String = "") {
        val head = "HTTP/1.1 $code Stand\r\nContent-Type: $type\r\nContent-Length: $length\r\nAccept-Ranges: bytes\r\n" +
            "${extra}Connection: close\r\n\r\n"
        getOutputStream().apply { write(head.toByteArray()); write(body, offset, length); flush() }
    }

    private fun InputStream.line(): String {
        val line = StringBuilder()
        while (true) {
            val next = read()
            check(next >= 0)
            if (next == '\n'.code) return line.toString().trimEnd('\r')
            line.append(next.toChar())
        }
    }

    private fun wav(seconds: Int): ByteArray {
        val rate = 8_000
        val pcm = rate * 2 * seconds
        return ByteBuffer.allocate(44 + pcm).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(pcm).array()
    }
}

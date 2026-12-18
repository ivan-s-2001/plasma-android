package app.plasmatv.core.model.source

import java.security.MessageDigest

/** Raw `.torrent` metainfo with its v1 info-hash (SHA-1 of the bencoded `info` value). */
class TorrentMetainfo private constructor(val bytes: ByteArray, val infoHash: InfoHash) {
    override fun toString(): String = "TorrentMetainfo(infoHash=$infoHash, ${bytes.size} bytes)"

    companion object {
        const val MAX_BYTES = 10 * 1024 * 1024

        /** Null when [bytes] is not a bencoded dictionary with an `info` dictionary. */
        fun parse(bytes: ByteArray): TorrentMetainfo? {
            if (bytes.isEmpty() || bytes.size > MAX_BYTES || bytes[0] != 'd'.code.toByte()) return null
            val range = runCatching { Bencode(bytes).infoRange() }.getOrNull() ?: return null
            val sha1 = MessageDigest.getInstance("SHA-1").apply { update(bytes, range.first, range.last - range.first + 1) }.digest()
            val hash = InfoHash.parse(sha1.joinToString("") { "%02x".format(it) }) ?: return null
            return TorrentMetainfo(bytes, hash)
        }
    }
}

/** Result of downloading a `.torrent` link: some trackers/Jackett redirect to a magnet instead. */
sealed interface FetchedTorrent {
    data class Redirect(val magnet: TorrentLocator.Magnet) : FetchedTorrent
    class Metainfo(val metainfo: TorrentMetainfo) : FetchedTorrent
}

/** Downloads a credentialed `.torrent` URL. Failures are [TorrentSearchException]s. */
fun interface TorrentFileFetcher {
    suspend fun fetch(url: SecretUrl): FetchedTorrent
}

/** Minimal bencode walker: only locates the byte range of the top-level `info` value. */
private class Bencode(private val b: ByteArray) {
    private var i = 0

    fun infoRange(): IntRange? {
        expect('d')
        while (peek() != 'e') {
            val key = string()
            val start = i
            skipValue(0)
            if (key == "info" && b[start] == 'd'.code.toByte()) return start until i
        }
        return null
    }

    private fun peek(): Char = b[i].toInt().toChar()
    private fun expect(c: Char) { require(peek() == c); i++ }

    private fun string(): String {
        val start = i
        while (peek() != ':') { require(peek().isDigit()); i++ }
        val len = String(b, start, i - start, Charsets.US_ASCII).toInt()
        i++
        require(len >= 0 && i + len <= b.size)
        return String(b, i, len, Charsets.ISO_8859_1).also { i += len }
    }

    private fun skipValue(depth: Int) {
        require(depth < 64)
        when (peek()) {
            'i' -> { i++; while (peek() != 'e') i++; i++ }
            'l' -> { i++; while (peek() != 'e') skipValue(depth + 1); i++ }
            'd' -> { i++; while (peek() != 'e') { string(); skipValue(depth + 1) }; i++ }
            else -> string()
        }
    }
}

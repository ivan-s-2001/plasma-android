package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.FetchedTorrent
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.TorrentFileFetcher
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TorrentMetainfo
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.network.execute
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads a `.torrent` link from a search provider (Jackett proxies tracker downloads and may
 * answer with a redirect to a `magnet:` URI, which OkHttp cannot follow). Redirects are followed
 * manually (max 5, http/https only). The URL carries credentials: it never reaches messages/logs.
 */
class HttpTorrentFileFetcher(
    client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
) : TorrentFileFetcher {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    override suspend fun fetch(url: SecretUrl): FetchedTorrent {
        var current = url.value.toHttpUrlOrNull() ?: throw invalid("not an http(s) URL")
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder().url(current).get().build()
            val step: Any = try {
                client.execute(request, ioDispatcher) { response ->
                    when (response.code) {
                        in 300..399 -> response.header("Location") ?: throw invalid("redirect without location")
                        in 200..299 -> readLimited(response.body.byteStream())
                        401, 403 -> throw TorrentSearchException(TorrentSearchError.Unauthorized(response.code))
                        429 -> throw TorrentSearchException(TorrentSearchError.RateLimited(response.header("Retry-After")?.toLongOrNull()))
                        else -> throw TorrentSearchException(TorrentSearchError.HttpError(response.code))
                    }
                }
            } catch (e: IOException) {
                throw TorrentSearchException(if (e is InterruptedIOException) TorrentSearchError.Timeout else TorrentSearchError.Unreachable, e)
            }
            when (step) {
                is ByteArray -> return FetchedTorrent.Metainfo(TorrentMetainfo.parse(step) ?: throw invalid("not a .torrent file"))
                is String -> {
                    if (step.startsWith("magnet:", ignoreCase = true)) {
                        val hash = InfoHash.fromMagnet(step) ?: throw invalid("magnet without btih")
                        return FetchedTorrent.Redirect(TorrentLocator.Magnet(step, hash))
                    }
                    current = current.resolve(step)?.takeIf { it.isHttps || it.scheme == "http" } ?: throw invalid("bad redirect")
                }
            }
        }
        throw invalid("too many redirects")
    }

    private fun readLimited(input: java.io.InputStream): ByteArray = input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > TorrentMetainfo.MAX_BYTES) throw invalid("too large")
        }
        out.toByteArray()
    }

    private fun invalid(reason: String) = TorrentSearchException(TorrentSearchError.InvalidResponse(reason))

    private companion object { const val MAX_REDIRECTS = 5 }
}

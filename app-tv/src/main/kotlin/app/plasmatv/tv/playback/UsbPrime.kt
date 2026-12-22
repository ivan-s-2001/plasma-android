package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.network.execute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

private const val PRIME_BYTES = 512L * 1024 * 1024
private const val PRIME_TIMEOUT_MS = 45_000L

/** Only an explicitly active USB cache, new video from the beginning and the native loopback. */
internal fun usbPrimeBytes(handle: StreamHandle, positionMs: Long, staged: Boolean): Long {
    if (!handle.embedded || handle.usbCacheGiB <= 0 || positionMs != 0L || staged) return 0
    val url = handle.uri.toHttpUrlOrNull() ?: return 0
    if (url.scheme != "http" || url.host != "127.0.0.1" || !url.encodedPath.startsWith("/stream/")) return 0
    return handle.sizeBytes.coerceIn(0, PRIME_BYTES)
}

private val usbPrimeClient by lazy {
    OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(PRIME_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
}

/** Read through the native disk cache without allocating the media file in the Java heap.
 * Best effort; a timeout or temporary failure never prevents normal playback.
 */
internal suspend fun primeUsbVideo(handle: StreamHandle, bytes: Long) {
    if (bytes <= 0) return
    try {
        withTimeoutOrNull(PRIME_TIMEOUT_MS) {
            val request = Request.Builder().url(handle.uri).header("Range", "bytes=0-${bytes - 1}").build()
            usbPrimeClient.execute(request, Dispatchers.IO) { response ->
                if (response.code != 206) return@execute
                val input = response.body.byteStream()
                val chunk = ByteArray(64 * 1024)
                var remaining = bytes
                while (remaining > 0) {
                    val count = input.read(chunk, 0, minOf(remaining, chunk.size.toLong()).toInt())
                    if (count <= 0) break
                    remaining -= count
                }
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (_: IOException) { /* Play normally after a failed optional prefill. */ }
}

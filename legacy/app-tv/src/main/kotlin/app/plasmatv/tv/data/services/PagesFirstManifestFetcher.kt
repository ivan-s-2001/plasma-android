package app.plasmatv.tv.data.services

import app.plasmatv.core.network.execute
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches the fresh manifest pair from GitHub Pages first, then jsDelivr, each within [FETCH_TIMEOUT_MS].
 * Returns the first pair accepted by the repository after signature and freshness checks.
 */
class PagesFirstManifestFetcher(
    client: OkHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pagesBase: String = PAGES_BASE,
    private val jsDelivrBase: String = JSDELIVR_BASE,
    private val manifestFile: String = MANIFEST_FILE,
) : RemoteManifestFetcher {
    companion object {
        const val PAGES_BASE = "https://plasma-media.github.io/services/"
        const val JSDELIVR_BASE = "https://cdn.jsdelivr.net/gh/plasma-media/services@main/"
        const val MANIFEST_FILE = "services.json"
        /** A manifest is a few kilobytes; 1 MiB is a generous ceiling against a hostile or wrong response. */
        const val MAX_BYTES = 1L * 1024 * 1024
        const val FETCH_TIMEOUT_MS = 10_000L
    }

    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    override suspend fun fetch(accept: (ByteArray, ByteArray) -> Boolean): Pair<ByteArray, ByteArray>? {
        for (base in listOf(pagesBase, jsDelivrBase)) {
            val pair = withTimeoutOrNull(FETCH_TIMEOUT_MS) { tryBase(base) }
            if (pair != null && accept(pair.first, pair.second)) return pair
        }
        return null
    }

    private suspend fun tryBase(base: String): Pair<ByteArray, ByteArray>? {
        val manifest = fetchBytes(base + manifestFile) ?: return null
        // The signature file is base64 text (possibly with a trailing newline); verify sees exact bytes.
        val signature = fetchBytes(base + manifestFile + ".sig")?.let { raw ->
            runCatching { java.util.Base64.getDecoder().decode(raw.decodeToString().trim()) }.getOrNull()
        } ?: return null
        return manifest to signature
    }

    private suspend fun fetchBytes(url: String): ByteArray? {
        val https = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        return try {
            val request = Request.Builder().url(https).header("Accept", "application/octet-stream").build()
            client.execute(request, io) { response ->
                if (!response.isSuccessful) return@execute null
                val body = response.body
                if (body.contentLength() > MAX_BYTES) return@execute null
                val source = body.source()
                if (source.request(MAX_BYTES + 1)) null else source.buffer.readByteArray()
            }
        } catch (_: IOException) {
            null
        }
    }
}

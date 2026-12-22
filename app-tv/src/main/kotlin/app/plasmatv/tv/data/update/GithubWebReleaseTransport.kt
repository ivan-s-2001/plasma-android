package app.plasmatv.tv.data.update

import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Independent path that does not consume GitHub REST API requests. */
internal class GithubWebReleaseTransport(client: OkHttpClient) {
    private val client = client.newBuilder().callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    suspend fun latest(): GithubRelease? = try {
        withTimeoutOrNull(24_000L) {
            val tag = latestTag() ?: return@withTimeoutOrNull null
            val base = "https://github.com/$PROJECT_REPOSITORY/releases/download/$tag/"
            val checksumBody = githubAsset(base + "SHA256SUMS", head = false) { response ->
                response.readUtf8Limited(16 * 1024L)
            } ?: return@withTimeoutOrNull null
            val hashes = cinemaChecksums(checksumBody) ?: return@withTimeoutOrNull null
            // Fetch size metadata only; do not download APKs for an update check.
            val assets = coroutineScope {
                hashes.map { (name, hash) ->
                    async {
                        val url = base + name
                        val size = try { githubAsset(url, head = true) { response ->
                            response.header("Content-Length")?.toLongOrNull()?.takeIf { it in 1..MAX_APK_BYTES }
                        } } catch (e: CancellationException) { throw e } catch (_: IOException) { null }
                        size?.let { UpdateAsset(name, it, url, sha256 = hash) }
                    }
                }.awaitAll().filterNotNull()
            }
            // Universal must exist; otherwise a partial metadata result is not a successful check.
            if (assets.none { it.name == "Plasma-Cinema-universal.apk" }) return@withTimeoutOrNull null
            GithubRelease(tag, name = "Plasma Cinema $tag", assets = assets)
        }
    } catch (e: CancellationException) { throw e } catch (_: IOException) { null }

    private suspend fun latestTag(): String? {
        val url = "https://github.com/$PROJECT_REPOSITORY/releases/latest"
        return client.execute(Request.Builder().url(url).head().build(), Dispatchers.IO) { response ->
            if (!response.isRedirect) return@execute null
            val target = response.header("Location")?.let { response.request.url.resolve(it) } ?: return@execute null
            if (!target.isHttps || target.host != "github.com" || target.port != 443 ||
                target.username.isNotEmpty() || target.password.isNotEmpty() ||
                target.query != null || target.fragment != null) return@execute null
            val prefix = "/$PROJECT_REPOSITORY/releases/tag/"
            val tag = target.encodedPath.takeIf { it.startsWith(prefix) }?.removePrefix(prefix) ?: return@execute null
            val version = Version.parse(tag) ?: return@execute null
            tag.takeIf { it == "v$version" }
        }
    }

    private data class Hop<T>(val redirect: HttpUrl? = null, val value: T? = null)

    private suspend fun <T> githubAsset(start: String, head: Boolean, read: (Response) -> T?): T? {
        if (!safeAssetUrl(start)) return null
        var url = start.toHttpUrlOrNull() ?: return null
        repeat(4) {
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
                if (head) this.head()
            }.build()
            val hop = client.execute(request, Dispatchers.IO) { response ->
                if (response.isRedirect) {
                    Hop<T>(redirect = response.header("Location")?.let { response.request.url.resolve(it) })
                } else Hop(value = if (response.isSuccessful) read(response) else null)
            }
            val redirect = hop.redirect ?: return hop.value
            if (!safeReleaseAssetRedirect(redirect)) return null
            url = redirect
        }
        return null
    }

    private companion object {
        const val MAX_APK_BYTES = 1024L * 1024 * 1024
    }
}

internal fun safeReleaseAssetRedirect(url: HttpUrl): Boolean =
    url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        (safeAssetUrl(url.toString()) || url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))

/** No untrusted filenames or arbitrary download URLs; only the project's three APK outputs. */
internal fun cinemaChecksums(body: String): Map<String, String>? {
    val hashes = linkedMapOf<String, String>()
    val line = Regex("([0-9a-f]{64})[ \\t]+\\*?(Plasma-Cinema-(?:arm64-v8a|armeabi-v7a|universal)\\.apk)")
    for (raw in body.lineSequence()) {
        if (raw.isBlank()) continue
        val match = line.matchEntire(raw.trim()) ?: return null
        val (hash, name) = match.destructured
        if (hashes.put(name, hash) != null) return null
    }
    return hashes.takeIf { "Plasma-Cinema-universal.apk" in it }
}

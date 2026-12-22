package app.plasmatv.tv.data.update

import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val PROJECT_REPOSITORY = "ivan-s-2001/plasma-android"

data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version) = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    override fun toString() = "$major.$minor.$patch"
    companion object {
        fun parse(value: String): Version? {
            val parts = Regex("v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)").matchEntire(value)?.groupValues ?: return null
            return Version(parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: return null, parts[3].toIntOrNull() ?: return null)
        }
    }
}

@Serializable
data class UpdateAsset(
    val name: String,
    val size: Long,
    @SerialName("browser_download_url") val url: String,
    val abi: String? = null,
    val sha256: String? = null,
)

@Serializable
private data class GithubAsset(
    val name: String, val size: Long, @SerialName("browser_download_url") val url: String,
    val digest: String? = null,
)

@Serializable
private data class GithubReleaseResponse(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GithubAsset> = emptyList(),
) {
    fun toRelease() = GithubRelease(tag, name, body, publishedAt, assets.map { asset ->
        val hash = asset.digest?.let {
            require(it.matches(Regex("sha256:[0-9a-f]{64}")))
            it.substringAfter(':')
        }
        UpdateAsset(asset.name, asset.size, asset.url, sha256 = hash)
    })
}

@Serializable
data class GithubRelease(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<UpdateAsset> = emptyList(),
)

data class AppUpdate(val version: Version, val release: GithubRelease, val asset: UpdateAsset?)

fun selectAsset(assets: List<UpdateAsset>, abi: String): UpdateAsset? {
    val apks = assets.filter { it.name.endsWith(".apk", true) && it.size > 0 && safeAssetUrl(it.url) }
    fun UpdateAsset.matches(abi: String) = this.abi?.let { it == abi } ?: name.contains(abi)
    return apks.firstOrNull { abi.isNotEmpty() && it.matches(abi) } ?: apks.firstOrNull { it.matches("universal") }
}

internal fun safeAssetUrl(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.host == "github.com" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null && url.encodedPath.startsWith("/$PROJECT_REPOSITORY/releases/download/")
}

/**
 * Release descriptions are GitHub Markdown, the TV shows plain text: headings lose `#`, list markers become bullets,
 * links keep their text, emphasis, code marks and HTML comments go away.
 */
fun plainNotes(body: String): String = withoutInlineMarkdown(body.replace("\r\n", "\n"))
    .replace(Regex("(?m)^[ \\t]*#{1,6}[ \\t]+"), "")
    .replace(Regex("(?m)^([ \\t]*)[-*][ \\t]+"), "$1• ")
    .replace(Regex("\n{3,}"), "\n\n").trim()

private fun withoutInlineMarkdown(text: String): String = text
    .replace(Regex("<!--[\\s\\S]*?-->"), "")
    .replace(Regex("!\\[[^\\]\n]*]\\([^)\n]*\\)"), "")
    .replace(Regex("\\[([^\\]\n]+)]\\([^)\n]*\\)"), "$1")
    .replace(Regex("\\*\\*([^*\n]+)\\*\\*"), "$1")
    .replace(Regex("`([^`\n]+)`"), "$1")

fun changeBullets(body: String): List<String> = withoutInlineMarkdown(body).lineSequence().map(String::trim)
    .filter { it.startsWith("- ") || it.startsWith("* ") }.map { it.drop(2).trim() }.filter(String::isNotEmpty).take(3).toList()

fun interface ReleaseTransport { suspend fun latest(): String? }

class GithubReleaseTransport(client: OkHttpClient) : ReleaseTransport {
    private val api = client.newBuilder().callTimeout(8, TimeUnit.SECONDS).followSslRedirects(false).build()
    private val web = GithubWebReleaseTransport(client)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun latest(): String? {
        // Unauthenticated API requests can be rate-limited (or api.github.com unreachable
        // while github.com still works). Never treat that condition as “up to date”.
        val live = try {
            api.execute(Request.Builder()
                .url("https://api.github.com/repos/$PROJECT_REPOSITORY/releases/latest")
                .header("Accept", "application/vnd.github+json").build(), Dispatchers.IO) {
                if (it.isSuccessful) it.readUtf8Limited(1024 * 1024) else null
            }
        } catch (e: CancellationException) { throw e } catch (_: IOException) { null }
        if (live != null) {
            val usable = runCatching { json.decodeFromString<GithubReleaseResponse>(live).toRelease() }
                .getOrNull()?.let { Version.parse(it.tag) != null && it.assets.any { asset ->
                    asset.name.endsWith(".apk", true) && asset.size > 0 && safeAssetUrl(asset.url)
                } } == true
            if (usable) return live
        }
        // The website fallback independently validates the release tag, exact artifact names,
        // checksum and Content-Length. Download/install still enforce SHA and APK signing identity.
        val fallback = web.latest() ?: return null
        return json.encodeToString(GithubReleaseResponse.serializer(), GithubReleaseResponse(
            tag = fallback.tag, name = fallback.name, body = fallback.body, publishedAt = fallback.publishedAt,
            assets = fallback.assets.map { GithubAsset(it.name, it.size, it.url, "sha256:${it.sha256}") },
        ))
    }
}

/** A check that understood a current release; [update] is null when nothing newer exists. */
data class UpdateCheck(val update: AppUpdate?)

/** Null when [current] or the release tag is not a version. */
fun evaluateRelease(release: GithubRelease, current: String, abi: String): UpdateCheck? {
    val version = Version.parse(release.tag) ?: return null
    val installed = Version.parse(current) ?: return null
    return UpdateCheck(if (version > installed) AppUpdate(version, release, selectAsset(release.assets, abi)) else null)
}

/** Silent failures (null) are retryable on next startup; cancellation always propagates. */
class UpdateChecker internal constructor(private val transport: ReleaseTransport, private val feed: UpdateFeed?) {
    constructor(transport: ReleaseTransport) : this(transport, null)

    private val json = Json { ignoreUnknownKeys = true }
    suspend fun check(current: String, abi: String): UpdateCheck? = withContext(Dispatchers.IO) {
        try {
            val release = feed?.latest()
                ?: json.decodeFromString<GithubReleaseResponse>(transport.latest() ?: return@withContext null).toRelease()
            evaluateRelease(release, current, abi)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
}

class UpdateDownloadException(
    val noSpace: Boolean = false,
    val checksumMismatch: Boolean = false,
) : IOException("APK download failed")

/** Transport owns and closes its response; cancellation interrupts a blocked read. */
fun interface ApkTransport { suspend fun copy(asset: UpdateAsset, file: File, progress: (Long) -> Unit) }

class HttpApkTransport(client: OkHttpClient) : ApkTransport {
    /** The APK never leaves HTTPS: GitHub redirects to its asset host, an http target is not followed. */
    internal val client = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).followSslRedirects(false).build()
    override suspend fun copy(asset: UpdateAsset, file: File, progress: (Long) -> Unit) {
        if (!safeAssetUrl(asset.url)) throw UpdateDownloadException()
        val context = currentCoroutineContext()
        client.execute(Request.Builder().url(asset.url).build(), Dispatchers.IO) { response ->
            if (!response.isSuccessful) throw UpdateDownloadException()
            response.body.byteStream().use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                var reportedAt = System.nanoTime()
                while (true) {
                    context.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > asset.size) throw UpdateDownloadException()
                    output.write(buffer, 0, count)
                    val now = System.nanoTime()
                    if (now - reportedAt >= 100_000_000 || total == asset.size) { progress(total); reportedAt = now }
                }
            } }
        }
    }
}

/** One caller owns the download. On any error/cancellation its partial APK is removed. */
class ApkDownloader(
    private val directory: File,
    private val transport: ApkTransport,
    private val usableSpace: () -> Long = { directory.usableSpace },
) {
    fun clearStale() { directory.listFiles()?.forEach { it.delete() } }
    suspend fun download(asset: UpdateAsset, progress: (Long) -> Unit): File = withContext(Dispatchers.IO) {
        if (!directory.exists() && !directory.mkdirs()) throw UpdateDownloadException()
        val file = File(directory, "update.apk")
        var complete = false
        try {
            file.delete()
            if (asset.size <= 0) throw UpdateDownloadException()
            if (usableSpace() < asset.size) throw UpdateDownloadException(noSpace = true)
            transport.copy(asset, file, progress)
            ensureActive()
            if (file.length() != asset.size) throw UpdateDownloadException()
            if (asset.sha256 != null) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                ensureActive()
                if (!digest.digest().joinToString("") { "%02x".format(it) }.equals(asset.sha256, ignoreCase = true)) {
                    throw UpdateDownloadException(checksumMismatch = true)
                }
            }
            complete = true
            file
        } catch (e: IOException) {
            // The partial file already occupies its part: only the rest has to fit.
            if (usableSpace() < asset.size - file.length()) throw UpdateDownloadException(noSpace = true)
            throw e
        } finally { if (!complete) file.delete() }
    }
}

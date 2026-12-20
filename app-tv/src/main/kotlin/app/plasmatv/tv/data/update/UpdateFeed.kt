package app.plasmatv.tv.data.update

import app.plasmatv.tv.data.services.ManifestCache
import app.plasmatv.tv.data.services.RemoteManifestFetcher
import app.plasmatv.tv.data.services.ServiceManifestParser
import app.plasmatv.tv.data.services.SignedManifestRemote
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val UPDATE_MANIFEST_FILE = "update.json"

@Serializable
private data class UpdateManifest(
    val version: String,
    val tag: String,
    val date: String,
    val notes: String,
    val issued: String,
    val apks: List<UpdateApk>,
)

@Serializable
private data class UpdateApk(val name: String, val abi: String, val size: Long, val sha256: String, val url: String)

private data class VerifiedUpdate(val issued: Instant, val release: GithubRelease)

internal class UpdateFeed(
    remote: RemoteManifestFetcher,
    cache: ManifestCache,
    private val publicKey: ByteArray = ServiceManifestParser.embeddedPublicKey,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256 = Regex("[0-9a-f]{64}")
    private val lock = Mutex()
    private val signed = SignedManifestRemote(remote, cache, ::parseVerified, VerifiedUpdate::issued)
    private var lastAccepted: VerifiedUpdate? = null

    // The stored copy supplies the anti-rollback baseline. An unreachable feed falls through to the live API.
    suspend fun latest(): GithubRelease? = lock.withLock {
        val baseline = lastAccepted ?: signed.cached()
        signed.refresh(baseline, System.currentTimeMillis())?.also { lastAccepted = it }?.release
    }

    private fun parseVerified(bytes: ByteArray, signature: ByteArray): VerifiedUpdate? {
        if (!ServiceManifestParser.verify(bytes, signature, publicKey)) return null
        return runCatching {
            val manifest = json.decodeFromString<UpdateManifest>(bytes.decodeToString())
            val version = Version.parse(manifest.version) ?: return null
            if (version.toString() != manifest.version || manifest.tag != "v$version") return null
            Instant.parse(manifest.date)
            val issued = Instant.parse(manifest.issued)
            issued.toEpochMilli() // Reject instants outside the cache representation.
            if (manifest.apks.isEmpty()) return null
            val assets = manifest.apks.map { apk ->
                if (apk.size <= 0 || !sha256.matches(apk.sha256) || !safeAssetUrl(apk.url) ||
                    !apk.name.endsWith(".apk", ignoreCase = true) || apk.abi.isBlank()
                ) return null
                UpdateAsset(apk.name, apk.size, apk.url, apk.abi, apk.sha256)
            }
            VerifiedUpdate(issued, GithubRelease(manifest.tag, body = manifest.notes, publishedAt = manifest.date, assets = assets))
        }.getOrNull()
    }
}

package app.plasmatv.tv.data.services

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the resolved manifest came from, in the owner's order (2026-12-19): fresh remote, cached, bundled. */
enum class ManifestSource { REMOTE, CACHE, BUNDLED }

/** A verified manifest together with the source it was resolved from. */
data class ServiceManifestSnapshot(val manifest: ServiceManifest, val source: ManifestSource)

/** The last verified accepted copy, kept on the device for offline launches and remote outages. */
data class CachedManifest(val bytes: ByteArray, val signature: ByteArray, val issuedMs: Long, val fetchedAtMs: Long)

/** Persistent store of the last good manifest copy; the device keeps at most one. */
interface ManifestCache {
    suspend fun read(): CachedManifest?
    suspend fun lastAttemptMs(): Long? = read()?.fetchedAtMs
    suspend fun recordAttempt(atMs: Long)
    suspend fun write(cached: CachedManifest)
}

/** Fetches the fresh remote pair (manifest bytes, signature bytes), or null when unavailable. */
fun interface RemoteManifestFetcher {
    suspend fun fetch(accept: (ByteArray, ByteArray) -> Boolean): Pair<ByteArray, ByteArray>?
}

/**
 * Resolves the service manifest in the owner's order: fresh remote (GitHub Pages, then jsDelivr),
 * then the last good cached copy, then the bundled copy. Every copy is Ed25519-verified with the
 * embedded key; a copy older than the one already held is rejected (anti-rollback by `issued`).
 * Remote fetches are throttled to at most once per [REFRESH_INTERVAL_MS] and never run on the caller's
 * main thread. The result is exposed as [snapshot].
 */
class ServiceManifestRepository(
    private val bundled: () -> Pair<ByteArray, ByteArray>?,
    remote: RemoteManifestFetcher,
    private val cache: ManifestCache,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val publicKey: ByteArray = ServiceManifestParser.embeddedPublicKey,
) {
    companion object {
        /** At most one remote fetch per 24 h, across process restarts (the cache records the fetch time). */
        const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000
    }

    private val _snapshot = MutableStateFlow<ServiceManifestSnapshot?>(null)
    val snapshot: StateFlow<ServiceManifestSnapshot?> = _snapshot.asStateFlow()

    private val signedRemote = SignedManifestRemote(remote, cache, ::parse, ServiceManifest::issued)

    private val localLoaded = CompletableDeferred<Unit>()
    private val resolution = Mutex()

    /** Lets settings wait for the initial verification without waiting for either network source. */
    suspend fun awaitLocal() = localLoaded.await()

    private var lastAttemptInProcess: Long? = null

    /** Publishes verified local data before refreshing it. Cancellation propagates to the caller. */
    suspend fun resolve(): ServiceManifestSnapshot? = withContext(io) {
        resolution.withLock {
            val bundledManifest = bundled()?.let { (bytes, sig) -> parse(bytes, sig) }
            val cachedManifest = signedRemote.cached()
            val local = listOfNotNull(
                _snapshot.value,
                cachedManifest?.let { ServiceManifestSnapshot(it, ManifestSource.CACHE) },
                bundledManifest?.let { ServiceManifestSnapshot(it, ManifestSource.BUNDLED) },
            ).maxByOrNull { it.manifest.issued }
            _snapshot.value = local
            localLoaded.complete(Unit)

            val now = nowMs()
            val lastAttempt = lastAttemptInProcess ?: recover { cache.lastAttemptMs() }
            if (lastAttempt != null && now < lastAttempt) {
                // Rebase a future timestamp after a clock correction so refresh can resume.
                recordAttempt(now)
                return@withLock local
            }
            if (lastAttempt != null && now - lastAttempt < REFRESH_INTERVAL_MS) return@withLock local

            recordAttempt(now)
            val fresh = signedRemote.refresh(local?.manifest, now) ?: return@withLock local
            ServiceManifestSnapshot(fresh, ManifestSource.REMOTE).also { _snapshot.value = it }
        }
    }

    private fun parse(bytes: ByteArray, signature: ByteArray) =
        ServiceManifestParser.parseVerified(bytes, signature, publicKey)

    private suspend fun recordAttempt(now: Long) {
        lastAttemptInProcess = now
        recover { cache.recordAttempt(now) }
    }
}

/** Shared verification, anti-rollback and persistence for signed Pages manifests. The caller serializes refreshes. */
internal class SignedManifestRemote<T>(
    private val remote: RemoteManifestFetcher,
    private val cache: ManifestCache,
    private val parseVerified: (ByteArray, ByteArray) -> T?,
    private val issued: (T) -> Instant,
) {
    suspend fun cached(): T? = recover { cache.read()?.let { parseVerified(it.bytes, it.signature) } }

    suspend fun refresh(baseline: T?, now: Long): T? {
        var verified: T? = null
        val pair = recover {
            remote.fetch { bytes, sig ->
                verified = parseVerified(bytes, sig)?.takeIf { baseline == null || issued(it) >= issued(baseline) }
                verified != null
            }
        } ?: return null
        val fresh = verified ?: return null
        recover { cache.write(CachedManifest(pair.first, pair.second, issued(fresh).toEpochMilli(), now)) }
        return fresh
    }
}

private suspend fun <T> recover(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

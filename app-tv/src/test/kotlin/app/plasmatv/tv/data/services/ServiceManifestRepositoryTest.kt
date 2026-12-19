package app.plasmatv.tv.data.services

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ServiceManifestRepositoryTest {
    @Test fun `the bundled pair from the build output verifies with the embedded key`() {
        val assets = java.io.File("build/generated/services/assets")
        val json = java.io.File(assets, "services.json")
        val sig = java.io.File(assets, "services.json.sig")
        if (!json.isFile || !sig.isFile) return // bundleServices did not run in this build
        // The app reads the bundled pair the same way: base64 text trimmed, then decoded.
        val signature = java.util.Base64.getDecoder().decode(sig.readBytes().decodeToString().trim())
        val bytes = json.readBytes()
        assertTrue("signature must verify with the embedded key: json=${bytes.size} sig=${signature.size} key=${ServiceManifestParser.embeddedPublicKey.size} cwd=${java.io.File("").absoluteFile}",
            ServiceManifestParser.verify(bytes, signature))
        val manifest = ServiceManifestParser.parseVerified(json.readBytes(), signature)
        assertNotNull("bundled pair must verify with the embedded key", manifest)
        assertTrue(manifest!!.tmdbApi.isNotEmpty())
        assertTrue(manifest.jacred.isNotEmpty())
    }

    private class FakeCache(var cached: CachedManifest? = null) : ManifestCache {
        var writes = 0
        var attempt: Long? = cached?.fetchedAtMs
        override suspend fun lastAttemptMs() = attempt
        override suspend fun recordAttempt(atMs: Long) { attempt = atMs }
        override suspend fun read(): CachedManifest? = cached
        override suspend fun write(cached: CachedManifest) { writes++; this.cached = cached }
    }

    private fun repo(
        bundled: Pair<ByteArray, ByteArray>?,
        remote: Pair<ByteArray, ByteArray>?,
        cache: FakeCache = FakeCache(),
        nowMs: Long = 0L,
        publicKey: ByteArray,
    ): ServiceManifestRepository = ServiceManifestRepository(
        bundled = { bundled },
        remote = { accept -> remote?.takeIf { accept(it.first, it.second) } },
        cache = cache,
        nowMs = { nowMs },
        publicKey = publicKey,
    )

    @Test fun `a fresh remote copy newer than the bundled one is preferred`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-01T00:00:00Z", pair)
        val remote = TestManifests.signed("2026-12-19T00:00:00Z", pair, apiHost = "fresh.example")
        val cache = FakeCache()
        val snap = repo(bundled, remote, cache, nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.REMOTE, snap?.source)
        assertEquals(1, cache.writes)
    }

    @Test fun `a recent cached copy skips the remote and is used when newer than bundled`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-01T00:00:00Z", pair)
        val cachePair = TestManifests.signed("2026-12-10T00:00:00Z", pair)
        val cache = FakeCache(CachedManifest(cachePair.first, cachePair.second, issuedMs = 0, fetchedAtMs = 0))
        // fetchedAtMs == nowMs => within 24h => remote skipped
        val snap = repo(bundled, TestManifests.signed("2026-12-19T00:00:00Z", pair), cache, nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.CACHE, snap?.source)
    }

    @Test fun `no remote and no cache falls back to the bundled copy`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-01T00:00:00Z", pair)
        val snap = repo(bundled, null, FakeCache(), nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.BUNDLED, snap?.source)
    }

    @Test fun `a remote older than the bundled copy is rejected as rollback`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-19T00:00:00Z", pair)
        val olderRemote = TestManifests.signed("2026-11-01T00:00:00Z", pair, apiHost = "old.example")
        val snap = repo(bundled, olderRemote, FakeCache(), nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.BUNDLED, snap?.source)
    }

    @Test fun `a cached copy older than the bundled copy is rejected as rollback`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-19T00:00:00Z", pair)
        val olderCache = TestManifests.signed("2026-11-01T00:00:00Z", pair)
        val cache = FakeCache(CachedManifest(olderCache.first, olderCache.second, 0, 0))
        val snap = repo(bundled, null, cache, nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.BUNDLED, snap?.source)
    }

    @Test fun `a bad remote signature is rejected and falls back to bundled`() = runTest {
        val pair = TestManifests.keyPair()
        val pub = TestManifests.rawPublicKey(pair)
        val bundled = TestManifests.signed("2026-12-01T00:00:00Z", pair)
        val remote = TestManifests.signed("2026-12-19T00:00:00Z", pair)
        val tampered = remote.second.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val snap = repo(bundled, remote.first to tampered, FakeCache(), nowMs = 0, publicKey = pub).resolve()
        assertEquals(ManifestSource.BUNDLED, snap?.source)
    }

    @Test fun `a cached manifest with an empty signature cannot be published`() = runTest {
        val key = TestManifests.keyPair()
        val (bytes, _) = TestManifests.signed("2026-12-19T00:00:00Z", key)
        val cache = FakeCache(CachedManifest(bytes, byteArrayOf(), 0, 0))
        val repository = repo(null, null, cache, publicKey = TestManifests.rawPublicKey(key))
        assertNull(repository.resolve())
        assertNull(repository.snapshot.value)
    }

    @Test fun `resolve never throws when every source is missing`() = runTest {
        val pair = TestManifests.keyPair()
        val snap = repo(null, null, FakeCache(), nowMs = 0, publicKey = TestManifests.rawPublicKey(pair)).resolve()
        assertNull(snap)
    }
    @Test fun `a failed refresh is throttled across repository instances`() = runTest {
        val key = TestManifests.keyPair()
        val cache = FakeCache()
        var attempts = 0
        var now = 1000L
        fun repository() = ServiceManifestRepository({ null }, { attempts++; null }, cache,
            nowMs = { now }, publicKey = TestManifests.rawPublicKey(key))
        repository().resolve()
        repository().resolve()
        assertEquals(1, attempts)
        now -= 500
        repository().resolve()
        assertEquals(1, attempts)
        now += ServiceManifestRepository.REFRESH_INTERVAL_MS
        repository().resolve()
        assertEquals(2, attempts)
    }

    @Test fun `an older remote cannot replace a newer signed cache`() = runTest {
        val key = TestManifests.keyPair()
        val bundled = TestManifests.signed("2026-12-01T00:00:00Z", key)
        val (bytes, sig) = TestManifests.signed("2026-12-19T00:00:00Z", key)
        val cache = FakeCache(CachedManifest(bytes, sig, 0, 0))
        val older = "2026-12-18T00:00:00Z"
        val stale = TestManifests.signed(older, key)
        val snapshot = repo(bundled, stale, cache, ServiceManifestRepository.REFRESH_INTERVAL_MS,
            TestManifests.rawPublicKey(key)).resolve()
        assertEquals(ManifestSource.CACHE, snapshot?.source)
        assertEquals(0, cache.writes)
    }
}

package app.plasmatv.engine.embedded

import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EmbeddedEngineConfigTest {
    private val data = File("data")
    private val cache = File("cache")
    private fun config(options: EmbeddedEngineOptions) = embeddedEngineConfig(data, cache, options)

    @Test fun defaultsAreBalancedUnlimitedUploadAnd256MiBOfRam() {
        val config = config(EmbeddedEngineOptions(51413, true))
        assertEquals(256L * 1024 * 1024, config.memoryStorageCapacityBytes)
        assertEquals(NuvioTorrentProfile.Balanced, config.torrentProfile)
        assertEquals(NuvioUploadMode.Unlimited, config.uploadMode)
        assertEquals(0L, config.uploadLimitBytesPerSecond)
        assertEquals(data, config.dataDirectory)
        assertEquals(cache, config.cacheDirectory)
    }

    @Test fun ownedStreamsDoNotExpireInNativeEngine() {
        assertEquals(0L, config(EmbeddedEngineOptions(51413, true)).streamInactivityTimeoutMilliseconds.toLong())
    }

    @Test fun everyValueKeepsTheStreamInMemory() {
        for (size in EmbeddedEngineOptions.MEMORY_CHOICES_MIB) for (profile in EmbeddedTorrentProfile.entries)
            for (upload in listOf(true, false)) {
                val config = config(EmbeddedEngineOptions(51413, upload, size, profile, upload))
                assertEquals(NuvioStorageMode.Memory, config.storageMode)
                assertEquals(0L, config.diskCacheCapacityBytes)
                assertEquals(size * 1024L * 1024, config.memoryStorageCapacityBytes)
            }
    }

    @Test fun profileUploadPortAndMappingReachTheConfig() {
        assertEquals(listOf(NuvioTorrentProfile.Soft, NuvioTorrentProfile.Balanced, NuvioTorrentProfile.Fast),
            EmbeddedTorrentProfile.entries.map { config(EmbeddedEngineOptions(1, true, profile = it)).torrentProfile })
        assertEquals(NuvioUploadMode.Disabled, config(EmbeddedEngineOptions(1, true, upload = false)).uploadMode)
        val config = config(EmbeddedEngineOptions(6881, false))
        assertEquals(6881, config.listenPort)
        assertFalse(config.enablePortMapping)
        assertTrue(config(EmbeddedEngineOptions(6881, true)).enablePortMapping)
    }

    @Test(expected = IllegalArgumentException::class) fun anUnsupportedCacheSizeIsRejected() {
        EmbeddedEngineOptions(1, true, memoryCacheMiB = 64)
    }
}

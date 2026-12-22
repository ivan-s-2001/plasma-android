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
        for (size in EmbeddedEngineOptions.MEMORY_CHOICES_MIB) for (upload in listOf(true, false)) {
            val config = config(EmbeddedEngineOptions(51413, upload, size, upload))
            assertEquals(NuvioStorageMode.Memory, config.storageMode)
            assertEquals(0L, config.diskCacheCapacityBytes)
            assertEquals(size * 1024L * 1024, config.memoryStorageCapacityBytes)
        }
    }

    @Test fun theTorrentProfileIsAlwaysBalanced() {
        for (size in EmbeddedEngineOptions.MEMORY_CHOICES_MIB) for (upload in listOf(true, false))
            assertEquals(NuvioTorrentProfile.Balanced, config(EmbeddedEngineOptions(51413, true, size, upload)).torrentProfile)
    }

    @Test fun usbModeRequiresValidatedExternalDirectoryAndRemainsBounded() {
        val options = EmbeddedEngineOptions(51413, true, memoryCacheMiB = 128, usbCacheGiB = 10)
        assertEquals(NuvioStorageMode.Memory, config(options).storageMode)
        val disk = embeddedEngineConfig(data, cache, options, usbCacheActive = true)
        assertEquals(NuvioStorageMode.Disk, disk.storageMode)
        assertEquals(10L * 1024 * 1024 * 1024, disk.diskCacheCapacityBytes)
        assertEquals(32L * 1024 * 1024, disk.memoryCacheCapacityBytes)
        assertEquals(NuvioStorageMode.Memory, embeddedEngineConfig(data, cache, EmbeddedEngineOptions(51413, true), true).storageMode)
    }

    @Test fun usbReservesOneGiBForOtherFiles() {
        val gib = 1024L * 1024 * 1024
        assertFalse(enoughUsbSpace(5 * gib, 5))
        assertTrue(enoughUsbSpace(6 * gib, 5))
        assertFalse(enoughUsbSpace(20 * gib, 0))
    }

    @Test fun uploadPortAndMappingReachTheConfig() {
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

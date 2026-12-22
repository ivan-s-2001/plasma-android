package app.plasmatv.tv.data

import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import org.junit.Assert.*
import org.junit.Test

class EngineSettingsTest {
    /** The key older app versions wrote; it must never be written or read again (owner decision 2026-12-20). */
    private val legacyProfile = SettingDefinition("torrent.profile", SettingScope.DEVICE)

    private fun read(vararg stored: Pair<SettingDefinition, String>) = stored.toMap().let { values ->
        EngineSettings.read { values[it].orEmpty() }
    }

    @Test fun `nothing stored means 256 MiB and upload on`() {
        assertEquals(EngineSettings(256, true), read())
        assertEquals(EmbeddedEngineOptions(51413, true, 256, true), read().options(51413, true))
    }

    @Test fun `every stored value reaches the engine options`() {
        for (size in listOf(128, 256, 512)) for (upload in listOf(true, false)) {
            val settings = read(SettingKeys.ENGINE_CACHE to "$size", SettingKeys.ENGINE_UPLOAD to "$upload")
            assertEquals(EmbeddedEngineOptions(6881, false, size, upload), settings.options(6881, false))
        }
    }

    @Test fun `USB quota is explicit and stays off by default`() {
        assertEquals(0, read().options(1, true).usbCacheGiB)
        assertEquals(10, read(SettingKeys.ENGINE_USB_CACHE to "10").options(1, true).usbCacheGiB)
        assertEquals(0, read(SettingKeys.ENGINE_USB_CACHE to "100").options(1, true).usbCacheGiB)
    }

    @Test fun `unknown values fall back to the defaults`() {
        assertEquals(EngineSettings(), read(SettingKeys.ENGINE_CACHE to "64", SettingKeys.ENGINE_UPLOAD to "yes"))
    }

    @Test fun `a stored profile from an older version is ignored and the engine stays Balanced`() {
        for (profile in listOf("SOFT", "FAST", "TURBO")) {
            assertEquals(EngineSettings(256, true), read(SettingKeys.ENGINE_CACHE to "256", legacyProfile to profile))
            assertEquals(EmbeddedEngineOptions(51413, true, 256, true), read(legacyProfile to profile).options(51413, true))
        }
    }

    @Test fun `the profile key is not written, synced or edited from the phone`() {
        assertTrue(SettingKeys.ALL.none { it.name == "torrent.profile" })
        assertFalse("sync must not carry the removed key", SharedSchema.settings.contains("torrent.profile"))
    }

    @Test fun `engine settings stay on this device and are not edited from the phone`() {
        listOf(SettingKeys.ENGINE_CACHE, SettingKeys.ENGINE_UPLOAD, SettingKeys.ENGINE_USB_CACHE).forEach {
            assertEquals(SettingScope.DEVICE, it.scope)
            assertFalse(it.remoteWritable)
            assertTrue(it in SettingKeys.ALL)
        }
    }
}
